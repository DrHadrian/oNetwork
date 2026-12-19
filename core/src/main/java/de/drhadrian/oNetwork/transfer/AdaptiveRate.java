package de.drhadrian.oNetwork.transfer;

/**
 * Players per wave (one wave per second), shared by all transfers (N1): starts at the configured rate,
 * halves when a wave has a failed connect, grows back by a quarter of the configured rate after each wave
 * without failures, never below 1 and never above the configured rate. With {@code adaptive} off it stays
 * at the configured rate. Thread-safe.
 */
public final class AdaptiveRate {

    private final int configured;
    private final boolean adaptive;
    private double current;

    public AdaptiveRate(final int configured, final boolean adaptive) {
        this.configured = Math.max(1, configured);
        this.adaptive = adaptive;
        this.current = this.configured;
    }

    /** Players for the next wave. */
    public synchronized int perWave() {
        return Math.max(1, (int) Math.floor(this.current));
    }

    public synchronized void waveFinished(final boolean failures) {
        if (!this.adaptive) {
            return;
        }
        if (failures) {
            this.current = Math.max(1, this.current / 2);
        } else {
            this.current = Math.min(this.configured, this.current + Math.max(1, this.configured / 4.0));
        }
    }

    public int configured() {
        return this.configured;
    }
}
