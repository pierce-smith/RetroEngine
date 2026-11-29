package com.retro.engine.core;

/**
 * The text of the editor's Help > About box: engine version and build, the graphics backend and GPU in use, the Java
 * runtime and the OS. The backend loader and the Vulkan device fill in the graphics part once they know it.
 */
public final class AboutInfo {

    public static final String TITLE = "About RetroEngine";

    private static volatile String graphicsApi;
    private static volatile String gpuName;

    private AboutInfo() {}

    /** The graphics API the editor runs on, e.g. "Vulkan 1.3" or "Metal 3". */
    public static void setGraphicsApi(String api) { graphicsApi = blankToNull(api); }

    /** The GPU the backend picked, when it reports one. */
    public static void setGpuName(String name) { gpuName = blankToNull(name); }

    /** The About text. Plain text, without quotes or apostrophes, which the native message box can't show. */
    public static String text() {
        StringBuilder sb = new StringBuilder(320);
        sb.append("RetroEngine ").append(EngineVersion.VERSION).append('\n');
        sb.append("Build ").append(EngineVersion.BUILD_ID).append("\n\n");
        sb.append("Graphics: ").append(graphicsLine()).append('\n');
        sb.append("Java ").append(System.getProperty("java.version", "?"));
        String vendor = System.getProperty("java.vendor");
        if (vendor != null && !vendor.isBlank()) sb.append(" (").append(vendor).append(')');
        sb.append('\n');
        sb.append(System.getProperty("os.name", "?")).append(' ').append(System.getProperty("os.version", ""))
          .append(" (").append(System.getProperty("os.arch", "?")).append(")\n\n");
        sb.append("A cross-platform 3D engine and editor in Java 25 and LWJGL 3.4.\n");
        sb.append("Copyright 2026 Pierce Smith. Apache License 2.0.\n");
        sb.append("Third-party licenses are listed in NOTICE.txt.");
        return sb.toString().replace('"', ' ').replace('\'', ' ');
    }

    static String graphicsLine() {
        String api = graphicsApi, gpu = gpuName;
        if (api == null && gpu == null) return "not started";
        if (api == null) return gpu;
        return gpu == null ? api : api + " on " + gpu;
    }

    /** For tests: forget what the backend reported. */
    static void reset() {
        graphicsApi = null;
        gpuName = null;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
