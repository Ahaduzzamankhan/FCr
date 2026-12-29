package dev.fcr.benchmark.synthetic;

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
