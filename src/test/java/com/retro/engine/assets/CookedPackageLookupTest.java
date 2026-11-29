package com.retro.engine.assets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * An exported game ships only the cooked .rpack for most meshes and textures; the raw source is stripped, so the
 * scene's "Assets/..." paths stay relative. They must resolve against Game_Data/Assets, not the working directory: a
 * player double-clicking the .exe in Explorer starts it in the .exe's folder, and Finder starts apps in "/".
 */
class CookedPackageLookupTest {

    @TempDir Path dir;

    @AfterEach
    void unbind() {
        AssetStreamer.setCookedMirror(null, null);
    }

    private File gameDataWithCookedTexture() throws Exception {
        File gameData = Files.createDirectories(dir.resolve("app").resolve("Game_Data")).toFile();
        File assets = new File(gameData, AssetDatabase.ASSETS_DIR);
        File cooked = new File(gameData, AssetDatabase.COOKED_DIR);
        Files.createDirectories(assets.toPath().resolve("Textures")); // raw Floor.png stripped by the exporter
        Path pkg = Files.createDirectories(cooked.toPath().resolve("Textures")).resolve("Floor.rpack");
        Files.write(pkg, new byte[]{0});
        AssetStreamer.setCookedMirror(assets, cooked);
        return pkg.toFile();
    }

    @Test
    void assetsRelativePathFindsTheCookedPackageWhateverTheWorkingDirectory() throws Exception {
        File pkg = gameDataWithCookedTexture();
        // The test JVM's working directory is the repository, nowhere near Game_Data, like an Explorer launch
        assertFalse(new File("Assets/Textures/Floor.png").exists());
        assertEquals(pkg.getAbsolutePath(), new File(AssetStreamer.findCookedPackage("Assets/Textures/Floor.png")).getAbsolutePath());
    }

    @Test
    void backslashesAndPathsWithoutTheAssetsPrefixResolveToo() throws Exception {
        File pkg = gameDataWithCookedTexture();
        assertEquals(pkg.getAbsolutePath(), new File(AssetStreamer.findCookedPackage("Assets\\Textures\\Floor.png")).getAbsolutePath());
        assertEquals(pkg.getAbsolutePath(), new File(AssetStreamer.findCookedPackage("Textures/Floor.png")).getAbsolutePath());
    }

    @Test
    void absolutePathsStillWork() throws Exception {
        File pkg = gameDataWithCookedTexture();
        String raw = dir.resolve("app/Game_Data/Assets/Textures/Floor.png").toAbsolutePath().toString();
        assertEquals(pkg.getAbsolutePath(), new File(AssetStreamer.findCookedPackage(raw)).getAbsolutePath());
    }

    @Test
    void pathsOutsideAssetsAndMissingPackagesFindNothing() throws Exception {
        gameDataWithCookedTexture();
        assertNull(AssetStreamer.findCookedPackage("Assets/Textures/Missing.png"));
        assertNull(AssetStreamer.findCookedPackage("../Elsewhere/Floor.png"));
        assertNull(AssetStreamer.findCookedPackage(dir.resolve("Elsewhere/Floor.png").toAbsolutePath().toString()));
    }
}
