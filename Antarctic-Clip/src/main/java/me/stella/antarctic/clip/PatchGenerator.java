package me.stella.antarctic.clip;

import io.sigpipe.jbsdiff.Diff;
import io.sigpipe.jbsdiff.InvalidHeaderException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.compress.compressors.CompressorException;

/**
 * Build-time generator that computes the BSDIFF40 binary patch and SHA-256 metadata
 * between the official vanilla server JAR and the patched Antarctic server JAR.
 */
public final class PatchGenerator {

    private PatchGenerator() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 6) {
            System.err.println(
                "Usage: PatchGenerator <vanillaJar> <patchedJar> <outputDir> <mcVersion> <buildVersion> <mainClass>"
            );
            System.exit(1);
        }
        Path vanillaJar = Path.of(args[0]);
        Path patchedJar = Path.of(args[1]);
        Path outputDir = Path.of(args[2]);
        String mcVersion = args[3];
        String buildVersion = args[4];
        String mainClass = args[5];

        PatchMetadata meta = generate(vanillaJar, patchedJar, outputDir, mcVersion, buildVersion, mainClass);
        System.out.println(
            "[PatchGenerator] Generated " + outputDir.resolve("antarctic.patch")
                + " (original=" + meta.originalHash().substring(0, 12)
                + ", patched=" + meta.patchedHash().substring(0, 12) + ")"
        );
    }

    public static PatchMetadata generate(
        Path originalJar,
        Path patchedJar,
        Path outputDir,
        String mcVersion,
        String buildVersion,
        String mainClass
    ) throws IOException {
        byte[] oldBytes = Files.readAllBytes(originalJar);
        byte[] newBytes = Files.readAllBytes(patchedJar);
        String originalHash = HashUtil.sha256Hex(oldBytes);
        String patchedHash = HashUtil.sha256Hex(newBytes);

        Files.createDirectories(outputDir);
        Path patchFile = outputDir.resolve("antarctic.patch");
        try (OutputStream out = Files.newOutputStream(patchFile)) {
            Diff.diff(oldBytes, newBytes, out);
        } catch (CompressorException | InvalidHeaderException e) {
            throw new IOException("Failed to generate BSDIFF40 patch", e);
        }

        PatchMetadata meta = new PatchMetadata(
            PatchMetadata.DEFAULT_PATCH_RESOURCE,
            originalHash,
            patchedHash,
            mcVersion,
            buildVersion,
            mainClass,
            PatchMetadata.DEFAULT_SOURCE_URL,
            PatchMetadata.DEFAULT_FALLBACK_URL
        );

        Path metaFile = outputDir.resolve("META-INF").resolve("antarctic-clip.properties");
        Files.createDirectories(metaFile.getParent());
        try (OutputStream out = Files.newOutputStream(metaFile)) {
            meta.write(out);
        }
        return meta;
    }
}
