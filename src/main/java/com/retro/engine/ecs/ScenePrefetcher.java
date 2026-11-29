package com.retro.engine.ecs;

import com.retro.engine.assets.AssetDatabase;
import com.retro.engine.core.Log;
import com.retro.engine.ecs.serialization.SceneSerializer;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

/**
 * Reads a game's scene files on a background thread, so a level change doesn't parse its scene on the game thread
 * (14 to 20 ms for a small arena), and loads each scene's navmesh into {@code NavMesh}'s cache. Each parsed scene is
 * handed out once, because loading a scene takes ownership of its entities; taking one queues a fresh read, so the same
 * level loads just as fast next time.
 */
public final class ScenePrefetcher {

    /** Scenes larger than this aren't kept parsed in memory ahead of time. */
    private static final long MAX_FILE_BYTES = 8L * 1024 * 1024;
    private static final int MAX_SCENES = 32;

    private record Key(String path, long modified, long length) {}

    private static final Map<String, Entry> READY = new ConcurrentHashMap<>();
    private static volatile ExecutorService worker;
    private static volatile AssetDatabase assetDb;

    private record Entry(Key key, Future<SceneSerializer.SceneLoadData> data) {}

    private ScenePrefetcher() {}

    /** Starts reading every scene under {@code assetsRoot}. Ignored if already started. */
    public static synchronized void start(File assetsRoot, AssetDatabase db) {
        if (worker != null || assetsRoot == null || !assetsRoot.isDirectory()) return;
        assetDb = db;
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ScenePrefetcher");
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        });
        List<File> scenes;
        try (Stream<Path> walk = Files.walk(assetsRoot.toPath())) {
            scenes = walk.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(".rscene"))
                    .map(Path::toFile).filter(f -> f.length() <= MAX_FILE_BYTES).sorted().limit(MAX_SCENES).toList();
        } catch (IOException e) {
            Log.warn("ScenePrefetcher", "Couldn't list scenes to read ahead: " + e.getMessage());
            return;
        }
        for (File f : scenes) schedule(f);
    }

    /**
     * The parsed scene at {@code diskPath} if one was read ahead and the file hasn't changed since, waiting for a read
     * that is under way; null otherwise, and the caller parses it itself.
     */
    static SceneSerializer.SceneLoadData take(String diskPath) {
        if (worker == null || diskPath == null) return null;
        File file = new File(diskPath);
        Key now = key(file);
        Entry entry = now != null ? READY.remove(now.path()) : null;
        if (entry == null) return null;
        SceneSerializer.SceneLoadData data = null;
        if (entry.key().equals(now)) {
            try {
                data = entry.data().get();
            } catch (Exception e) {
                data = null;
            }
        }
        schedule(file); // Ready again for the next time this level loads
        return data != null && !data.failed() ? data : null;
    }

    private static void schedule(File file) {
        ExecutorService w = worker;
        Key key = key(file);
        if (w == null || key == null) return;
        AssetDatabase db = assetDb;
        READY.put(key.path(), new Entry(key, w.submit(() -> {
            String navPath = com.retro.engine.navigation.NavMesh.pathForScene(key.path());
            if (navPath != null) com.retro.engine.navigation.NavMesh.loadCached(new File(navPath));
            return SceneSerializer.loadSceneData(key.path(), db);
        })));
    }

    private static Key key(File file) {
        try {
            File c = file.getCanonicalFile();
            return c.isFile() ? new Key(c.getPath(), c.lastModified(), c.length()) : null;
        } catch (IOException e) {
            return null;
        }
    }
}
