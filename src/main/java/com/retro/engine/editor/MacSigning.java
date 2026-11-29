package com.retro.engine.editor;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Developer ID signing and notarization for exported macOS games, so they open on other Macs without Gatekeeper's
 * "cannot be opened" block. Mirrors what {@code ./gradlew notarizeEditor} does for the editor:
 * <ol>
 *   <li>re-sign every dylib inside the jars (the notary service inspects them; LWJGL ships them unsigned or ad-hoc)
 *       and refresh the {@code .sha1} files LWJGL checks them against,</li>
 *   <li>sign every loose Mach-O file, then the embedded runtime, then the app, with the hardened runtime, a secure
 *       timestamp and the JVM's entitlements (JIT, writable code memory, unsigned extracted libraries),</li>
 *   <li>optionally zip, submit to {@code notarytool}, staple the ticket and ask Gatekeeper.</li>
 * </ol>
 * Needs a "Developer ID Application" certificate in the login keychain (Apple Developer Program), and for
 * notarization a keychain profile made once with {@code xcrun notarytool store-credentials}.
 */
public final class MacSigning {

    /** Profile name the docs tell developers to store; the editor's own notarizeEditor task uses the same default. */
    public static final String DEFAULT_NOTARY_PROFILE = "RetroEngine-notary";

    /** Same entitlements as packaging/macos/entitlements.plist (the editor's). */
    static final String ENTITLEMENTS = """
        <?xml version="1.0" encoding="UTF-8"?>
        <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
        <plist version="1.0">
        <dict>
            <key>com.apple.security.cs.allow-jit</key>
            <true/>
            <key>com.apple.security.cs.allow-unsigned-executable-memory</key>
            <true/>
            <key>com.apple.security.cs.disable-library-validation</key>
            <true/>
        </dict>
        </plist>
        """;

    private static final Pattern IDENTITY = Pattern.compile("\"(Developer ID Application: [^\"]+)\"");

    private MacSigning() {}

    public interface Progress {
        void report(String message);
    }

    /** "Developer ID Application: ..." identities in the keychain, or an empty list (also off macOS or on error). */
    public static List<String> findDeveloperIdIdentities() {
        List<String> out = new ArrayList<>();
        if (!System.getProperty("os.name", "").toLowerCase().contains("mac")) return out;
        try {
            Result r = exec(List.of("security", "find-identity", "-v", "-p", "codesigning"), 15);
            Matcher m = IDENTITY.matcher(r.output);
            while (m.find()) if (!out.contains(m.group(1))) out.add(m.group(1));
        } catch (IOException e) {
            // No security tool, so nothing to offer
        }
        return out;
    }

    /** Signs {@code app} for distribution. Throws with codesign's output on failure. */
    public static void sign(File app, String identity, Progress progress) throws IOException {
        Path contents = app.toPath().resolve("Contents");
        if (!Files.isDirectory(contents)) throw new IOException("not an app bundle: " + app);
        Path entitlements = Files.createTempFile("retro-entitlements", ".plist");
        try {
            Files.writeString(entitlements, ENTITLEMENTS, StandardCharsets.UTF_8);

            progress.report("SIGNING NATIVE LIBRARIES IN JARS");
            Path appJars = contents.resolve("app");
            if (Files.isDirectory(appJars)) {
                try (Stream<Path> jars = Files.list(appJars)) {
                    for (Path jar : jars.filter(p -> p.getFileName().toString().endsWith(".jar")).sorted().toList()) {
                        signDylibsInJar(jar, identity);
                    }
                }
            }

            progress.report("SIGNING RUNTIME AND LAUNCHER");
            // Inside-out: deepest files first, the runtime bundle, then the app
            List<Path> machO;
            try (Stream<Path> walk = Files.walk(contents)) {
                machO = walk.filter(Files::isRegularFile).filter(p -> !Files.isSymbolicLink(p)).filter(MacSigning::isMachO)
                        .sorted((a, b) -> Integer.compare(b.getNameCount(), a.getNameCount())).toList();
            }
            for (Path f : machO) codesign(f, identity, entitlements);
            Path runtime = contents.resolve("runtime");
            if (Files.isDirectory(runtime)) codesign(runtime, identity, entitlements);
            codesign(app.toPath(), identity, entitlements);

            Result verify = exec(List.of("codesign", "--verify", "--strict", "--deep", "--verbose=2", app.getAbsolutePath()), 120);
            if (verify.code != 0) throw new IOException("codesign --verify failed:\n" + verify.output.strip());
        } finally {
            Files.deleteIfExists(entitlements);
        }
    }

    /**
     * Submits the signed app to Apple's notary service, waits (usually a few minutes), staples the ticket and runs a
     * Gatekeeper check. Returns a one-line summary; throws with notarytool's log hint on rejection.
     */
    public static String notarize(File app, String keychainProfile, Progress progress) throws IOException {
        Path zip = app.toPath().resolveSibling(app.getName().replace(".app", "") + "-notarize.zip");
        try {
            progress.report("ZIPPING FOR NOTARIZATION");
            Files.deleteIfExists(zip);
            check(exec(List.of("ditto", "-c", "-k", "--keepParent", app.getAbsolutePath(), zip.toString()), 600), "ditto");

            progress.report("WAITING FOR APPLE NOTARY SERVICE (USUALLY A FEW MINUTES)");
            Result submit = exec(List.of("xcrun", "notarytool", "submit", zip.toString(),
                    "--keychain-profile", keychainProfile, "--wait"), 3600);
            String out = submit.output;
            if (out.contains("No Keychain password item found") || out.contains("keychain profile")) {
                throw new IOException("No notarytool profile \"" + keychainProfile + "\". Create it once with: xcrun notarytool "
                        + "store-credentials " + keychainProfile + " --apple-id <id> --team-id <TEAMID>");
            }
            if (submit.code != 0 || !out.contains("status: Accepted")) {
                Matcher id = Pattern.compile("id: ([0-9a-f-]{36})").matcher(out);
                String hint = id.find() ? " See why with: xcrun notarytool log " + id.group(1) + " --keychain-profile " + keychainProfile : "";
                throw new IOException("Notarization was not accepted." + hint + "\n" + out.strip());
            }
        } finally {
            Files.deleteIfExists(zip);
        }

        progress.report("STAPLING NOTARIZATION TICKET");
        check(exec(List.of("xcrun", "stapler", "staple", app.getAbsolutePath()), 300), "stapler");
        Result gatekeeper = exec(List.of("spctl", "--assess", "--type", "execute", "-vv", app.getAbsolutePath()), 120);
        check(gatekeeper, "Gatekeeper check (spctl)");
        return "notarized and stapled";
    }

    // --- Jars ---

    /**
     * Re-signs each dylib in {@code jar} in place. LWJGL verifies every loaded native against a
     * {@code META-INF/.../<lib>.sha1} found in both the natives jar and its classes jar
     * ({@code lwjgl-glfw-natives-macos-arm64.jar} -> {@code lwjgl-glfw.jar}), so both are refreshed.
     */
    static void signDylibsInJar(Path jar, String identity) throws IOException {
        Path scratch = Files.createTempDirectory("retro-sign-jar");
        try {
            Map<String, String> hashes = new java.util.LinkedHashMap<>();
            try (FileSystem zip = FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), Map.of())) {
                List<Path> dylibs;
                try (Stream<Path> walk = Files.walk(zip.getPath("/"))) {
                    dylibs = walk.filter(p -> p.toString().endsWith(".dylib")).toList();
                }
                if (dylibs.isEmpty()) return;
                for (Path inJar : dylibs) {
                    String rel = inJar.toString().substring(1);
                    Path local = scratch.resolve(rel);
                    Files.createDirectories(local.getParent());
                    Files.copy(inJar, local, StandardCopyOption.REPLACE_EXISTING);
                    check(exec(List.of("codesign", "--force", "--timestamp", "--options", "runtime", "--sign", identity,
                            local.toString()), 120), "codesign " + rel);
                    Files.copy(local, inJar, StandardCopyOption.REPLACE_EXISTING);
                    String hex = sha1(local);
                    Path sha = zip.getPath("/META-INF/" + rel + ".sha1");
                    if (Files.exists(sha)) {
                        Files.writeString(sha, hex + "\n", StandardCharsets.UTF_8);
                        hashes.put("META-INF/" + rel + ".sha1", hex);
                    }
                }
            }
            if (hashes.isEmpty()) return;
            String name = jar.getFileName().toString();
            Path classesJar = jar.resolveSibling(name.replaceAll("-natives-macos(-arm64)?", ""));
            if (classesJar.equals(jar) || !Files.isRegularFile(classesJar)) {
                throw new IOException("no classes jar for " + name + " (LWJGL's hash check would refuse the re-signed library)");
            }
            try (FileSystem zip = FileSystems.newFileSystem(URI.create("jar:" + classesJar.toUri()), Map.of())) {
                for (Map.Entry<String, String> e : hashes.entrySet()) {
                    Path sha = zip.getPath("/" + e.getKey());
                    if (sha.getParent() != null) Files.createDirectories(sha.getParent());
                    Files.writeString(sha, e.getValue() + "\n", StandardCharsets.UTF_8);
                }
            }
        } finally {
            StandaloneExporter.deleteRecursively(scratch);
        }
    }

    private static String sha1(Path file) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(Files.readAllBytes(file)));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    // --- Helpers ---

    /** Thin, 64-bit or universal Mach-O (a Java class file shares the universal magic but has a large version word). */
    static boolean isMachO(Path f) {
        try (InputStream in = Files.newInputStream(f)) {
            byte[] h = in.readNBytes(8);
            if (h.length < 8) return false;
            int magic = ((h[0] & 0xFF) << 24) | ((h[1] & 0xFF) << 16) | ((h[2] & 0xFF) << 8) | (h[3] & 0xFF);
            int next = ((h[4] & 0xFF) << 24) | ((h[5] & 0xFF) << 16) | ((h[6] & 0xFF) << 8) | (h[7] & 0xFF);
            return switch (magic) {
                case 0xFEEDFACF, 0xCFFAEDFE, 0xFEEDFACE, 0xCEFAEDFE -> true;
                case 0xCAFEBABE -> next > 0 && next < 16;
                default -> false;
            };
        } catch (IOException e) {
            return false;
        }
    }

    private static void codesign(Path target, String identity, Path entitlements) throws IOException {
        check(exec(List.of("codesign", "--force", "--timestamp", "--options", "runtime", "--entitlements", entitlements.toString(),
                "--sign", identity, target.toString()), 300), "codesign " + target.getFileName());
    }

    record Result(int code, String output) {}

    private static Result exec(List<String> cmd, int timeoutSeconds) throws IOException {
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        byte[] out;
        try (InputStream in = p.getInputStream()) {
            out = in.readAllBytes();
        }
        try {
            if (!p.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException(cmd.get(0) + " timed out");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroyForcibly();
            throw new IOException(cmd.get(0) + " interrupted");
        }
        return new Result(p.exitValue(), new String(out, StandardCharsets.UTF_8));
    }

    private static void check(Result r, String what) throws IOException {
        if (r.code != 0) throw new IOException(what + " failed (exit " + r.code + "): " + r.output.strip());
    }
}
