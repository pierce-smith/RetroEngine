package com.retro.engine.core;

import com.retro.engine.assets.AssetDatabase;
import com.retro.engine.assets.AssetStreamer;
import com.retro.engine.ecs.Entity;
import com.retro.engine.ecs.SceneWorld;
import com.retro.engine.ecs.components.Material;
import com.retro.engine.ecs.components.MeshFilter;
import com.retro.engine.ecs.components.ParticleSystem;
import com.retro.engine.ecs.serialization.PrefabSerializer;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Loads a level's meshes and textures during the level-load frame, so they don't stream in over the frames after it.
 * Each first upload pushed a frame past the display refresh, so a new level used to open with two or three 20 to 35 ms
 * frames, and the first spawn of each prefab type added another mid-play.
 *
 * <p>It covers the scene's own entities and every prefab in the project, since scripts can spawn any of them. Prefab
 * assets are pinned (kept resident whether drawn or not) until the next level load; the scene's own assets follow the
 * normal residency rules.
 */
public final class LevelPreloader {

    /** A level whose assets take longer than this to load starts anyway and streams the rest as before. */
    private static final long TIMEOUT_MS = 3_000L;
    /** Keeps a project with hundreds of prefabs from making every level load read all of them. */
    private static final int MAX_PREFABS = 256;

    private record PrefabAssets(long modified, long length, Set<String> meshes, Set<String> textures) {}

    private static final Map<String, PrefabAssets> PREFAB_CACHE = new HashMap<>();

    private LevelPreloader() {}

    /** Loads the assets of {@code world}'s current scene and of the project's prefabs; returns how long it took in ms. */
    public static long preload(SceneWorld world, AssetStreamer streamer, AssetDatabase assetDb, String assetsRoot) {
        if (world == null || streamer == null) return 0L;
        long t0 = System.nanoTime();
        Set<String> meshes = new LinkedHashSet<>(), textures = new LinkedHashSet<>();
        collect(world.getSceneEntities(), meshes, textures);

        Set<String> prefabMeshes = new LinkedHashSet<>(), prefabTextures = new LinkedHashSet<>();
        if (assetsRoot != null) {
            for (File prefab : prefabFiles(new File(assetsRoot))) {
                PrefabAssets assets = prefabAssets(prefab, assetDb);
                prefabMeshes.addAll(assets.meshes());
                prefabTextures.addAll(assets.textures());
            }
        }
        meshes.addAll(prefabMeshes);
        textures.addAll(prefabTextures);

        int pending = streamer.preloadAndWait(meshes, textures, TIMEOUT_MS);
        Set<String> pin = new LinkedHashSet<>(prefabMeshes);
        pin.addAll(prefabTextures);
        streamer.setPinned(pin);
        long ms = Math.round((System.nanoTime() - t0) / 1e6);
        Log.info("LevelPreloader", "Loaded " + meshes.size() + " mesh(es) and " + textures.size() + " texture(s) in " + ms + " ms"
                + (pending > 0 ? "; " + pending + " still loading after " + TIMEOUT_MS + " ms stream in during play." : "."));
        return ms;
    }

    static void collect(List<Entity> entities, Set<String> meshes, Set<String> textures) {
        for (int i = 0; i < entities.size(); i++) {
            Entity e = entities.get(i);
            if (e == null) continue;
            MeshFilter mesh = e.getComponent(MeshFilter.class);
            if (mesh != null && mesh.meshAssetPath != null && !mesh.meshAssetPath.isEmpty()) meshes.add(mesh.meshAssetPath);
            Material mat = e.getComponent(Material.class);
            if (mat != null) {
                for (int c = 0; c < Material.CHANNEL_COUNT; c++) {
                    String path = mat.getChannelPath(c);
                    if (path != null && !path.isEmpty()) textures.add(path);
                }
            }
            ParticleSystem ps = e.getComponent(ParticleSystem.class);
            if (ps != null && ps.texturePath != null && !ps.texturePath.isEmpty()) textures.add(ps.texturePath);
        }
    }

    private static List<File> prefabFiles(File root) {
        if (!root.isDirectory()) return List.of();
        try (Stream<Path> walk = Files.walk(root.toPath())) {
            return walk.filter(Files::isRegularFile).filter(p -> {
                String n = p.getFileName().toString();
                return n.endsWith(ProjectFile.PREFAB_EXTENSION) || n.endsWith(ProjectFile.LEGACY_PREFAB_EXTENSION);
            }).map(Path::toFile).sorted().limit(MAX_PREFABS).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** Asset paths a prefab spawns with, read once per unchanged file by instantiating it into a throwaway world. */
    private static synchronized PrefabAssets prefabAssets(File prefab, AssetDatabase assetDb) {
        String key = prefab.getAbsolutePath();
        PrefabAssets cached = PREFAB_CACHE.get(key);
        if (cached != null && cached.modified() == prefab.lastModified() && cached.length() == prefab.length()) return cached;
        Set<String> meshes = new LinkedHashSet<>(), textures = new LinkedHashSet<>();
        try {
            List<Entity> made = PrefabSerializer.instantiatePrefab(key, new SceneWorld(), assetDb);
            collect(made == null ? new ArrayList<>() : made, meshes, textures);
        } catch (RuntimeException e) {
            Log.warn("LevelPreloader", "Couldn't read " + prefab.getName() + " to preload its assets: " + e);
        }
        PrefabAssets assets = new PrefabAssets(prefab.lastModified(), prefab.length(), meshes, textures);
        PREFAB_CACHE.put(key, assets);
        return assets;
    }
}
