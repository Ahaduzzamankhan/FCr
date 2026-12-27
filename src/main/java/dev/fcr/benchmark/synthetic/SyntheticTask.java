package dev.fcr.benchmark.synthetic;

/** Small stand-in for a chunk compile task, used by the pure-Java benchmark tool. */
public final class SyntheticTask {
    public final int id;
    public final int x;
    public final int y;
    public final int z;
    public final boolean recompile;
    public volatile boolean cancelled;

    public SyntheticTask(int id, int x, int y, int z, boolean recompile) {
        this.id = id;
        this.x = x;
        this.y = y;
        this.z = z;
        this.recompile = recompile;
    }
}
