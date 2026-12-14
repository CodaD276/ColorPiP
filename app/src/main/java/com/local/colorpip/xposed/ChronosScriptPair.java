package com.local.colorpip.xposed;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Commit both validated scripts before Chronos starts. Never update a re-extracted package. */
final class ChronosScriptPair {
    private ChronosScriptPair() {}

    interface Rename { void move(Path from, Path to) throws IOException; }

    private static void replace(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static void install(Path main, Path worker, String a, String b, String[] updated) throws IOException {
        install(main, worker, a, b, updated, ChronosScriptPair::replace);
    }

    static void install(Path main, Path worker, String a, String b, String[] updated, Rename rename)
            throws IOException {
        Path dir = main.getParent();
        Path first = null, second = null, rollback = null;
        try {
            first = Files.createTempFile(dir, "colorpip-worker", ".tmp");
            second = Files.createTempFile(dir, "colorpip-main", ".tmp");
            rollback = Files.createTempFile(dir, "colorpip-worker", ".bak");
            Files.writeString(first, updated[1]);
            Files.writeString(second, updated[0]);
            Files.writeString(rollback, b);
            if (!Files.readString(main).equals(a) || !Files.readString(worker).equals(b))
                throw new IOException("Chronos package changed during validation");
            rename.move(first, worker);
            try {
                rename.move(second, main);
            } catch (IOException | RuntimeException failure) {
                try {
                    replace(rollback, worker);
                } catch (IOException | RuntimeException restore) {
                    rollback = null; // Leave the original bytes on disk for recovery.
                    failure.addSuppressed(restore);
                }
                throw failure;
            }
        } finally {
            if (first != null) Files.deleteIfExists(first);
            if (second != null) Files.deleteIfExists(second);
            if (rollback != null) Files.deleteIfExists(rollback);
        }
    }
}
