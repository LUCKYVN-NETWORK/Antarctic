package me.stella.antarctic.clip;

import io.sigpipe.jbsdiff.InvalidHeaderException;
import io.sigpipe.jbsdiff.Patch;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import org.apache.commons.compress.compressors.CompressorException;

/**
 * Manages the {@code cache/} directory holding {@code mojang_<mcVersion>.jar} and {@code patched_<mcVersion>.jar}.
 * Cache hits verify only the cached patched JAR's SHA-256 and skip both vanilla download and binary patching.
 */
public final class PatchCache {

    public record Result(
        Path patchedJar,
        boolean cacheHit,
        boolean downloadedVanilla,
        boolean patchedBinary,
        long elapsedNanos
    ) {
    }

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration REQUEST_TIMEOUT = Duration.ofMinutes(3);

    private PatchCache() {
    }

    public static Result resolvePatchedJar(
        Path cacheDir,
        PatchMetadata meta,
        Supplier<InputStream> patchStreamSupplier,
        Path vanillaOverride,
        String urlOverride
    ) throws IOException {
        long startNanos = System.nanoTime();
        Files.createDirectories(cacheDir);

        Path patchedJar = cacheDir.resolve("patched_" + meta.mcVersion() + ".jar");
        if (Files.isRegularFile(patchedJar)) {
            String existingHash = HashUtil.sha256Hex(patchedJar);
            if (existingHash.equals(meta.patchedHash())) {
                return new Result(patchedJar, true, false, false, System.nanoTime() - startNanos);
            }
        }

        boolean downloadedVanilla = false;
        Path vanillaJar;
        if (vanillaOverride != null) {
            if (!Files.isRegularFile(vanillaOverride)) {
                throw new IOException("Specified vanilla JAR override does not exist: " + vanillaOverride);
            }
            String actualHash = HashUtil.sha256Hex(vanillaOverride);
            if (!actualHash.equals(meta.originalHash())) {
                throw new IOException(
                    "Vanilla JAR override SHA-256 mismatch: got " + actualHash + ", expected " + meta.originalHash()
                );
            }
            vanillaJar = vanillaOverride;
        } else {
            vanillaJar = cacheDir.resolve("mojang_" + meta.mcVersion() + ".jar");
            if (!Files.isRegularFile(vanillaJar) || !HashUtil.sha256Hex(vanillaJar).equals(meta.originalHash())) {
                downloadVanillaJar(vanillaJar, meta, urlOverride);
                downloadedVanilla = true;
            }
        }

        applyPatchAtomically(vanillaJar, patchedJar, meta, patchStreamSupplier);
        return new Result(patchedJar, false, downloadedVanilla, true, System.nanoTime() - startNanos);
    }

    private static void downloadVanillaJar(Path target, PatchMetadata meta, String urlOverride) throws IOException {
        List<String> urls = new ArrayList<>(2);
        if (urlOverride != null && !urlOverride.isBlank()) {
            urls.add(urlOverride.trim());
        } else {
            urls.add(meta.sourceUrl());
            if (!meta.fallbackUrl().equals(meta.sourceUrl())) {
                urls.add(meta.fallbackUrl());
            }
        }

        HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(CONNECT_TIMEOUT)
            .build();

        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        IOException lastError = null;
        for (String url : urls) {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("User-Agent", "AntarcticClip/" + meta.buildVersion())
                    .GET()
                    .build();
                HttpResponse<Path> response = client.send(request, HttpResponse.BodyHandlers.ofFile(tmp));
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new IOException("HTTP " + response.statusCode() + " downloading " + url);
                }
                String actualHash = HashUtil.sha256Hex(tmp);
                if (!actualHash.equals(meta.originalHash())) {
                    throw new IOException(
                        "Downloaded vanilla JAR SHA-256 mismatch from " + url
                            + ": got " + actualHash + ", expected " + meta.originalHash()
                    );
                }
                moveAtomically(tmp, target);
                return;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                deleteQuietly(tmp);
                throw new IOException("Interrupted while downloading " + url, e);
            } catch (IOException | IllegalArgumentException e) {
                deleteQuietly(tmp);
                lastError = (e instanceof IOException ioe) ? ioe : new IOException(e);
            }
        }
        throw new IOException("Failed to download vanilla " + meta.mcVersion() + " JAR from " + urls, lastError);
    }

    private static void applyPatchAtomically(
        Path vanillaJar,
        Path patchedJar,
        PatchMetadata meta,
        Supplier<InputStream> patchStreamSupplier
    ) throws IOException {
        Path tmp = patchedJar.resolveSibling(patchedJar.getFileName() + ".tmp");
        try {
            byte[] vanillaBytes = Files.readAllBytes(vanillaJar);
            byte[] patchBytes;
            try (InputStream patchIn = patchStreamSupplier.get()) {
                if (patchIn == null) {
                    throw new IOException("Missing embedded patch resource: " + meta.patchResource());
                }
                patchBytes = patchIn.readAllBytes();
            }
            try (OutputStream out = Files.newOutputStream(tmp)) {
                Patch.patch(vanillaBytes, patchBytes, out);
            } catch (CompressorException | InvalidHeaderException e) {
                throw new IOException("Failed to apply BSDIFF40 patch", e);
            }
            // Drop large byte arrays before streaming hash verification
            vanillaBytes = null;
            patchBytes = null;

            String actualHash = HashUtil.sha256Hex(tmp);
            if (!actualHash.equals(meta.patchedHash())) {
                throw new IOException(
                    "Patched JAR SHA-256 mismatch: got " + actualHash + ", expected " + meta.patchedHash()
                );
            }
            moveAtomically(tmp, patchedJar);
        } catch (Throwable t) {
            deleteQuietly(tmp);
            if (t instanceof IOException ioe) {
                throw ioe;
            }
            throw new IOException("Unexpected error applying binary patch", t);
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
        }
    }
}
