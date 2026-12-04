package me.stella.antarctic.clip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Random;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AntarcticClipPerfTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void warmCacheHitSignificantlyOutperformsColdBinaryPatching() throws Exception {
        Path root = tmp.newFolder("perf").toPath();
        Path vanillaJar = root.resolve("vanilla-4mb.jar");
        Path patchedSrcJar = root.resolve("patched-4mb.jar");
        Path patchOut = root.resolve("patch-out");
        Path cacheDir = root.resolve("cache");

        byte[] baseData = new byte[4 * 1024 * 1024];
        new Random(909L).nextBytes(baseData);
        byte[] patchedData = baseData.clone();
        for (int i = 0; i < patchedData.length; i += 256) {
            patchedData[i] ^= 0x33;
        }

        writeJar(vanillaJar, baseData);
        writeJar(patchedSrcJar, patchedData);
        PatchMetadata meta = PatchGenerator.generate(
            vanillaJar, patchedSrcJar, patchOut, "1.12.2", "2026.12", "org.bukkit.craftbukkit.Main"
        );
        Path patchFile = patchOut.resolve("antarctic.patch");

        // Warmup JIT
        for (int i = 0; i < 2; i++) {
            Files.deleteIfExists(cacheDir.resolve("patched_1.12.2.jar"));
            PatchCache.resolvePatchedJar(cacheDir, meta, () -> open(patchFile), vanillaJar, null);
            PatchCache.resolvePatchedJar(cacheDir, meta, () -> open(patchFile), vanillaJar, null);
        }

        final int iterations = 5;
        long coldNanos = 0L;
        long warmNanos = 0L;
        for (int i = 0; i < iterations; i++) {
            Files.deleteIfExists(cacheDir.resolve("patched_1.12.2.jar"));
            PatchCache.Result cold = PatchCache.resolvePatchedJar(cacheDir, meta, () -> open(patchFile), vanillaJar, null);
            coldNanos += cold.elapsedNanos();

            PatchCache.Result warm = PatchCache.resolvePatchedJar(cacheDir, meta, () -> open(patchFile), vanillaJar, null);
            assertTrue(warm.cacheHit());
            assertEquals(meta.patchedHash(), HashUtil.sha256Hex(warm.patchedJar()));
            warmNanos += warm.elapsedNanos();
        }

        double coldAvgMs = (coldNanos / (double) iterations) / 1_000_000.0;
        double warmAvgMs = (warmNanos / (double) iterations) / 1_000_000.0;
        double speedup = coldAvgMs / Math.max(0.01, warmAvgMs);
        System.out.printf(
            Locale.ROOT,
            "[perf] AntarcticClip 4MB JAR: coldPatch=%.2f ms/op, warmCacheHit=%.2f ms/op (%.1fx speedup)%n",
            coldAvgMs,
            warmAvgMs,
            speedup
        );
        assertTrue(
            String.format(Locale.ROOT, "Expected warm cache hit >= 5x faster than cold patch (got %.1fx)", speedup),
            speedup >= 5.0
        );
    }

    private static void writeJar(Path path, byte[] payload) throws IOException {
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(path))) {
            jos.putNextEntry(new JarEntry("payload.bin"));
            jos.write(payload);
            jos.closeEntry();
        }
    }

    private static InputStream open(Path path) {
        try {
            return Files.newInputStream(path);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
