package com.retro.engine.editor.overlays;

import com.retro.engine.assets.AssetDatabase;
import com.retro.engine.core.NativeFileDialog;
import com.retro.engine.core.ProjectWorkspace;
import com.retro.engine.editor.EditorTheme;
import com.retro.engine.editor.EditorWorkspace;
import com.retro.engine.editor.EditorWorkspace.ModalState;
import com.retro.engine.editor.MacSigning;
import com.retro.engine.editor.StandaloneExporter;
import com.retro.engine.editor.StandaloneExporter.Platform;
import com.retro.engine.ui.UIGeometryBatch;
import com.retro.engine.ui.UISoundPlayer;
import com.retro.engine.ui.UISoundPlayer.UISound;

import java.io.File;
import java.util.List;

import static org.lwjgl.glfw.GLFW.*;

/**
 * "File > Export Standalone Build..." modal: export folder, game name (typed inline; it is the jpackage --name), application
 * icon (jpackage --icon), target platform, startup scene and whether to ship controller haptics (SDL), then runs {@link StandaloneExporter} on a background thread with live progress. Rendering and hit-testing share
 * the layout constants below.
 */
public final class BuildExporterOverlay {

    private static final float CARD_X0 = -0.56f, CARD_X1 = 0.56f;
    private static final float CARD_Y0 = -0.64f, CARD_Y1 = 0.54f;

    private static final float LABEL_X = -0.52f;
    private static final float WELL_X0 = -0.22f, WELL_X1 = 0.30f;
    private static final float BTN_X0 = 0.32f, BTN_X1 = 0.52f;
    private static final float ROW_H = 0.072f;

    private static final float PATH_Y = 0.34f, NAME_Y = 0.22f, ICON_Y = 0.10f, PLATFORM_Y = -0.02f, SCENE_Y = -0.14f, HAPTICS_Y = -0.26f, SIGN_Y = -0.38f;
    private static final float PROGRESS_Y = -0.48f;
    private static final float ACTION_Y0 = -0.60f, ACTION_Y1 = -0.52f;
    private static final float CANCEL_X0 = 0.04f, CANCEL_X1 = 0.26f;
    private static final float EXPORT_X0 = 0.29f, EXPORT_X1 = 0.52f;
    private static final float PACKAGE_X0 = -0.52f, PACKAGE_X1 = -0.18f;
    private static final float CLOSE_X0 = CARD_X1 - 0.075f, CLOSE_X1 = CARD_X1 - 0.02f;
    private static final float CLOSE_Y0 = CARD_Y1 - 0.075f, CLOSE_Y1 = CARD_Y1 - 0.02f;

    private static final Platform[] PLATFORMS = Platform.values();

    static final String DEFAULT_GAME_NAME = "My Retro Engine Game";
    private static final int MAX_GAME_NAME = 64;

    private static File exportDir;
    private static String gameName = DEFAULT_GAME_NAME;
    private static File iconFile = StandaloneExporter.defaultIconFile(Platform.host());
    // Inline Game Name editing: while true the field owns the keyboard (HotkeyRouter stands down, see isEditingText)
    private static boolean editingName = false;
    private static final StringBuilder nameBuffer = new StringBuilder();
    private static Platform platform = Platform.host();
    private static String startupScene = "";
    // Defaults to what the project appears to use; SDL adds a few MB per platform
    private static boolean includeHaptics = true;
    private static boolean hapticsDetected = true;
    // macOS signing: "Developer ID Application" certificates found in the keychain. Option 0 is ad-hoc; for identity i,
    // option 2i+1 signs and 2i+2 signs and notarizes
    private static List<String> macIdentities = List.of();
    private static boolean macIdentitiesLoaded = false;
    private static int signOption = 0;

    private static volatile boolean running = false;
    private static volatile float progress = 0.0f;
    private static volatile String status = "";
    private static volatile boolean statusIsError = false;

    private BuildExporterOverlay() {}

    public static boolean isRunning() { return running; }

    /** Opens the modal with defaults derived from the active project. */
    public static void open(EditorWorkspace workspace) {
        if (workspace == null || !workspace.hasActiveProject()) return;
        File project = new File(workspace.getActiveProjectPath());
        if (!running) {
            exportDir = new File(project, "Build");
            editingName = false;
            gameName = sanitizeName(project.getName());
            if (iconFile == null || !iconFile.isFile()) iconFile = StandaloneExporter.defaultIconFile(platform);
            try {
                com.retro.engine.core.ProjectSettings settings = ProjectWorkspace.readSettings(project);
                startupScene = settings.startupScene != null ? settings.startupScene : "";
            } catch (Exception e) {
                startupScene = "";
            }
            if (startupScene.isEmpty() || !new File(project, startupScene).isFile()) {
                String active = projectRelative(project, workspace.getSceneManager().getActiveScenePath());
                startupScene = (active != null) ? active : "";
            }
            if (!macIdentitiesLoaded && Platform.host() == Platform.MACOS) {
                macIdentities = MacSigning.findDeveloperIdIdentities();
                macIdentitiesLoaded = true;
                if (signOption > macIdentities.size() * 2) signOption = 0;
            }
            hapticsDetected = StandaloneExporter.projectUsesHaptics(project);
            includeHaptics = hapticsDetected;
            status = "";
            statusIsError = false;
            progress = 0.0f;
        }
        workspace.getOverlayManager().setActiveModal(ModalState.BUILD_EXPORTER);
    }

    // ------------------------------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------------------------------

    public static void render(UIGeometryBatch.Buffer buffer) {
        UIGeometryBatch.addQuad(buffer, -1.0f, -1.0f, 1.0f, 1.0f, 0x000000, 0.65f);
        UIGeometryBatch.addRoundedCard(buffer, CARD_X0, CARD_Y0, CARD_X1, CARD_Y1, 0.016f, EditorTheme.SURFACE, EditorTheme.BORDER_STRONG, 0.98f);

        float headerY0 = CARD_Y1 - 0.09f;
        UIGeometryBatch.addRoundedQuad(buffer, CARD_X0 + 0.003f, headerY0, CARD_X1 - 0.003f, CARD_Y1 - 0.003f, 0.014f, EditorTheme.SURFACE_RAISED, 1.0f);
        UIGeometryBatch.addQuad(buffer, CARD_X0 + 0.003f, headerY0, CARD_X1 - 0.003f, CARD_Y1 - 0.02f, EditorTheme.SURFACE_RAISED, 1.0f);
        UIGeometryBatch.addQuad(buffer, CARD_X0, headerY0, CARD_X1, headerY0 + EditorTheme.HAIRLINE, EditorTheme.BORDER, 1.0f);
        UIGeometryBatch.addBoundedText(buffer, "EXPORT STANDALONE BUILD", CARD_X0 + 0.03f, CARD_Y1 - 0.035f, CLOSE_X0 - 0.02f, 1.0f, EditorTheme.TEXT, 1.0f);

        if (!running) {
            UIGeometryBatch.addRoundedQuad(buffer, CLOSE_X0, CLOSE_Y0, CLOSE_X1, CLOSE_Y1, EditorTheme.RADIUS_SMALL, EditorTheme.RED, 0.90f);
            centeredTextIn(buffer, "X", CLOSE_X0, CLOSE_X1, (CLOSE_Y0 + CLOSE_Y1) * 0.5f, 0.9f, EditorTheme.TEXT);
        }

        fieldRow(buffer, "EXPORT PATH", PATH_Y, exportDir != null ? exportDir.getAbsolutePath() : "", "BROWSE...");
        renderNameRow(buffer);
        fieldRow(buffer, "APPLICATION ICON", ICON_Y, iconFile != null ? iconFile.getAbsolutePath() : "(DEFAULT ICON)",
            iconFile != null ? "CLEAR" : "BROWSE...");
        boolean iconMismatch = iconFile != null && !StandaloneExporter.isValidIconFor(iconFile, platform);
        String iconHint = iconMismatch
            ? "WRONG FORMAT: " + platform.label + " NEEDS A ." + platform.iconExtension().toUpperCase() + " ICON"
            : ".ICNS FOR MACOS, .ICO FOR WINDOWS, .PNG FOR LINUX";
        UIGeometryBatch.addTruncatedText(buffer, iconHint, WELL_X0, ICON_Y - ROW_H * 0.5f - 0.012f, BTN_X1, 0.62f,
            iconMismatch ? EditorTheme.YELLOW : EditorTheme.TEXT_MUTED, 1.0f);
        fieldRow(buffer, "STARTUP SCENE", SCENE_Y, startupScene.isEmpty() ? "(NONE SELECTED)" : startupScene, "SELECT...");
        fieldRow(buffer, "CONTROLLER RUMBLE", HAPTICS_Y, includeHaptics ? "INCLUDED (SDL, +2-4 MB)" : "EXCLUDED (VIBRATION CALLS DO NOTHING)",
            includeHaptics ? "EXCLUDE" : "INCLUDE");
        String hapticsHint = hapticsDetected ? "PROJECT USES RUMBLE (VIBRATE CALLS OR CHARACTER CONTROLLER)" : "NO RUMBLE USE FOUND IN SCRIPTS OR SCENES";
        UIGeometryBatch.addTruncatedText(buffer, hapticsHint, WELL_X0, HAPTICS_Y - ROW_H * 0.5f - 0.012f, BTN_X1, 0.62f,
            includeHaptics || !hapticsDetected ? EditorTheme.TEXT_MUTED : EditorTheme.YELLOW, 1.0f);

        renderSignRow(buffer);

        rowLabel(buffer, "TARGET PLATFORM", PLATFORM_Y);
        for (int i = 0; i < PLATFORMS.length; i++) {
            float x0 = platformX0(i), x1 = platformX1(i);
            float y0 = PLATFORM_Y - ROW_H * 0.5f, y1 = PLATFORM_Y + ROW_H * 0.5f;
            boolean selected = PLATFORMS[i] == platform;
            if (selected) {
                UIGeometryBatch.addRoundedQuad(buffer, x0, y0, x1, y1, EditorTheme.RADIUS_SMALL, EditorTheme.ACCENT, 1.0f);
            } else {
                UIGeometryBatch.addRoundedCard(buffer, x0, y0, x1, y1, EditorTheme.RADIUS_SMALL, EditorTheme.SURFACE_RAISED, EditorTheme.BORDER_STRONG, 1.0f);
            }
            centeredTextIn(buffer, PLATFORMS[i].label, x0, x1, PLATFORM_Y, 0.72f, selected ? EditorTheme.TEXT : EditorTheme.TEXT_MUTED);
        }
        if (platform != Platform.host()) {
            UIGeometryBatch.addTruncatedText(buffer, platform == Platform.WINDOWS
                    ? "CROSS-OS: TARGET JDK OR JMODS PACKAGE REQUIRED"
                    : "CROSS-OS: SCRIPT LAUNCHER + TARGET JDK REQUIRED (NATIVE LAUNCHERS BUILD ON THEIR OWN OS)",
                WELL_X0, PLATFORM_Y - ROW_H * 0.5f - 0.012f, BTN_X1, 0.62f, EditorTheme.YELLOW, 1.0f);
        }

        // Progress bar + status line
        float py0 = PROGRESS_Y - 0.012f, py1 = PROGRESS_Y + 0.012f;
        UIGeometryBatch.addRoundedQuad(buffer, LABEL_X, py0, BTN_X1, py1, 0.008f, EditorTheme.SURFACE_SUNKEN, 1.0f);
        float p = Math.max(0.0f, Math.min(1.0f, progress));
        if (p > 0.0f) {
            UIGeometryBatch.addRoundedQuad(buffer, LABEL_X, py0, LABEL_X + (BTN_X1 - LABEL_X) * p, py1, 0.008f, statusIsError ? EditorTheme.RED : EditorTheme.ACCENT, 1.0f);
        }
        String line = status;
        if (!line.isEmpty()) {
            UIGeometryBatch.addTruncatedText(buffer, line, LABEL_X, py0 - 0.022f, BTN_X1, 0.75f, statusIsError ? EditorTheme.RED : EditorTheme.TEXT_MUTED, 1.0f);
        }

        // Actions
        int actionText = running ? EditorTheme.TEXT_DISABLED : EditorTheme.TEXT;
        UIGeometryBatch.addRoundedCard(buffer, CANCEL_X0, ACTION_Y0, CANCEL_X1, ACTION_Y1, EditorTheme.RADIUS_SMALL, EditorTheme.SURFACE_RAISED, EditorTheme.BORDER_STRONG, 1.0f);
        centeredTextIn(buffer, "CLOSE", CANCEL_X0, CANCEL_X1, (ACTION_Y0 + ACTION_Y1) * 0.5f, 0.9f, actionText);
        UIGeometryBatch.addRoundedCard(buffer, PACKAGE_X0, ACTION_Y0, PACKAGE_X1, ACTION_Y1, EditorTheme.RADIUS_SMALL, EditorTheme.SURFACE_RAISED, EditorTheme.BORDER_STRONG, 1.0f);
        centeredTextIn(buffer, "PACKAGE .RMOD...", PACKAGE_X0, PACKAGE_X1, (ACTION_Y0 + ACTION_Y1) * 0.5f, 0.8f, actionText);
        UIGeometryBatch.addRoundedQuad(buffer, EXPORT_X0, ACTION_Y0, EXPORT_X1, ACTION_Y1, EditorTheme.RADIUS_SMALL, EditorTheme.ACCENT, running ? 0.45f : 1.0f);
        centeredTextIn(buffer, running ? "EXPORTING..." : "EXPORT BUILD", EXPORT_X0, EXPORT_X1, (ACTION_Y0 + ACTION_Y1) * 0.5f, 0.9f, actionText);
    }

    /** Selected identity, or null for ad-hoc (also for non-macOS targets). */
    static String signIdentity() {
        if (platform != Platform.MACOS || signOption == 0 || macIdentities.isEmpty()) return null;
        return macIdentities.get(Math.min((signOption - 1) / 2, macIdentities.size() - 1));
    }

    static boolean notarize() {
        return signIdentity() != null && signOption % 2 == 0;
    }

    private static void renderSignRow(UIGeometryBatch.Buffer buffer) {
        String value, hint;
        int hintColor = EditorTheme.TEXT_MUTED;
        if (platform != Platform.MACOS) {
            value = "NOT USED FOR " + platform.label;
            hint = "SIGNING APPLIES TO MACOS EXPORTS";
        } else if (signIdentity() == null) {
            value = "AD-HOC (UNSIGNED FOR DISTRIBUTION)";
            hint = macIdentities.isEmpty()
                ? "NO DEVELOPER ID CERTIFICATE: OTHER MACS NEED OPEN ANYWAY IN PRIVACY & SECURITY"
                : "OTHER MACS NEED OPEN ANYWAY IN PRIVACY & SECURITY; CHANGE TO SIGN";
            hintColor = EditorTheme.YELLOW;
        } else if (!notarize()) {
            value = "SIGN: " + signIdentity().replace("Developer ID Application: ", "").toUpperCase();
            hint = "SIGNED, NOT NOTARIZED: MACOS STILL WARNS ON FIRST OPEN";
            hintColor = EditorTheme.YELLOW;
        } else {
            value = "SIGN + NOTARIZE: " + signIdentity().replace("Developer ID Application: ", "").toUpperCase();
            hint = "NEEDS NOTARYTOOL PROFILE \"" + MacSigning.DEFAULT_NOTARY_PROFILE + "\" (ONE-TIME SETUP, SEE DEPLOYMENT DOCS)";
        }
        boolean canChange = platform == Platform.MACOS && !macIdentities.isEmpty();
        fieldRow(buffer, "MAC SIGNING", SIGN_Y, value, canChange ? "CHANGE" : "-");
        UIGeometryBatch.addTruncatedText(buffer, hint, WELL_X0, SIGN_Y - ROW_H * 0.5f - 0.012f, BTN_X1, 0.62f, hintColor, 1.0f);
    }

    private static void fieldRow(UIGeometryBatch.Buffer buffer, String label, float midY, String value, String button) {
        rowLabel(buffer, label, midY);
        float y0 = midY - ROW_H * 0.5f, y1 = midY + ROW_H * 0.5f;
        UIGeometryBatch.addRoundedQuad(buffer, WELL_X0, y0, WELL_X1, y1, EditorTheme.RADIUS_SMALL, EditorTheme.SURFACE_SUNKEN, 1.0f);
        UIGeometryBatch.addTruncatedText(buffer, value, WELL_X0 + 0.014f, midY + 0.8f * 0.009f, WELL_X1 - 0.014f, 0.8f, EditorTheme.TEXT, 1.0f);
        UIGeometryBatch.addRoundedCard(buffer, BTN_X0, y0, BTN_X1, y1, EditorTheme.RADIUS_SMALL, EditorTheme.SURFACE_RAISED, EditorTheme.BORDER_STRONG, 1.0f);
        centeredTextIn(buffer, button, BTN_X0, BTN_X1, midY, 0.8f, running ? EditorTheme.TEXT_DISABLED : EditorTheme.TEXT);
    }

    /** Game Name row: a click-to-type well (accent outline + caret while focused) instead of a native prompt. */
    private static void renderNameRow(UIGeometryBatch.Buffer buffer) {
        if (!editingName) {
            fieldRow(buffer, "GAME NAME", NAME_Y, gameName, "EDIT");
            return;
        }
        rowLabel(buffer, "GAME NAME", NAME_Y);
        float y0 = NAME_Y - ROW_H * 0.5f, y1 = NAME_Y + ROW_H * 0.5f;
        UIGeometryBatch.addRoundedCard(buffer, WELL_X0, y0, WELL_X1, y1, EditorTheme.RADIUS_SMALL, EditorTheme.SURFACE_SUNKEN, EditorTheme.ACCENT, 1.0f);
        boolean caretOn = (System.currentTimeMillis() / 500L) % 2L == 0L;
        String text = nameBuffer + (caretOn ? "_" : " ");
        UIGeometryBatch.addTruncatedText(buffer, text, WELL_X0 + 0.014f, NAME_Y + 0.8f * 0.009f, WELL_X1 - 0.014f, 0.8f, EditorTheme.TEXT, 1.0f);
        UIGeometryBatch.addRoundedQuad(buffer, BTN_X0, y0, BTN_X1, y1, EditorTheme.RADIUS_SMALL, EditorTheme.ACCENT, 1.0f);
        centeredTextIn(buffer, "DONE", BTN_X0, BTN_X1, NAME_Y, 0.8f, EditorTheme.TEXT);
    }

    private static void rowLabel(UIGeometryBatch.Buffer buffer, String label, float midY) {
        UIGeometryBatch.addBoundedText(buffer, label, LABEL_X, midY + 0.82f * 0.009f, WELL_X0 - 0.02f, 0.82f, EditorTheme.TEXT_MUTED, 1.0f);
    }

    private static float platformX0(int i) {
        float w = (BTN_X1 - WELL_X0 - 0.02f * (PLATFORMS.length - 1)) / PLATFORMS.length;
        return WELL_X0 + i * (w + 0.02f);
    }

    private static float platformX1(int i) {
        float w = (BTN_X1 - WELL_X0 - 0.02f * (PLATFORMS.length - 1)) / PLATFORMS.length;
        return platformX0(i) + w;
    }

    // ------------------------------------------------------------------------------------------
    // Input
    // ------------------------------------------------------------------------------------------

    /** Left-button press while the modal is open. Clicks outside the card are swallowed. */
    public static void handleClick(float ndcX, float ndcY, EditorWorkspace workspace) {
        if (workspace == null || running) return;
        File project = new File(workspace.getActiveProjectPath());

        // A click anywhere while typing commits the name; clicking the name row again (or DONE) just ends the edit
        if (editingName) {
            commitNameEdit();
            if (inRow(ndcX, ndcY, NAME_Y)) return;
        }

        if (inRect(ndcX, ndcY, CLOSE_X0, CLOSE_Y0, CLOSE_X1, CLOSE_Y1) || inRect(ndcX, ndcY, CANCEL_X0, ACTION_Y0, CANCEL_X1, ACTION_Y1)) {
            UISoundPlayer.play(UISound.CLOSE_MODAL);
            workspace.getOverlayManager().setActiveModal(ModalState.NONE);
        } else if (inRow(ndcX, ndcY, PATH_Y)) {
            UISoundPlayer.play(UISound.OPEN_MODAL);
            String start = (exportDir != null && exportDir.isDirectory() ? exportDir : project).getAbsolutePath() + File.separator;
            workspace.runNativeDialogAsync(() -> NativeFileDialog.selectFolderDialog("Select Target Export Folder", start), picked -> {
                if (picked != null) exportDir = new File(picked).getAbsoluteFile();
            });
        } else if (inRow(ndcX, ndcY, NAME_Y)) {
            UISoundPlayer.play(UISound.CLICK);
            nameBuffer.setLength(0);
            nameBuffer.append(gameName);
            editingName = true;
        } else if (inRect(ndcX, ndcY, BTN_X0, ICON_Y - ROW_H * 0.5f, BTN_X1, ICON_Y + ROW_H * 0.5f) && iconFile != null) {
            UISoundPlayer.play(UISound.CLICK);
            iconFile = null;
        } else if (inRow(ndcX, ndcY, ICON_Y)) {
            browseIcon(workspace, project);
        } else if (inRow(ndcX, ndcY, SCENE_Y)) {
            UISoundPlayer.play(UISound.OPEN_MODAL);
            String scenesDir = workspace.getProjectScenesDir();
            workspace.runNativeDialogAsync(() -> NativeFileDialog.openFileDialog("Select Startup Scene", scenesDir, "Retro Scene (*.rscene)", "rscene"), picked -> {
                if (picked == null) return;
                String rel = projectRelative(project, picked);
                if (rel == null) {
                    setStatus("STARTUP SCENE MUST BE INSIDE THIS PROJECT'S ASSETS/ FOLDER", true, 0.0f);
                } else {
                    startupScene = rel;
                }
            });
        } else if (inRow(ndcX, ndcY, HAPTICS_Y)) {
            UISoundPlayer.play(UISound.CLICK);
            includeHaptics = !includeHaptics;
        } else if (inRow(ndcX, ndcY, SIGN_Y)) {
            if (platform == Platform.MACOS && !macIdentities.isEmpty()) {
                UISoundPlayer.play(UISound.CLICK);
                signOption = (signOption + 1) % (macIdentities.size() * 2 + 1);
            }
        } else if (inRect(ndcX, ndcY, EXPORT_X0, ACTION_Y0, EXPORT_X1, ACTION_Y1)) {
            startExport(workspace, project);
        } else if (inRect(ndcX, ndcY, PACKAGE_X0, ACTION_Y0, PACKAGE_X1, ACTION_Y1)) {
            promptPackageMod(workspace);
        } else {
            for (int i = 0; i < PLATFORMS.length; i++) {
                if (inRect(ndcX, ndcY, platformX0(i), PLATFORM_Y - ROW_H * 0.5f, platformX1(i), PLATFORM_Y + ROW_H * 0.5f)) {
                    UISoundPlayer.play(UISound.CLICK);
                    platform = PLATFORMS[i];
                }
            }
        }
    }

    private static void browseIcon(EditorWorkspace workspace, File project) {
        UISoundPlayer.play(UISound.OPEN_MODAL);
        File start = (iconFile != null && iconFile.getParentFile() != null) ? iconFile.getParentFile() : project;
        String title = "Select Application Icon (." + platform.iconExtension() + " for " + platform.label + ")";
        workspace.runNativeDialogAsync(() -> NativeFileDialog.openFileDialog(title,
                start.getAbsolutePath() + File.separator, "Application Icon (*.icns, *.ico, *.png)", "icns", "ico", "png"), picked -> {
            if (picked == null) return;
            File f = new File(picked).getAbsoluteFile();
            if (!f.isFile()) {
                setStatus("ICON FILE NOT FOUND", true, 0.0f);
            } else {
                iconFile = f;
                // Platform may have changed while the dialog was open; validate against the current one
                if (!StandaloneExporter.isValidIconFor(f, platform)) {
                    setStatus(platform.label + " NEEDS A ." + platform.iconExtension().toUpperCase() + " ICON", true, 0.0f);
                }
            }
        });
    }

    // ------------------------------------------------------------------------------------------
    // Game Name text entry (keyboard routed here from EngineContext while isEditingText is true)
    // ------------------------------------------------------------------------------------------

    /**
     * True while the Game Name field owns the keyboard. Also requires the modal to still be open, so focus can never
     * leak (and lock hotkeys) if the modal is closed by some other path mid-edit.
     */
    public static boolean isEditingText(EditorWorkspace workspace) {
        if (!editingName) return false;
        if (workspace == null || workspace.getOverlayManager().getActiveModal() != ModalState.BUILD_EXPORTER) {
            editingName = false;
            return false;
        }
        return true;
    }

    /** Enter commits, Escape cancels, Backspace deletes. Returns true when the key was consumed. */
    public static boolean handleKey(int key, int action, EditorWorkspace workspace) {
        if (!isEditingText(workspace) || action == GLFW_RELEASE) return false;
        switch (key) {
            case GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER -> commitNameEdit();
            case GLFW_KEY_ESCAPE -> editingName = false;
            case GLFW_KEY_BACKSPACE -> { if (nameBuffer.length() > 0) nameBuffer.setLength(nameBuffer.length() - 1); }
            default -> {}
        }
        return true;
    }

    /** Typed characters: only those valid in an executable / bundle name are accepted. */
    public static boolean handleChar(int codepoint, EditorWorkspace workspace) {
        if (!isEditingText(workspace)) return false;
        boolean allowed = (codepoint >= 'A' && codepoint <= 'Z') || (codepoint >= 'a' && codepoint <= 'z')
            || (codepoint >= '0' && codepoint <= '9') || codepoint == ' ' || codepoint == '_' || codepoint == '.' || codepoint == '-';
        if (allowed && nameBuffer.length() < MAX_GAME_NAME) nameBuffer.appendCodePoint(codepoint);
        return true;
    }

    private static void commitNameEdit() {
        if (!editingName) return;
        editingName = false;
        String name = nameBuffer.toString().trim();
        if (StandaloneExporter.isValidExecutableName(name)) {
            gameName = name;
        } else {
            setStatus("INVALID GAME NAME: START WITH A LETTER OR DIGIT; USE LETTERS, DIGITS, SPACE, . - _", true, 0.0f);
        }
    }

    private static void startExport(EditorWorkspace workspace, File project) {
        if (exportDir == null) { setStatus("SELECT AN EXPORT PATH", true, 0.0f); return; }
        if (startupScene.isEmpty()) { setStatus("SELECT A STARTUP SCENE", true, 0.0f); return; }
        if (iconFile != null && !StandaloneExporter.isValidIconFor(iconFile, platform)) {
            setStatus(platform.label + " NEEDS A ." + platform.iconExtension().toUpperCase() + " ICON (OR CLEAR IT)", true, 0.0f);
            return;
        }

        if (platform == Platform.host()) {
            launchExport(project, platform, null);
            return;
        }
        // Cross-platform builds embed the target's runtime; pick its JDK off the main thread, then launch
        Platform target = platform;
        workspace.runNativeDialogAsync(() -> NativeFileDialog.selectFolderDialog(
                "Select " + target.label + " JDK home (contains jmods/) or jmods package for the embedded runtime",
                System.getProperty("user.home") + File.separator), jdk -> {
            if (jdk == null) { UISoundPlayer.play(UISound.CLOSE_MODAL); return; }
            File targetJdk = new File(jdk);
            if (StandaloneExporter.jmodsDir(targetJdk) == null) {
                setStatus("SELECTED FOLDER HAS NO JMODS", true, 0.0f);
                return;
            }
            if (running) return;
            launchExport(project, target, targetJdk);
        });
    }

    private static void launchExport(File project, Platform platform, File targetJdk) {
        UISoundPlayer.play(UISound.SPAWN);
        StandaloneExporter.Request request = new StandaloneExporter.Request(project, exportDir, gameName, platform, startupScene,
            targetJdk, includeHaptics, iconFile, signIdentity(), notarize() ? MacSigning.DEFAULT_NOTARY_PROFILE : null);
        running = true;
        setStatus("STARTING EXPORT", false, 0.01f);
        Thread worker = new Thread(() -> {
            try {
                StandaloneExporter exporter = new StandaloneExporter(request, (f, msg) -> setStatus(msg, false, f));
                File out = exporter.export();
                setStatus("BUILD READY: " + out.getAbsolutePath(), false, 1.0f);
                System.out.println("[Exporter] Build ready: " + out.getAbsolutePath());
                if (exporter.usedPrebuiltWindowsLauncher()) {
                    System.out.println("[Exporter] WARNING: " + StandaloneExporter.SMART_APP_CONTROL_WARNING.replace("\n\n", " "));
                    NativeFileDialog.showWarning("Export Standalone Build",
                        "Build ready:\n" + out.getAbsolutePath() + "\n\n" + StandaloneExporter.SMART_APP_CONTROL_WARNING);
                }
            } catch (Exception e) {
                String msg = (e.getMessage() != null) ? e.getMessage() : e.toString();
                System.err.println("[Exporter] Export failed: " + msg);
                setStatus("EXPORT FAILED: " + msg, true, 1.0f);
                // The status line truncates long messages, so the whole reason also goes in a native dialog
                NativeFileDialog.showError("Export Standalone Build", "Export failed:\n" + msg);
            } finally {
                running = false;
            }
        }, "StandaloneExporter");
        worker.setDaemon(true);
        worker.start();
    }

    /**
     * FILE > Package .rmod: opens the folder picker straight away (starting in the Creation Kit mod being authored,
     * else the project's Mods/), then packages the chosen mod into {@code <project>/Build/Mods/} in the background.
     * The result is reported with a native dialog, and on this modal's status line when it is open.
     */
    public static void promptPackageMod(EditorWorkspace workspace) {
        if (workspace == null || !workspace.hasActiveProject()) return;
        if (running) {
            NativeFileDialog.showError("Package .rmod", "A build or mod package is already running.");
            return;
        }
        File project = new File(workspace.getActiveProjectPath()).getAbsoluteFile();
        UISoundPlayer.play(UISound.OPEN_MODAL);
        com.retro.engine.modding.ModManifest active = com.retro.engine.modding.ModWorkspace.activeMod();
        File mods = new File(project, com.retro.engine.modding.ModLoader.MODS_DIR);
        File start = (active != null) ? active.root : (mods.isDirectory() ? mods : project);
        // Folder picker off the main thread; packaging itself already runs on its own worker
        workspace.runNativeDialogAsync(() -> NativeFileDialog.selectFolderDialog(
                "Package .rmod: select the mod folder (contains mod.json)", start.getAbsolutePath() + File.separator), picked -> {
            if (picked == null) { UISoundPlayer.play(UISound.CLOSE_MODAL); return; }
            File dir = new File(picked).getAbsoluteFile();
            if (!new File(dir, com.retro.engine.modding.ModManifest.FILE_NAME).isFile()) {
                setStatus("SELECTED FOLDER HAS NO MOD.JSON", true, 0.0f);
                NativeFileDialog.showError("Package .rmod", "The selected folder has no mod.json:\n" + dir.getAbsolutePath());
                return;
            }
            if (running) return;
            startPackaging(dir, new File(project, "Build/Mods"));
        });
    }

    private static void startPackaging(File modFolder, File outputDir) {
        UISoundPlayer.play(UISound.SPAWN);
        running = true;
        setStatus("PACKAGING " + modFolder.getName().toUpperCase(), false, 0.01f);
        Thread worker = new Thread(() -> {
            try {
                File out = com.retro.engine.modding.ModPackager.packageMod(modFolder, outputDir, (f, msg) -> setStatus(msg, false, f));
                NativeFileDialog.showInfo("Package .rmod", "Mod packaged:\n" + out.getAbsolutePath());
            } catch (Exception e) {
                String msg = (e.getMessage() != null) ? e.getMessage() : e.toString();
                System.err.println("[ModPackager] Packaging failed: " + msg);
                setStatus("PACKAGING FAILED: " + msg, true, 1.0f);
                NativeFileDialog.showError("Package .rmod", "Packaging failed:\n" + msg);
            } finally {
                running = false;
            }
        }, "ModPackager");
        worker.setDaemon(true);
        worker.start();
    }

    /** Fixed export folder used by non-interactive/test exports. */
    public static final File TEST_EXPORT_DIR = new File("/tmp/RetroExportTest");

    /**
     * Non-interactive export for tests/CI: no NativeFileDialog prompts, runs synchronously on the calling thread.
     * Writes into {@link #TEST_EXPORT_DIR}; {@code gameDataOnly} stops after the RpackCooker batch step (no jpackage).
     */
    public static File exportNonInteractive(File project, String scene, Platform target, boolean gameDataOnly) throws Exception {
        File targetJdk = (target == Platform.host()) ? null : new File(System.getProperty("java.home"));
        StandaloneExporter.Request request = new StandaloneExporter.Request(project.getAbsoluteFile(), TEST_EXPORT_DIR,
            sanitizeName(project.getName()), target, scene, targetJdk, StandaloneExporter.projectUsesHaptics(project));
        StandaloneExporter exporter = new StandaloneExporter(request, (f, msg) -> {
            setStatus(msg, false, f);
            System.out.println("[Exporter] " + Math.round(f * 100) + "% " + msg);
        });
        return gameDataOnly ? exporter.exportGameDataOnly() : exporter.export();
    }

    private static void setStatus(String message, boolean isError, float fraction) {
        status = (message != null) ? message.replace('\n', ' ') : "";
        statusIsError = isError;
        progress = fraction;
    }

    // ------------------------------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------------------------------

    /** "Assets/..." path relative to the project, or null when the file is not under the project's Assets/. */
    private static String projectRelative(File project, String path) {
        if (path == null || path.isBlank()) return null;
        java.nio.file.Path assets = new File(project, AssetDatabase.ASSETS_DIR).getAbsoluteFile().toPath().normalize();
        java.nio.file.Path p = new File(path).getAbsoluteFile().toPath().normalize();
        if (!p.startsWith(assets)) return null;
        return AssetDatabase.ASSETS_DIR + "/" + assets.relativize(p).toString().replace('\\', '/');
    }

    private static String sanitizeName(String name) {
        String clean = (name != null) ? name.replaceAll("[^A-Za-z0-9 _.-]", "").trim() : "";
        while (clean.startsWith(".") || clean.startsWith("-") || clean.startsWith("_") || clean.startsWith(" ")) clean = clean.substring(1);
        return StandaloneExporter.isValidExecutableName(clean) ? clean : DEFAULT_GAME_NAME;
    }

    private static boolean inRow(float x, float y, float midY) {
        return inRect(x, y, BTN_X0, midY - ROW_H * 0.5f, BTN_X1, midY + ROW_H * 0.5f)
            || inRect(x, y, WELL_X0, midY - ROW_H * 0.5f, WELL_X1, midY + ROW_H * 0.5f);
    }

    private static boolean inRect(float x, float y, float x0, float y0, float x1, float y1) {
        return x >= x0 && x <= x1 && y >= y0 && y <= y1;
    }

    private static void centeredTextIn(UIGeometryBatch.Buffer buffer, String text, float x0, float x1, float midY, float size, int rgb) {
        float w = UIGeometryBatch.textWidth(buffer, text, size);
        float x = x0 + Math.max(0.0f, ((x1 - x0) - w) * 0.5f);
        UIGeometryBatch.addBoundedText(buffer, text, x, midY + size * 0.009f, x1 + 0.001f, size, rgb, 1.0f);
    }
}
