package me.stella.antarctic.clip;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.Properties;

/** Metadata describing the embedded BSDIFF40 binary patch and expected SHA-256 checksums. */
public record PatchMetadata(
    String patchResource,
    String originalHash,
    String patchedHash,
    String mcVersion,
    String buildVersion,
    String mainClass,
    String sourceUrl,
    String fallbackUrl
) {

    public static final String PROPERTIES_RESOURCE = "/META-INF/antarctic-clip.properties";
    public static final String DEFAULT_PATCH_RESOURCE = "/antarctic.patch";
    public static final String DEFAULT_SOURCE_URL =
        "https://piston-data.mojang.com/v1/objects/886945bfb2b978778c3a0288fd7fab09d315b25f/server.jar";
    public static final String DEFAULT_FALLBACK_URL =
        "https://launcher.mojang.com/mc/game/1.12.2/server/886945bfb2b978778c3a0288fd7fab09d315b25f/server.jar";

    public PatchMetadata {
        if (patchResource == null || patchResource.isBlank()) {
            throw new IllegalArgumentException("patchResource must not be blank");
        }
        originalHash = normalizeHash("originalHash", originalHash);
        patchedHash = normalizeHash("patchedHash", patchedHash);
        if (mcVersion == null || mcVersion.isBlank()) {
            throw new IllegalArgumentException("mcVersion must not be blank");
        }
        if (buildVersion == null || buildVersion.isBlank()) {
            throw new IllegalArgumentException("buildVersion must not be blank");
        }
        if (mainClass == null || mainClass.isBlank()) {
            throw new IllegalArgumentException("mainClass must not be blank");
        }
        if (sourceUrl == null || sourceUrl.isBlank()) {
            sourceUrl = DEFAULT_SOURCE_URL;
        }
        if (fallbackUrl == null || fallbackUrl.isBlank()) {
            fallbackUrl = DEFAULT_FALLBACK_URL;
        }
    }

    public static PatchMetadata load(InputStream in) throws IOException {
        Properties props = new Properties();
        props.load(in);
        return new PatchMetadata(
            props.getProperty("patch", DEFAULT_PATCH_RESOURCE),
            props.getProperty("originalHash"),
            props.getProperty("patchedHash"),
            props.getProperty("mcVersion"),
            props.getProperty("buildVersion", "unknown"),
            props.getProperty("mainClass", "org.bukkit.craftbukkit.Main"),
            props.getProperty("sourceUrl", DEFAULT_SOURCE_URL),
            props.getProperty("fallbackUrl", DEFAULT_FALLBACK_URL)
        );
    }

    public void write(OutputStream out) throws IOException {
        Properties props = new Properties();
        props.setProperty("patch", this.patchResource);
        props.setProperty("originalHash", this.originalHash);
        props.setProperty("patchedHash", this.patchedHash);
        props.setProperty("mcVersion", this.mcVersion);
        props.setProperty("buildVersion", this.buildVersion);
        props.setProperty("mainClass", this.mainClass);
        props.setProperty("sourceUrl", this.sourceUrl);
        props.setProperty("fallbackUrl", this.fallbackUrl);
        props.store(out, "Antarctic-Clip binary patch metadata");
    }

    private static String normalizeHash(String name, String raw) {
        String normalized = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (!HashUtil.isValidSha256Hex(normalized)) {
            throw new IllegalArgumentException("Invalid SHA-256 for " + name + ": '" + raw + "'");
        }
        return normalized;
    }
}
