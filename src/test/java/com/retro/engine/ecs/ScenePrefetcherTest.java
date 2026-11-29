package com.retro.engine.ecs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.retro.engine.ecs.serialization.SceneSerializer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Scenes read ahead are handed out once, refilled for the next load, and never stale. */
class ScenePrefetcherTest {

    @TempDir Path dir;

    @Test
    void aReadAheadSceneIsHandedOutFreshEachTimeAndNeverStale() throws Exception {
        Path assets = Files.createDirectories(dir.resolve("Assets/Scenes"));
        File scene = assets.resolve("Level.rscene").toFile();
        assertTrue(SceneSerializer.saveScene(scene.getPath(), List.of(new Entity("a", "Crate", null))));
        ScenePrefetcher.start(dir.resolve("Assets").toFile(), null);

        SceneSerializer.SceneLoadData first = ScenePrefetcher.take(scene.getPath());
        assertNotNull(first);
        assertEquals("Crate", first.entities().get(0).name);
        SceneSerializer.SceneLoadData second = ScenePrefetcher.take(scene.getPath());
        assertNotNull(second, "taking a scene queues a fresh read for the next load");
        assertNotSame(first.entities().get(0), second.entities().get(0), "each load gets its own entities");

        // An edited file must not be served from the old read
        ScenePrefetcher.take(scene.getPath());
        assertTrue(SceneSerializer.saveScene(scene.getPath(), List.of(new Entity("b", "Barrel", null))));
        scene.setLastModified(scene.lastModified() + 2_000L);
        SceneSerializer.SceneLoadData edited = ScenePrefetcher.take(scene.getPath());
        if (edited != null) assertEquals("Barrel", edited.entities().get(0).name);
        assertNull(ScenePrefetcher.take(dir.resolve("Assets/Scenes/Missing.rscene").toString()));
    }
}
