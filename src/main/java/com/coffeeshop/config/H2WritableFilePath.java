package com.coffeeshop.config;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;

import org.h2.store.fs.FilePath;
import org.h2.store.fs.disk.FilePathDisk;

/**
 * H2's stock disk provider uses {@link Files#isWritable(Path)} to decide whether an
 * existing database is opened read-only. On some Windows configurations that probe
 * reports a writable file as read-only, while an actual write-open succeeds. This
 * {@code rwfile:} provider uses the authoritative open-for-write probe instead.
 *
 * <p>H2 strips the built-in {@code file:} prefix before resolving the provider, which
 * would bypass a replacement registered under that name. A distinct scheme keeps
 * the provider selected for every H2 file operation.</p>
 */
public final class H2WritableFilePath extends FilePathDisk {

    public static final String SCHEME = "rwfile";
    private static boolean installed;

    private H2WritableFilePath() {
        // Created through getPath() or install().
    }

    /** Registers the {@code rwfile:} provider. Must run before the first H2 connection. */
    public static synchronized void install() {
        if (!installed) {
            FilePath.register(new H2WritableFilePath());
            installed = true;
        }
    }

    @Override
    public H2WritableFilePath getPath(String path) {
        H2WritableFilePath file = new H2WritableFilePath();
        String localPath = path;
        if (localPath.regionMatches(true, 0, SCHEME + ":", 0, SCHEME.length() + 1)) {
            localPath = localPath.substring(SCHEME.length() + 1);
        }
        file.name = translateFileName(localPath);
        return file;
    }

    @Override
    public String getScheme() {
        return SCHEME;
    }

    /**
     * H2 calls {@code toRealPath().toString()} and later resolves that string again
     * when opening the MVStore. Keep the provider prefix so the second lookup cannot
     * fall back to the stock read-only probe.
     */
    @Override
    public String toString() {
        return SCHEME + ":" + name;
    }

    @Override
    public boolean canWrite() {
        try {
            Path path = Paths.get(name);
            if (!Files.exists(path)) {
                return true;
            }
            if (Files.isDirectory(path)) {
                return new File(name).canWrite();
            }
            try (FileChannel ignored = FileChannel.open(path, StandardOpenOption.WRITE)) {
                return true;
            }
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
