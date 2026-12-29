package dev.fcr.nativeengine;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

public final class NativeLibraryLoader {
    public record LoadResult(boolean loaded, String platformId, String detail) {
    }

    private NativeLibraryLoader() {
    }

    public static LoadResult load(Path configDir) {
        NativePlatform platform = NativePlatform.current();
        if (!platform.supported()) {
            return new LoadResult(false, platform.id(),
                    "no native build for " + platform.id() + " (supported: windows-x86_64, linux-x86_64, "
                            + "linux-aarch64, macos-aarch64, macos-x86_64)");
        }
        String resource = platform.resourcePath();
        try (InputStream in = NativeLibraryLoader.class.getResourceAsStream(resource)) {
            if (in == null) {
                return new LoadResult(false, platform.id(), "JAR has no library at " + resource);
            }
            byte[] bytes = in.readAllBytes();
            Path base = configDir != null ? configDir : Path.of(System.getProperty("java.io.tmpdir", "."));
            Path target = base.resolve("fcr").resolve("native").resolve(NativePlatform.ABI_DIRECTORY)
                    .resolve(platform.id()).resolve(platform.libraryFileName());
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            if (!Files.isRegularFile(target) || !sameContent(target, bytes)) {
                Files.write(target, bytes);
            }
            System.load(target.toAbsolutePath().toString());
            return new LoadResult(true, platform.id(), target.toAbsolutePath().toString());
        } catch (IOException e) {
            return new LoadResult(false, platform.id(), "extract failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } catch (Throwable t) {
            return new LoadResult(false, platform.id(), "load failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private static boolean sameContent(Path target, byte[] expected) throws IOException {
        byte[] existing = Files.readAllBytes(target);
        if (existing.length != expected.length) {
            return false;
        }
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(existing);
        long existingCrc = crc.getValue();
        crc.reset();
        crc.update(expected);
        return existingCrc == crc.getValue();
    }
}
