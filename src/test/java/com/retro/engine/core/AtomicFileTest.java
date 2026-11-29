package com.retro.engine.core;

import com.sun.nio.file.ExtendedOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AtomicFileTest {

    @Test
    void writeReplacesExistingFileAndLeavesNoTemp(@TempDir Path dir) throws IOException {
        Path target = dir.resolve("scene.rscene");
        AtomicFile.write(target.toFile(), new byte[]{1, 2, 3});
        AtomicFile.write(target.toFile(), new byte[]{4, 5});
        assertArrayEquals(new byte[]{4, 5}, Files.readAllBytes(target));
        assertFalse(Files.exists(dir.resolve("scene.rscene.tmp")));
    }

    @Test
    void writeCreatesMissingParentFolders(@TempDir Path dir) throws IOException {
        Path target = dir.resolve("Assets").resolve("Animations").resolve("clip.ranim");
        AtomicFile.write(target.toFile(), new byte[]{7});
        assertArrayEquals(new byte[]{7}, Files.readAllBytes(target));
    }

    @Test
    void onlyLockStyleErrorsCountAsSharingViolations() {
        assertTrue(AtomicFile.isSharingViolation(new AccessDeniedException("x")));
        assertTrue(AtomicFile.isSharingViolation(new FileSystemException("x", null, "used by another process")));
        assertFalse(AtomicFile.isSharingViolation(new NoSuchFileException("x")));
    }

    /**
     * What antivirus, the search indexer and OneDrive do right after a save: hold the file open without delete sharing,
     * which makes Windows refuse the rename. The save has to wait it out instead of failing.
     */
    @Test
    @EnabledOnOs(OS.WINDOWS)
    void writeWaitsOutABriefLockOnWindows(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("project.rproj");
        Files.write(target, new byte[]{1});
        CountDownLatch locked = new CountDownLatch(1);
        Thread scanner = new Thread(() -> {
            try (FileChannel ignored = FileChannel.open(target, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE)) {
                locked.countDown();
                Thread.sleep(250);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        scanner.start();
        assertTrue(locked.await(5, TimeUnit.SECONDS));

        AtomicFile.write(target.toFile(), new byte[]{2});
        scanner.join();
        assertArrayEquals(new byte[]{2}, Files.readAllBytes(target));
        assertFalse(Files.exists(dir.resolve("project.rproj.tmp")));
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void writeGivesUpOnALockThatNeverClearsAndKeepsTheOldFile(@TempDir Path dir) throws Exception {
        Path target = dir.resolve("save.rsave");
        Files.write(target, new byte[]{1});
        try (FileChannel ignored = FileChannel.open(target, StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE)) {
            assertThrows(FileSystemException.class, () -> AtomicFile.write(target.toFile(), new byte[]{2}));
        }
        assertArrayEquals(new byte[]{1}, Files.readAllBytes(target));
        assertFalse(Files.exists(dir.resolve("save.rsave.tmp")));
    }
}
