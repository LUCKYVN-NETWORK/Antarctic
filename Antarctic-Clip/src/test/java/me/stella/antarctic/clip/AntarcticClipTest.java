package me.stella.antarctic.clip;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class AntarcticClipTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static void writeDummyJar(Path path, byte[] payload, String extraEntryName, byte[] extraEntryBytes) throws IOException {
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(path))) {
            jos.putNextEntry(new JarEntry("data/blob.bin"));
            jos.write(payload);
            jos.closeEntry();
            if (extraEntryName != null && extraEntryBytes != null) {
                jos.putNextEntry(new JarEntry(extraEntryName));
                jos.write(extraEntryBytes);
                jos.closeEntry();
            }
        }
    }

    private static byte[] deterministicBytes(long seed, int length) {
        byte[] data = new byte[length];
        new Random(seed).nextBytes(data);
        return data;
    }

    @Test
    public void coldPatchThenWarmCacheHitReusesBinaryWithoutRedownloadOrRepatch() throws Exception {
        Path root = tmp.newFolder("cold-warm").toPath();
        Path vanillaJar = root.resolve("vanilla.jar");
        Path patchedSrcJar = root.resolve("patched-src.jar");
        Path patchOut = root.resolve("patch-out");
        Path cacheDir = root.resolve("cache");

        byte[] baseBlob = deterministicBytes(101L, 64 * 1024);
        byte[] patchedBlob = baseBlob.clone();
        for (int i = 1000; i < 1500; i++) {
            patchedBlob[i] ^= 0x5A;
        }
        writeDummyJar(vanillaJar, baseBlob, "META-INF/tag.txt", "vanilla".getBytes(StandardCharsets.UTF_8));
        writeDummyJar(patchedSrcJar, patchedBlob, "META-INF/tag.txt", "antarctic".getBytes(StandardCharsets.UTF_8));

        PatchMetadata meta = PatchGenerator.generate(
            vanillaJar, patchedSrcJar, patchOut, "1.12.2", "2026.12", "org.bukkit.craftbukkit.Main"
        );
        byte[] vanillaBytes = Files.readAllBytes(vanillaJar);
        Path patchFile = patchOut.resolve("antarctic.patch");

        AtomicInteger httpRequests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/server.jar", exchange -> {
            httpRequests.incrementAndGet();
            exchange.sendResponseHeaders(200, vanillaBytes.length);
            exchange.getResponseBody().write(vanillaBytes);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/server.jar";

            PatchCache.Result cold = PatchCache.resolvePatchedJar(
                cacheDir, meta, () -> openStream(patchFile), null, url
            );
            assertFalse("first run must not be a cache hit", cold.cacheHit());
            assertTrue("first run must download vanilla jar", cold.downloadedVanilla());
            assertTrue("first run must apply binary patch", cold.patchedBinary());
            assertEquals(1, httpRequests.get());
            assertEquals(meta.patchedHash(), HashUtil.sha256Hex(cold.patchedJar()));
            assertArrayEquals(Files.readAllBytes(patchedSrcJar), Files.readAllBytes(cold.patchedJar()));

            PatchCache.Result warm = PatchCache.resolvePatchedJar(
                cacheDir, meta, () -> openStream(patchFile), null, url
            );
            assertTrue("second run must hit cached patched jar", warm.cacheHit());
            assertFalse("second run must not download vanilla jar", warm.downloadedVanilla());
            assertFalse("second run must not re-patch", warm.patchedBinary());
            assertEquals(1, httpRequests.get());
            assertEquals(cold.patchedJar(), warm.patchedJar());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void corruptedPatchedCacheAndVersionUpgradeTriggerRepatch() throws Exception {
        Path root = tmp.newFolder("corrupt-upgrade").toPath();
        Path vanillaJar = root.resolve("vanilla.jar");
        Path patchedV1 = root.resolve("patched-v1.jar");
        Path patchedV2 = root.resolve("patched-v2.jar");
        Path outV1 = root.resolve("out-v1");
        Path outV2 = root.resolve("out-v2");
        Path cacheDir = root.resolve("cache");

        byte[] baseBlob = deterministicBytes(202L, 32 * 1024);
        writeDummyJar(vanillaJar, baseBlob, "META-INF/v.txt", "v0".getBytes(StandardCharsets.UTF_8));
        writeDummyJar(patchedV1, baseBlob, "META-INF/v.txt", "v1".getBytes(StandardCharsets.UTF_8));
        writeDummyJar(patchedV2, baseBlob, "META-INF/v.txt", "v2".getBytes(StandardCharsets.UTF_8));

        PatchMetadata metaV1 = PatchGenerator.generate(vanillaJar, patchedV1, outV1, "1.12.2", "2026.12", "Main");
        PatchMetadata metaV2 = PatchGenerator.generate(vanillaJar, patchedV2, outV2, "1.12.2", "2026.13", "Main");

        Files.createDirectories(cacheDir);
        Files.copy(vanillaJar, cacheDir.resolve("mojang_1.12.2.jar"));

        // Corrupt cached patched binary -> must re-patch without re-downloading vanilla
        Files.writeString(cacheDir.resolve("patched_1.12.2.jar"), "corrupted-bytes");
        PatchCache.Result repaired = PatchCache.resolvePatchedJar(
            cacheDir, metaV1, () -> openStream(outV1.resolve("antarctic.patch")), null, "http://127.0.0.1:1/unused"
        );
        assertFalse(repaired.cacheHit());
        assertFalse(repaired.downloadedVanilla());
        assertTrue(repaired.patchedBinary());
        assertEquals(metaV1.patchedHash(), HashUtil.sha256Hex(repaired.patchedJar()));

        // Upgrade metadata to v2 -> must detect hash mismatch and re-patch to v2
        PatchCache.Result upgraded = PatchCache.resolvePatchedJar(
            cacheDir, metaV2, () -> openStream(outV2.resolve("antarctic.patch")), null, "http://127.0.0.1:1/unused"
        );
        assertFalse(upgraded.cacheHit());
        assertFalse(upgraded.downloadedVanilla());
        assertTrue(upgraded.patchedBinary());
        assertEquals(metaV2.patchedHash(), HashUtil.sha256Hex(upgraded.patchedJar()));
    }

    @Test
    public void corruptedVanillaCacheTriggersRedownloadAndBadRemoteHashFailsCleanly() throws Exception {
        Path root = tmp.newFolder("bad-vanilla").toPath();
        Path vanillaJar = root.resolve("vanilla.jar");
        Path patchedJar = root.resolve("patched.jar");
        Path patchOut = root.resolve("patch-out");
        Path cacheDir = root.resolve("cache");

        byte[] baseBlob = deterministicBytes(303L, 16 * 1024);
        writeDummyJar(vanillaJar, baseBlob, "META-INF/v.txt", "0".getBytes(StandardCharsets.UTF_8));
        writeDummyJar(patchedJar, baseBlob, "META-INF/v.txt", "1".getBytes(StandardCharsets.UTF_8));
        PatchMetadata meta = PatchGenerator.generate(vanillaJar, patchedJar, patchOut, "1.12.2", "2026.12", "Main");

        Files.createDirectories(cacheDir);
        Files.writeString(cacheDir.resolve("mojang_1.12.2.jar"), "bad-cached-vanilla");

        byte[] badRemoteBytes = "wrong-remote-jar".getBytes(StandardCharsets.UTF_8);
        byte[] goodRemoteBytes = Files.readAllBytes(vanillaJar);
        AtomicInteger requests = new AtomicInteger();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/bad", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, badRemoteBytes.length);
            exchange.getResponseBody().write(badRemoteBytes);
            exchange.close();
        });
        server.createContext("/good", exchange -> {
            requests.incrementAndGet();
            exchange.sendResponseHeaders(200, goodRemoteBytes.length);
            exchange.getResponseBody().write(goodRemoteBytes);
            exchange.close();
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            try {
                PatchCache.resolvePatchedJar(
                    cacheDir, meta, () -> openStream(patchOut.resolve("antarctic.patch")), null,
                    "http://127.0.0.1:" + port + "/bad"
                );
                fail("expected IOException on SHA-256 mismatch from remote");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("Failed to download"));
            }
            assertFalse("tmp file must be cleaned up on failed download", Files.exists(cacheDir.resolve("mojang_1.12.2.jar.tmp")));

            PatchCache.Result recovered = PatchCache.resolvePatchedJar(
                cacheDir, meta, () -> openStream(patchOut.resolve("antarctic.patch")), null,
                "http://127.0.0.1:" + port + "/good"
            );
            assertTrue(recovered.downloadedVanilla());
            assertTrue(recovered.patchedBinary());
            assertEquals(meta.patchedHash(), HashUtil.sha256Hex(recovered.patchedJar()));
            assertEquals(2, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void isolatedClassLoaderLaunchInvokesPatchedMainWithArgsAndTccl() throws Throwable {
        Path root = tmp.newFolder("launch").toPath();
        Path srcDir = root.resolve("src");
        Path classesDir = root.resolve("classes");
        Files.createDirectories(srcDir.resolve("sample"));
        Files.createDirectories(classesDir);

        Path javaSrc = srcDir.resolve("sample/SampleMain.java");
        Files.writeString(
            javaSrc,
            "package sample;\n"
                + "public final class SampleMain {\n"
                + "    public static void main(String[] args) {\n"
                + "        System.setProperty(\"antarctic.clip.test.launched\", String.join(\",\", args));\n"
                + "        System.setProperty(\"antarctic.clip.test.tccl\", "
                + "Thread.currentThread().getContextClassLoader().getClass().getName());\n"
                + "    }\n"
                + "}\n"
        );

        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull("JDK compiler required for launch test", compiler);
        int rc = compiler.run(null, null, null, "-d", classesDir.toString(), javaSrc.toString());
        assertEquals(0, rc);

        Path sampleJar = root.resolve("sample-patched.jar");
        byte[] classBytes = Files.readAllBytes(classesDir.resolve("sample/SampleMain.class"));
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(sampleJar))) {
            jos.putNextEntry(new JarEntry("sample/SampleMain.class"));
            jos.write(classBytes);
            jos.closeEntry();
        }

        ClassLoader prevTccl = Thread.currentThread().getContextClassLoader();
        try {
            System.clearProperty("antarctic.clip.test.launched");
            System.clearProperty("antarctic.clip.test.tccl");
            AntarcticClip.launch(sampleJar, "sample.SampleMain", new String[]{"--nogui", "--port", "25565"});
            assertEquals("--nogui,--port,25565", System.getProperty("antarctic.clip.test.launched"));
            assertEquals("java.net.URLClassLoader", System.getProperty("antarctic.clip.test.tccl"));
        } finally {
            Thread.currentThread().setContextClassLoader(prevTccl);
            System.clearProperty("antarctic.clip.test.launched");
            System.clearProperty("antarctic.clip.test.tccl");
        }
    }

    private static java.io.InputStream openStream(Path path) {
        try {
            return Files.newInputStream(path);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
