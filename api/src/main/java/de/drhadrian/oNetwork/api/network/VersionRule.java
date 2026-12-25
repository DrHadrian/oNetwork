package de.drhadrian.oNetwork.api.network;

import java.util.List;
import java.util.Objects;

/**
 * The Minecraft versions a group accepts, as protocol numbers.
 *
 * @param auto   {@code versions: auto}: only the exact protocol the server reports in its ping
 * @param ranges explicit protocol ranges (inclusive); empty when {@code auto}
 * @param text   what the config says, for screens and status ("26.3", "26.1-26.3", "auto")
 */
public record VersionRule(boolean auto, List<Range> ranges, String text) {

    /** An inclusive range of protocol numbers. */
    public record Range(int min, int max) {
        public boolean contains(final int protocol) {
            return protocol >= this.min && protocol <= this.max;
        }
    }

    public static final VersionRule AUTO = new VersionRule(true, List.of(), "auto");

    public VersionRule {
        ranges = List.copyOf(ranges);
        Objects.requireNonNull(text, "text");
    }

    /**
     * Whether a player with {@code protocol} may be sent to a server of this group.
     *
     * @param serverProtocol the protocol the server reported in its last ping, or -1 when not known yet
     *                       (then everyone is accepted: missing data never locks anyone out)
     */
    public boolean accepts(final int protocol, final int serverProtocol) {
        if (this.auto) {
            return serverProtocol < 0 || protocol == serverProtocol;
        }
        return this.ranges.stream().anyMatch(range -> range.contains(protocol));
    }
}
