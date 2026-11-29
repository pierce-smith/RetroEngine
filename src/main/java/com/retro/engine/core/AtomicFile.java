package com.retro.engine.core;

import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

/** Replaces a file all at once: a crash or full disk at any point leaves either the old file or the new one, never half of each. */
public final class AtomicFile {

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    /** Waits between refused renames on Windows, in milliseconds: about 1.3 seconds in all before giving up. */
    private static final int[] RETRY_DELAYS_MS = {10, 20, 40, 80, 150, 250, 300, 400};

    private AtomicFile() {}

    public static void write(File target, byte[] bytes) throws IOException {
        Path path = target.getAbsoluteFile().toPath();
        Files.createDirectories(path.getParent());
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true); // The bytes must be on disk before the rename can make them the real file
            }
            replace(temp, path);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Moves {@code source} over {@code target}, atomically where the file system allows it.
     *
     * <p>Windows refuses to replace a file while another process has it open without delete sharing. Antivirus scans,
     * the search indexer and sync clients (OneDrive, Dropbox) do that for a moment right after every write, so a save
     * can fail at random with "access denied" or "used by another process". On Windows a refused move is retried for
     * about a second before the error is thrown. Elsewhere a rename replaces an open file, so nothing is retried.
     */
    public static void replace(Path source, Path target) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                try {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
                }
                return;
            } catch (FileSystemException e) {
                if (!WINDOWS || attempt >= RETRY_DELAYS_MS.length || !isSharingViolation(e)) throw e;
                try {
                    Thread.sleep(RETRY_DELAYS_MS[attempt]);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    InterruptedIOException io = new InterruptedIOException("Interrupted while replacing " + target);
                    io.addSuppressed(e);
                    throw io;
                }
            }
        }
    }

    /**
     * Access denied, or Windows' generic "used by another process" (reported as a plain FileSystemException).
     * Subclasses such as NoSuchFileException and FileAlreadyExistsException won't clear up by waiting.
     */
    static boolean isSharingViolation(FileSystemException e) {
        return e instanceof AccessDeniedException || e.getClass() == FileSystemException.class;
    }
}
