package me.stella.antarctic.clip;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Mojang-clean Java 21 launcher that materializes and caches {@code cache/patched_<mcVersion>.jar}
 * via an embedded BSDIFF40 binary patch and boots the server in an isolated {@link URLClassLoader}.
 */
public final class AntarcticClip {

    private AntarcticClip() {
    }

    public static void main(String[] args) throws Throwable {
        PatchMetadata meta = loadEmbeddedMetadata();
        Path cacheDir = Path.of(System.getProperty("antarctic.cache.dir", "cache"));
        String vanillaProp = firstNonBlank(
            System.getProperty("antarctic.vanilla.jar"),
            System.getProperty("paperclip.vanilla.jar")
        );
        Path vanillaOverride = vanillaProp != null ? Path.of(vanillaProp) : null;
        String urlOverride = System.getProperty("antarctic.download.url");
        boolean patchOnly = Boolean.getBoolean("antarctic.patchonly") || Boolean.getBoolean("paperclip.patchonly");

        System.out.println(
            "[AntarcticClip] Preparing Antarctic " + meta.mcVersion() + " (build " + meta.buildVersion() + ")..."
        );
        PatchCache.Result result = PatchCache.resolvePatchedJar(
            cacheDir,
            meta,
            () -> AntarcticClip.class.getResourceAsStream(meta.patchResource()),
            vanillaOverride,
            urlOverride
        );

        double elapsedMs = result.elapsedNanos() / 1_000_000.0;
        if (result.cacheHit()) {
            System.out.printf(
                Locale.ROOT,
                "[AntarcticClip] Cache hit: %s (SHA-256 verified in %.1f ms)%n",
                result.patchedJar(),
                elapsedMs
            );
        } else {
            System.out.printf(
                Locale.ROOT,
                "[AntarcticClip] Patched server binary cached at %s (downloadedVanilla=%s, %.1f ms)%n",
                result.patchedJar(),
                result.downloadedVanilla(),
                elapsedMs
            );
        }

        if (patchOnly) {
            return;
        }
        launch(result.patchedJar(), meta.mainClass(), args);
    }

    public static void launch(Path patchedJar, String mainClassName, String[] args) throws Throwable {
        URLClassLoader loader = new URLClassLoader(
            new URL[]{patchedJar.toUri().toURL()},
            ClassLoader.getPlatformClassLoader()
        );
        Thread.currentThread().setContextClassLoader(loader);
        Class<?> mainClass = Class.forName(mainClassName, true, loader);
        MethodHandle mainHandle = MethodHandles.publicLookup().findStatic(
            mainClass,
            "main",
            MethodType.methodType(void.class, String[].class)
        );
        mainHandle.invokeExact(args);
    }

    private static PatchMetadata loadEmbeddedMetadata() throws IOException {
        try (InputStream in = AntarcticClip.class.getResourceAsStream(PatchMetadata.PROPERTIES_RESOURCE)) {
            if (in == null) {
                throw new IOException("Missing embedded metadata: " + PatchMetadata.PROPERTIES_RESOURCE);
            }
            return PatchMetadata.load(in);
        }
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) {
            return a.trim();
        }
        if (b != null && !b.isBlank()) {
            return b.trim();
        }
        return null;
    }
}
