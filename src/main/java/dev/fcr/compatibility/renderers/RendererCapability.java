package dev.fcr.compatibility.renderers;

import java.util.EnumSet;
import java.util.Set;

/**
 * What a renderer or mod adapter takes responsibility for. FCR decides per module which
 * capabilities would collide with its hooks, so adding a renderer never disables unrelated FCR
 * modules and one adapter failure cannot affect another adapter's capabilities.
 */
public enum RendererCapability {
    /** Owns chunk section compilation (mesh building). */
    TERRAIN_COMPILATION,
    /** Owns the chunk rebuild task queue and ordering. */
    CHUNK_TASK_SCHEDULING,
    /** Owns terrain extraction into the frame's draw lists. */
    TERRAIN_EXTRACTION,
    /** Owns the section face visibility computation. */
    VISIBILITY_COMPUTATION,
    /** Owns the per-section block entity copy for a rebuild region. */
    SECTION_COPY,
    /** Owns the culling frustum objects. */
    FRUSTUM_ALLOCATION,
    /** Owns the shader pipeline (does not collide with FCR hooks, which add no pipeline). */
    SHADER_PIPELINE,
    /** Owns immediate-mode buffering for entities, text and GUI. */
    IMMEDIATE_BUFFERING,
    /** Owns world generation / chunk I/O scheduling. */
    WORLDGEN_SCHEDULING;

    /**
     * Capabilities FCr implements and can own as the primary renderer. Shader pipelines (Iris),
     * immediate-mode buffering (ImmediatelyFast/Sodium features) and world generation scheduling
     * (C2ME) are never taken over.
     */
    public static final Set<RendererCapability> PRIMARY_CAPABILITIES = java.util.Collections.unmodifiableSet(
            EnumSet.of(TERRAIN_COMPILATION, CHUNK_TASK_SCHEDULING, TERRAIN_EXTRACTION,
                    VISIBILITY_COMPUTATION, SECTION_COPY, FRUSTUM_ALLOCATION));

    public boolean primaryCapability() {
        return PRIMARY_CAPABILITIES.contains(this);
    }
}
