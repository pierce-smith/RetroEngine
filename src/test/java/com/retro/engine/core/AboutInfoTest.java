package com.retro.engine.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.retro.engine.editor.EditorWorkspace.DropdownMenu;
import com.retro.engine.editor.panels.MainMenuBar;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class AboutInfoTest {

    @AfterEach
    void forgetBackend() {
        AboutInfo.reset();
    }

    @Test
    void namesTheVersionBuildRuntimeAndOs() {
        String text = AboutInfo.text();
        assertTrue(text.startsWith("RetroEngine " + EngineVersion.VERSION + "\n"), text);
        assertTrue(text.contains("Build " + EngineVersion.BUILD_ID), text);
        assertTrue(text.contains("Java " + System.getProperty("java.version")), text);
        assertTrue(text.contains(System.getProperty("os.name")), text);
        assertTrue(text.contains("Apache License 2.0"), text);
    }

    @Test
    void graphicsLineFollowsWhatTheBackendReported() {
        assertEquals("not started", AboutInfo.graphicsLine());
        AboutInfo.setGraphicsApi("Metal 3");
        assertEquals("Metal 3", AboutInfo.graphicsLine());
        AboutInfo.setGpuName("NVIDIA GeForce RTX 4080");
        AboutInfo.setGraphicsApi("Vulkan 1.3");
        assertEquals("Vulkan 1.3 on NVIDIA GeForce RTX 4080", AboutInfo.graphicsLine());
        assertTrue(AboutInfo.text().contains("Graphics: Vulkan 1.3 on NVIDIA GeForce RTX 4080"));
    }

    @Test
    void textIsSafeForTheNativeMessageBox() {
        AboutInfo.setGpuName("Bob's \"Fast\" GPU");
        String text = AboutInfo.text();
        assertFalse(text.contains("'"), text);
        assertFalse(text.contains("\""), text);
    }

    @Test
    void helpMenuSitsBetweenViewAndThePlayControls() {
        assertTrue(MainMenuBar.titleMinX(DropdownMenu.HELP) > MainMenuBar.titleMaxX(DropdownMenu.VIEW));
        assertTrue(MainMenuBar.titleMaxX(DropdownMenu.HELP) < MainMenuBar.PLAY_X0 - 0.008f);
        float middle = (MainMenuBar.titleMinX(DropdownMenu.HELP) + MainMenuBar.titleMaxX(DropdownMenu.HELP)) * 0.5f;
        assertEquals(DropdownMenu.HELP, MainMenuBar.titleAt(middle));
        assertEquals(1, MainMenuBar.dropdownItemCount(DropdownMenu.HELP));
    }
}
