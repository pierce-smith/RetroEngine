package com.retro.engine.editor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.io.File;

class SmartAppControlWarningTest {

    @Test
    void warningSurvivesTheNativeMessageBox() {
        // NativeFileDialog blanks quotes and apostrophes, which would leave gaps in the text
        String text = StandaloneExporter.SMART_APP_CONTROL_WARNING;
        assertFalse(text.contains("'"), text);
        assertFalse(text.contains("\""), text);
        assertTrue(text.contains("Smart App Control"), text);
        assertTrue(text.contains("JAVA_HOME"), text);
    }

    @Test
    void anExporterThatHasNotRunUsedNoPrebuiltLauncher() {
        StandaloneExporter.Request request = new StandaloneExporter.Request(new File("."), new File("out"), "Game",
                StandaloneExporter.Platform.WINDOWS, "Assets/Scenes/Main.rscene", null, false);
        assertFalse(new StandaloneExporter(request, (f, m) -> {}).usedPrebuiltWindowsLauncher());
    }
}
