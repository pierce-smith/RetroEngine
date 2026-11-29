package com.retro.engine.scripting;

import com.retro.engine.core.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Compiles a game's scripts on a background thread while it starts. Each script takes 30 to 80 ms to compile, so a
 * level that uses scripts the title screen didn't would otherwise stop the game for the sum of them.
 *
 * <p>Results are handed out once. A script the game needs before the background thread reaches it is compiled on the
 * spot, as before, and the background thread skips it. A result is only used if the source file is unchanged and the
 * script's parent class loader (the engine's, or the mod chain's) is the one it was compiled against.
 */
public final class ScriptPrecompiler {

    private record Key(String path, long modified, long length) {}

    private record Outcome(ClassLoader parent, ScriptCompiler.ScriptClassLoader loader, ScriptCompiler.CompileException error) {}

    private static final Map<Key, CompletableFuture<Outcome>> RESULTS = new ConcurrentHashMap<>();
    /** Sources the game already compiled itself; the worker skips them. Keys only, so no class loader is retained. */
    private static final java.util.Set<Key> HANDLED = ConcurrentHashMap.newKeySet();
    private static volatile Thread worker;

    private ScriptPrecompiler() {}

    /** Starts compiling every {@code .java} file under {@code assetsRoot} against {@code parent}, unless it's running. */
    public static synchronized void start(File assetsRoot, ClassLoader parent) {
        if (!ScriptCompiler.isAvailable() || assetsRoot == null || !assetsRoot.isDirectory()) return;
        if (worker != null && worker.isAlive()) return;
        List<File> sources;
        try (Stream<Path> walk = Files.walk(assetsRoot.toPath())) {
            sources = walk.filter(p -> p.getFileName().toString().endsWith(".java")).filter(Files::isRegularFile)
                    .map(Path::toFile).sorted().toList();
        } catch (IOException e) {
            return;
        }
        if (sources.isEmpty()) return;
        Thread t = new Thread(() -> {
            long t0 = System.nanoTime();
            int compiled = 0;
            for (File f : sources) {
                Key key = key(f);
                if (key == null || HANDLED.contains(key)) continue;
                CompletableFuture<Outcome> mine = new CompletableFuture<>();
                if (RESULTS.putIfAbsent(key, mine) != null) continue; // The game got there first
                mine.complete(compile(f, parent));
                compiled++;
            }
            Log.info("ScriptPrecompiler", "Compiled " + compiled + " script(s) in the background in "
                    + Math.round((System.nanoTime() - t0) / 1e6) + " ms.");
        }, "ScriptPrecompiler");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        worker = t;
        t.start();
    }

    /**
     * Compiles {@code source} over {@code parent}, using (or waiting for) the background result when there is a
     * matching one.
     */
    static ScriptCompiler.ScriptClassLoader compile(File source, ClassLoader parent, boolean usePrecompiled) throws ScriptCompiler.CompileException {
        Key key = usePrecompiled ? key(source) : null;
        if (key != null) {
            HANDLED.add(key);
            CompletableFuture<Outcome> mine = new CompletableFuture<>();
            CompletableFuture<Outcome> existing = RESULTS.putIfAbsent(key, mine);
            if (existing == null) {
                // Not started in the background: compile here; the worker sees the entry and skips the file
                Outcome o = compile(source, parent);
                mine.complete(o);
                RESULTS.remove(key, mine);
                return unwrap(o);
            }
            Outcome o = existing.join();
            RESULTS.remove(key, existing);
            if (o.parent == parent) return unwrap(o);
        }
        return ScriptCompiler.compile(source, parent);
    }

    /** Drops results not yet taken, e.g. when the project or the mod chain changes. */
    public static void clear() {
        RESULTS.clear();
        HANDLED.clear();
    }

    private static Outcome compile(File f, ClassLoader parent) {
        try {
            return new Outcome(parent, ScriptCompiler.compile(f, parent), null);
        } catch (ScriptCompiler.CompileException e) {
            return new Outcome(parent, null, e);
        } catch (RuntimeException e) {
            return new Outcome(parent, null, new ScriptCompiler.CompileException("compiler crashed: " + e));
        }
    }

    private static ScriptCompiler.ScriptClassLoader unwrap(Outcome o) throws ScriptCompiler.CompileException {
        if (o.error != null) throw o.error;
        return o.loader;
    }

    private static Key key(File f) {
        try {
            File c = f.getCanonicalFile();
            return new Key(c.getPath(), c.lastModified(), c.length());
        } catch (IOException e) {
            return null;
        }
    }
}
