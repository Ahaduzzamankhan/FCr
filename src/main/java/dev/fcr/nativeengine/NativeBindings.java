package dev.fcr.nativeengine;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;

/**
 * Downcall bindings to the loaded fcr_native library using the Foreign Function &amp; Memory API.
 * Only primitive buffers and opaque engine handles cross the boundary; no Java object is passed to
 * native code.
 *
 * <p>Native memory ownership: this object owns one shared {@link Arena}. A reusable per-thread
 * 512-byte input buffer is used for single-section calls; batch calls use a short-lived confined
 * arena that is closed when the call returns. {@link #close()} releases all of it.</p>
 */
public final class NativeBindings implements AutoCloseable {
    public static final int SUPPORTED_ABI = 1;
    private static final int OPAQUE_BYTES = 64 * 8;
    private static final int OPAQUE_WORDS = 64;

    /** Thrown when a native call cannot complete; callers fall back to the Java engine. */
    public static final class NativeCallException extends RuntimeException {
        public NativeCallException(String message, Throwable cause) {
            super(message + ": " + rootCause(cause), cause);
        }

        private static String rootCause(Throwable error) {
            if (error == null) {
                return "unknown";
            }
            Throwable root = error;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            return root == error ? String.valueOf(error) : error + " caused by " + root;
        }
    }

    private final Arena arena;
    private final ThreadLocal<MemorySegment> singleInput;
    private final MethodHandle abiVersion;
    private final MethodHandle engineCreate;
    private final MethodHandle engineDestroy;
    private final MethodHandle setProfile;
    private final MethodHandle visibilityOne;
    private final MethodHandle visibilityBatch;
    private final MethodHandle activeWorkers;
    private final MethodHandle maxWorkers;
    private final MethodHandle profile;
    private final MethodHandle completedSections;
    private final MethodHandle completedBatches;
    private final MethodHandle nativeBytes;
    private final MethodHandle lastError;

    public NativeBindings() {
        Linker linker = Linker.nativeLinker();
        SymbolLookup lookup = SymbolLookup.loaderLookup();
        this.arena = Arena.ofShared();
        this.singleInput = ThreadLocal.withInitial(() -> this.arena.allocate(OPAQUE_BYTES, 8));
        this.abiVersion = linker.downcallHandle(symbol(lookup, "fcr_native_abi_version"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT));
        this.engineCreate = linker.downcallHandle(symbol(lookup, "fcr_engine_create"),
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT));
        this.engineDestroy = linker.downcallHandle(symbol(lookup, "fcr_engine_destroy"),
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
        this.setProfile = linker.downcallHandle(symbol(lookup, "fcr_engine_set_profile"),
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.visibilityOne = linker.downcallHandle(symbol(lookup, "fcr_engine_visibility_one"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.visibilityBatch = linker.downcallHandle(symbol(lookup, "fcr_engine_visibility_batch"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                        ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
        this.activeWorkers = linker.downcallHandle(symbol(lookup, "fcr_engine_active_workers"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.maxWorkers = linker.downcallHandle(symbol(lookup, "fcr_engine_max_workers"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.profile = linker.downcallHandle(symbol(lookup, "fcr_engine_profile"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
        this.completedSections = linker.downcallHandle(symbol(lookup, "fcr_engine_completed_sections"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        this.completedBatches = linker.downcallHandle(symbol(lookup, "fcr_engine_completed_batches"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        this.nativeBytes = linker.downcallHandle(symbol(lookup, "fcr_engine_native_bytes"),
                FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS));
        this.lastError = linker.downcallHandle(symbol(lookup, "fcr_engine_last_error"),
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
    }

    private static MemorySegment symbol(SymbolLookup lookup, String name) {
        return lookup.find(name).orElseThrow(() -> new UnsatisfiedLinkError("native symbol missing: " + name));
    }

    public int abiVersion() {
        try {
            return (int) this.abiVersion.invokeExact();
        } catch (Throwable t) {
            throw new NativeCallException("abi version call failed", t);
        }
    }

    public MemorySegment engineCreate(int maxWorkers, int profileCode) {
        try {
            return (MemorySegment) this.engineCreate.invokeExact(maxWorkers, profileCode);
        } catch (Throwable t) {
            throw new NativeCallException("engine create failed", t);
        }
    }

    public void engineDestroy(MemorySegment engine) {
        if (engine == null || engine.address() == 0L) {
            return;
        }
        try {
            this.engineDestroy.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("engine destroy failed", t);
        }
    }

    public void setProfile(MemorySegment engine, int profileCode) {
        try {
            this.setProfile.invokeExact(engine, profileCode);
        } catch (Throwable t) {
            throw new NativeCallException("set profile failed", t);
        }
    }

    /**
     * Resolves one section. The 64-long opaque map is copied into a reusable per-thread native
     * buffer, so the hot path does not allocate native memory.
     */
    public long visibilityOne(MemorySegment engine, long[] opaqueWords, int openCells) {
        try {
            if (opaqueWords.length < OPAQUE_WORDS) {
                throw new IllegalArgumentException("opaque map needs 64 longs");
            }
            MemorySegment input = this.singleInput.get();
            MemorySegment.copy(opaqueWords, 0, input, ValueLayout.JAVA_LONG, 0, OPAQUE_WORDS);
            return (long) this.visibilityOne.invokeExact(engine, input, openCells);
        } catch (Throwable t) {
            throw new NativeCallException("visibility call failed", t);
        }
    }

    /** Batch resolve using a short-lived confined arena; copies in and out explicitly. */
    public int visibilityBatch(MemorySegment engine, long[] opaqueWords, int[] openCells, long[] out, int count) {
        try {
            if (opaqueWords.length < count * OPAQUE_WORDS || openCells.length < count || out.length < count) {
                throw new IllegalArgumentException("batch buffers are smaller than the batch count");
            }
            try (Arena scoped = Arena.ofConfined()) {
                MemorySegment input = scoped.allocate((long) count * OPAQUE_BYTES, 8);
                MemorySegment copyOpen = scoped.allocate(4L * count, 4);
                MemorySegment output = scoped.allocate(8L * count, 8);
                MemorySegment.copy(opaqueWords, 0, input, ValueLayout.JAVA_LONG, 0, count * OPAQUE_WORDS);
                MemorySegment.copy(openCells, 0, copyOpen, ValueLayout.JAVA_INT, 0, count);
                int processed = (int) this.visibilityBatch.invokeExact(engine, input, copyOpen, output, count);
                if (processed > 0) {
                    MemorySegment.copy(output, ValueLayout.JAVA_LONG, 0, out, 0, Math.min(processed, count));
                }
                return processed;
            }
        } catch (Throwable t) {
            throw new NativeCallException("visibility batch call failed", t);
        }
    }

    public int activeWorkers(MemorySegment engine) {
        try {
            return (int) this.activeWorkers.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("active workers call failed", t);
        }
    }

    public int maxWorkers(MemorySegment engine) {
        try {
            return (int) this.maxWorkers.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("max workers call failed", t);
        }
    }

    public int profile(MemorySegment engine) {
        try {
            return (int) this.profile.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("profile call failed", t);
        }
    }

    public long completedSections(MemorySegment engine) {
        try {
            return (long) this.completedSections.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("completed sections call failed", t);
        }
    }

    public long completedBatches(MemorySegment engine) {
        try {
            return (long) this.completedBatches.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("completed batches call failed", t);
        }
    }

    public long nativeBytes(MemorySegment engine) {
        try {
            return (long) this.nativeBytes.invokeExact(engine);
        } catch (Throwable t) {
            throw new NativeCallException("native bytes call failed", t);
        }
    }

    public String lastError(MemorySegment engine) {
        try (Arena scoped = Arena.ofConfined()) {
            MemorySegment segment = scoped.allocate(256, 1);
            int written = (int) this.lastError.invokeExact(engine, segment, 256);
            if (written <= 0) {
                return "";
            }
            byte[] buffer = new byte[Math.min(written, 256)];
            MemorySegment.copy(segment, ValueLayout.JAVA_BYTE, 0, buffer, 0, buffer.length);
            return new String(buffer, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "last error unavailable: " + t;
        }
    }

    @Override
    public void close() {
        try {
            this.arena.close();
        } catch (Throwable ignored) {
            // arena already closed or used by an active call; the JVM reclaims it on exit
        }
    }
}
