package dev.fcr.nativeengine;

import java.util.Locale;

/** Maps the running OS and CPU architecture to the native library packaged in the JAR. */
public record NativePlatform(String os, String arch, String libraryFileName, boolean supported) {
    /** Extraction folder per ABI, so an ABI bump never loads a stale cached library. */
    public static final String ABI_DIRECTORY = "abi" + NativeBindings.SUPPORTED_ABI;

    public static NativePlatform current() {
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String archName = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        boolean x64 = archName.equals("amd64") || archName.equals("x86_64");
        boolean arm64 = archName.equals("aarch64") || archName.equals("arm64");
        if (osName.contains("win")) {
            return new NativePlatform("windows", "x86_64", "fcr_native.dll", x64);
        }
        if (osName.contains("linux")) {
            if (x64) {
                return new NativePlatform("linux", "x86_64", "libfcr_native.so", true);
            }
            if (arm64) {
                return new NativePlatform("linux", "aarch64", "libfcr_native.so", true);
            }
            return new NativePlatform("linux", archName, "libfcr_native.so", false);
        }
        if (osName.contains("mac") || osName.contains("darwin")) {
            if (arm64) {
                return new NativePlatform("macos", "aarch64", "libfcr_native.dylib", true);
            }
            if (x64) {
                return new NativePlatform("macos", "x86_64", "libfcr_native.dylib", true);
            }
            return new NativePlatform("macos", archName, "libfcr_native.dylib", false);
        }
        return new NativePlatform(osName, archName, "", false);
    }

    public String id() {
        return this.os + "-" + this.arch;
    }

    /** Log form of the platform id, for example {@code WINDOWS_X86_64}. */
    public String displayName() {
        return (this.os + "_" + this.arch).toUpperCase(Locale.ROOT);
    }

    /** Classpath resource path of the matching library, or null when the platform is unsupported. */
    public String resourcePath() {
        if (!this.supported || this.libraryFileName.isEmpty()) {
            return null;
        }
        return "/native/" + this.id() + "/" + this.libraryFileName;
    }
}
