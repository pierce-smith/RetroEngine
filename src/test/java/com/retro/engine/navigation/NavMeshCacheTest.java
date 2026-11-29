package com.retro.engine.navigation;

import static com.retro.engine.ecs.components.RigidBodyComponent.MotionType.STATIC;
import static com.retro.engine.testing.TestEntities.box;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.retro.engine.ecs.Entity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;

/** Level loads share one loaded navmesh per unchanged file, and pick up a rebake. */
class NavMeshCacheTest {

    @TempDir Path dir;

    private static NavMesh bake(float floorSize) {
        List<Entity> scene = List.of(box(0, -0.5f, 0, floorSize, 1, floorSize, STATIC));
        NavMeshBaker.Result result = NavMeshBaker.bake(scene, null, new NavMeshBaker.Settings());
        assertNotNull(result.mesh(), result.message());
        return result.mesh();
    }

    @Test
    void anUnchangedFileIsLoadedOnce() throws Exception {
        File file = dir.resolve("Level.navmesh").toFile();
        bake(20).save(file);
        NavMesh first = NavMesh.loadCached(file);
        assertNotNull(first);
        assertSame(first, NavMesh.loadCached(file));
        assertSame(first, NavMesh.loadCached(new File(dir.toFile(), "./Level.navmesh")), "another spelling of the same path");
    }

    @Test
    void aRebakeIsLoadedFresh() throws Exception {
        File file = dir.resolve("Level.navmesh").toFile();
        bake(20).save(file);
        NavMesh first = NavMesh.loadCached(file);
        bake(30).save(file);
        file.setLastModified(file.lastModified() + 2_000L);
        assertNotSame(first, NavMesh.loadCached(file));
    }
}
