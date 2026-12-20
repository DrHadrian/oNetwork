package de.drhadrian.oNetwork.module.fallback;

import de.drhadrian.oNetwork.api.service.FallbackService;
import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Who is being moved right now, who was moved and is still away, and how many kicks were handled.
 * Kept in memory; thread-safe (kicks, arrivals and quits come on different threads at once). This
 * is what the module offers as {@link FallbackService}.
 */
final class FallbackTracker implements FallbackService {

    /** A redirect older than this never arrived (the player went elsewhere or Velocity dropped it). */
    static final Duration PENDING_TIMEOUT = Duration.ofSeconds(30);

    /**
     * A move in progress.
     *
     * @param from    the server the player was moved away from
     * @param to      the server they are being sent to
     * @param cause   why
     * @param initial they hadn't reached any server yet (the first connection failed)
     * @param tried   servers tried during this move (never tried twice)
     * @param started when the move started
     */
    record Pending(String from, String to, Cause cause, boolean initial, Set<String> tried, Instant started) {
        Pending {
            tried = Set.copyOf(tried);
        }
    }

    /** A finished move, with whether it was the player's first connection. */
    record Arrival(Move move, boolean initial) {
    }

    private final Clock clock;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Move> moves = new ConcurrentHashMap<>();
    private final Set<UUID> connected = ConcurrentHashMap.newKeySet();
    private final AtomicLong kicks = new AtomicLong();
    /** Return offers: player → until when. */
    private final Map<UUID, Instant> offers = new ConcurrentHashMap<>();
    /** Players whose way back was dropped (their server's restart timed out). */
    private final Set<UUID> noReturn = ConcurrentHashMap.newKeySet();

    FallbackTracker(final Clock clock) {
        this.clock = clock;
    }

    Instant now() {
        return this.clock.instant();
    }

    /** The player's move in progress, if any (an expired one is dropped). */
    Optional<Pending> pending(final UUID player) {
        final Pending found = this.pending.get(player);
        if (found == null) {
            return Optional.empty();
        }
        if (Duration.between(found.started(), this.clock.instant()).compareTo(PENDING_TIMEOUT) > 0) {
            this.pending.remove(player, found);
            return Optional.empty();
        }
        return Optional.of(found);
    }

    void startPending(final UUID player, final Pending move) {
        this.pending.put(player, move);
    }

    void clearPending(final UUID player) {
        this.pending.remove(player);
    }

    void countKick() {
        this.kicks.incrementAndGet();
    }

    /** The player has reached at least one server through the proxy (so a later failure isn't their first connection). */
    boolean hasConnected(final UUID player) {
        return this.connected.contains(player);
    }

    /**
     * The player finished connecting to {@code server}. Completes their move if this is where it was going,
     * and ends an earlier move once they are on another server (back home, or elsewhere).
     *
     * @return the finished move, if this connection finished one
     */
    Optional<Arrival> connectedTo(final UUID player, final String name, final @Nullable String server) {
        this.connected.add(player);
        final Pending move = this.pending.remove(player);
        if (move != null && move.to().equals(server)) {
            final Move done = new Move(player, name, move.from(), move.to(), move.cause(), this.clock.instant());
            this.moves.put(player, done);
            return Optional.of(new Arrival(done, move.initial()));
        }
        final Move earlier = this.moves.get(player);
        if (earlier != null && !earlier.to().equals(server)) {
            this.moves.remove(player, earlier);
            this.offers.remove(player);
            this.noReturn.remove(player);
        }
        return Optional.empty();
    }

    /** A move made by a transfer (early move): the player arrived on {@code move.to()}. */
    void recordMove(final Move move) {
        this.pending.remove(move.player());
        this.moves.put(move.player(), move);
        this.offers.remove(move.player());
        this.noReturn.remove(move.player());
    }

    /** Players moved away from {@code server} who may still get a way back. */
    List<Move> movedFrom(final String server) {
        return this.moves.values().stream().filter(move -> move.from().equals(server) && move.cause() != FallbackService.Cause.STOP
            && !this.noReturn.contains(move.player())).toList();
    }

    /** Offers the player a way back until {@code until}. */
    void offer(final UUID player, final Instant until) {
        this.offers.put(player, until);
    }

    /** The player's move, if they have a valid offer to return. */
    Optional<Move> returnable(final UUID player) {
        final Instant until = this.offers.get(player);
        if (until == null || this.clock.instant().isAfter(until) || this.noReturn.contains(player)) {
            return Optional.empty();
        }
        return Optional.ofNullable(this.moves.get(player));
    }

    boolean offered(final UUID player) {
        return this.offers.containsKey(player);
    }

    /** The server's restart timed out: nobody moved away from it gets a way back. */
    void dropReturns(final String server) {
        this.moves.values().stream().filter(move -> move.from().equals(server)).forEach(move -> {
            this.noReturn.add(move.player());
            this.offers.remove(move.player());
        });
    }

    /** The player left the proxy. */
    void left(final UUID player) {
        this.offers.remove(player);
        this.noReturn.remove(player);
        this.pending.remove(player);
        this.moves.remove(player);
        this.connected.remove(player);
    }

    /** Players already online when the module starts count as connected. */
    void seedConnected(final UUID player) {
        this.connected.add(player);
    }

    @Override
    public Optional<Move> movedAway(final UUID player) {
        return Optional.ofNullable(this.moves.get(player));
    }

    @Override
    public List<Move> movedAway() {
        return this.moves.values().stream().sorted(Comparator.comparing(Move::at)).toList();
    }

    @Override
    public long kicksHandled() {
        return this.kicks.get();
    }
}
