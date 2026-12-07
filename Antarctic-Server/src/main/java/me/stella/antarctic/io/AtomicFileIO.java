package me.stella.antarctic.io;

import javax.annotation.Nullable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

/**
 * Crash-safe atomic file writer and non-destructive quarantine utilities.
 */
public final class AtomicFileIO {

    private static final DateTimeFormatter QUARANTINE_STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    @FunctionalInterface
    public interface OutputWriter {
        void write(OutputStream out) throws IOException;
    }

    private static final class NonClosingOutputStream extends OutputStream {
        private final FileOutputStream out;

        NonClosingOutputStream(FileOutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            this.out.write(b);
        }

        @Override
        public void write(byte[] b) throws IOException {
            this.out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            this.out.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            this.out.flush();
        }

        @Override
        public void close() throws IOException {
            // Leave the underlying FileOutputStream open so writeAtomic can flush and fsync its FD.
            this.out.flush();
        }
    }

    private AtomicFileIO() {
    }

    public static void writeAtomic(File target, @Nullable File backup, boolean fsync, OutputWriter writer) throws IOException {
        Objects.requireNonNull(target, "target");
        writeAtomic(target.toPath(), backup != null ? backup.toPath() : null, fsync, writer);
    }

    public static void writeAtomic(Path target, @Nullable Path backup, boolean fsync, OutputWriter writer) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(writer, "writer");

        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        Path tmp = target.resolveSibling(target.getFileName().toString() + ".tmp");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp.toFile())) {
                writer.write(new NonClosingOutputStream(fos));
                fos.flush();
                if (fsync) {
                    fos.getFD().sync();
                }
            }

            if (backup != null && Files.isRegularFile(target) && Files.size(target) > 0L) {
                backupExisting(target, backup);
            }

            moveAtomic(tmp, target);
        } catch (Throwable t) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException cleanupEx) {
                t.addSuppressed(cleanupEx);
            }
            if (t instanceof IOException) {
                throw (IOException) t;
            }
            if (t instanceof RuntimeException) {
                throw (RuntimeException) t;
            }
            if (t instanceof Error) {
                throw (Error) t;
            }
            throw new IOException(t);
        }
    }

    public static void writeAtomicBytes(Path target, @Nullable Path backup, boolean fsync, byte[] data) throws IOException {
        Objects.requireNonNull(data, "data");
        writeAtomic(target, backup, fsync, out -> out.write(data));
    }

    public static void writeAtomicString(Path target, @Nullable Path backup, boolean fsync, String content) throws IOException {
        Objects.requireNonNull(content, "content");
        writeAtomicBytes(target, backup, fsync, content.getBytes(StandardCharsets.UTF_8));
    }

    @Nullable
    public static Path quarantine(Path corruptFile) throws IOException {
        Objects.requireNonNull(corruptFile, "corruptFile");
        if (!Files.exists(corruptFile)) {
            return null;
        }

        Path parent = corruptFile.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        String baseName = corruptFile.getFileName().toString() + "." + QUARANTINE_STAMP.format(LocalDateTime.now());
        Path dest = corruptFile.resolveSibling(baseName + ".corrupt");
        int suffix = 1;
        while (Files.exists(dest)) {
            dest = corruptFile.resolveSibling(baseName + "-" + suffix + ".corrupt");
            suffix++;
        }

        try {
            Files.move(corruptFile, dest, StandardCopyOption.ATOMIC_MOVE);
            return dest;
        } catch (IOException ignored) {
            // Fall through to standard move or copy.
        }

        try {
            Files.move(corruptFile, dest);
            return dest;
        } catch (IOException moveEx) {
            Files.copy(corruptFile, dest, StandardCopyOption.REPLACE_EXISTING);
            return dest;
        }
    }

    @Nullable
    public static Path copyBackupOnce(Path source, Path dest) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(dest, "dest");
        if (Files.exists(dest)) {
            return dest;
        }
        if (!Files.exists(source)) {
            return null;
        }
        Path parent = dest.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.copy(source, dest);
        return dest;
    }

    private static void backupExisting(Path target, Path backup) throws IOException {
        Path backupParent = backup.getParent();
        if (backupParent != null) {
            Files.createDirectories(backupParent);
        }
        try {
            Files.deleteIfExists(backup);
            Files.createLink(backup, target);
            return;
        } catch (UnsupportedOperationException | IOException | SecurityException ignored) {
            // Fall back to copy when hard links are unavailable on the target filesystem.
        }
        Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void moveAtomic(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
