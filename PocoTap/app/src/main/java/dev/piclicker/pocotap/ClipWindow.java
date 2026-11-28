package dev.piclicker.pocotap;

/** All offsets are relative to the original scheduled tap in wall-clock milliseconds. */
final class ClipWindow {
    static final long BEFORE = 5_000;
    static final long AFTER = 10_000;
    static final long PREPARE = BEFORE + 3_000;

    static long nextDelay(long deadline, long now) {
        return Math.min(1000, Math.max(0, deadline - now));
    }
}
