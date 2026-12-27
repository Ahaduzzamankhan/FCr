package dev.fcr.compatibility.vanilla;

/** Gives FCR read access to the cancel flag of a chunk compile task. */
public interface SectionTaskAccess {
    boolean fcr$isCancelled();
}
