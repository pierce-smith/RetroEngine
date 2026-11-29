package com.retro.engine.assets;

import com.retro.engine.core.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Imports the skeleton and clips of every rigged model in a game on a background thread while it starts. A rig is
 * imported the first time something using it spawns, which stopped the game for about 30 ms in the middle of play;
 * after this, that spawn finds the import in {@link SkeletonImporter}'s cache.
 */
public final class RigPrewarmer {

    /** Formats that can hold a rig. OBJ can't, and the spawner skips it too. */
    private static final List<String> RIG_EXTENSIONS = List.of(".glb", ".gltf", ".fbx", ".dae");
    /** Keeps a project full of unused source models from filling memory. */
    private static final int MAX_MODELS = 64;

    private static volatile Thread worker;

    private RigPrewarmer() {}

    public static synchronized void start(File assetsRoot) {
        if (assetsRoot == null || !assetsRoot.isDirectory()) return;
        if (worker != null && worker.isAlive()) return;
        List<File> models;
        try (Stream<Path> walk = Files.walk(assetsRoot.toPath())) {
            models = walk.filter(Files::isRegularFile).filter(RigPrewarmer::canHoldRig).map(Path::toFile).sorted()
                    .limit(MAX_MODELS).toList();
        } catch (IOException e) {
            return;
        }
        if (models.isEmpty()) return;
        Thread t = new Thread(() -> {
            long t0 = System.nanoTime();
            for (File f : models) SkeletonImporter.loadSkeletonAndAnimations(f.getPath());
            Log.info("RigPrewarmer", "Imported " + models.size() + " model(s) in the background in "
                    + Math.round((System.nanoTime() - t0) / 1e6) + " ms.");
        }, "RigPrewarmer");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        worker = t;
        t.start();
    }

    private static boolean canHoldRig(Path p) {
        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String ext : RIG_EXTENSIONS) if (name.endsWith(ext)) return true;
        return false;
    }
}
