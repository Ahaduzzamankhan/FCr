package dev.fcr.compatibility.ownership;

/**
 * Result of preparing the takeover of one competing renderer. A renderer can only be bypassed
 * when its integration reports {@link Outcome#APPLIED} (verified this session) or
 * {@link Outcome#NOT_NEEDED}. Anything else keeps the previous renderer in control.
 */
public record TakeoverReport(String rendererId, Outcome outcome, String detail) {
    public enum Outcome {
        /** No overlapping capability is owned by this renderer. */
        NOT_NEEDED,
        /** The competing renderer's overlapping hooks are verified as bypassed in this session. */
        APPLIED,
        /** The takeover file was written or changed; the game must be restarted to apply it. */
        PENDING_RESTART,
        /** No safe takeover mechanism exists for this renderer. */
        UNSUPPORTED,
        /** The takeover was attempted and failed. */
        FAILED
    }

    public boolean satisfied() {
        return this.outcome == Outcome.NOT_NEEDED || this.outcome == Outcome.APPLIED;
    }

    public boolean needsRestart() {
        return this.outcome == Outcome.PENDING_RESTART;
    }
}
