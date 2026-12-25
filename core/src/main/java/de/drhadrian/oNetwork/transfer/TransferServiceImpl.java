package de.drhadrian.oNetwork.transfer;

import com.velocitypowered.api.proxy.Player;
import de.drhadrian.oNetwork.api.network.GroupInfo;
import de.drhadrian.oNetwork.api.network.ServerSnapshot;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.transfer.GateDecision;
import de.drhadrian.oNetwork.api.transfer.TransferCause;
import de.drhadrian.oNetwork.api.transfer.TransferEvent;
import de.drhadrian.oNetwork.api.transfer.TransferGate;
import de.drhadrian.oNetwork.api.transfer.TransferHandle;
import de.drhadrian.oNetwork.api.transfer.TransferProgress;
import de.drhadrian.oNetwork.api.transfer.TransferRequest;
import de.drhadrian.oNetwork.api.transfer.TransferService;
import de.drhadrian.oNetwork.network.NetworkImpl;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Moves players in waves (C5, N1): one wave per {@link #tick()} (every second), the players per wave
 * shared by all transfers and set by {@link AdaptiveRate}. For each player the target's servers are
 * tried that are {@code ONLINE}, take the player's version, have room (last ping plus players sent there
 * since) and that every gate allows. Players who left or are already on the target are skipped. When the
 * target goes down mid-transfer, the rest go to the next entry of the request's fallback chain (fallback
 * transfers) or stay where they are. Thread-safe.
 */
public final class TransferServiceImpl implements TransferService {

    /** How long a transfer waits for room on a full target before the rest fail. */
    static final Duration FULL_WAIT = Duration.ofSeconds(60);

    private final NetworkImpl network;
    private final PlayerDirectory players;
    private final Clock clock;
    private final Logger logger;
    private volatile AdaptiveRate rate;
    private final AtomicInteger ids = new AtomicInteger();
    private final Map<Integer, Transfer> transfers = new ConcurrentHashMap<>();
    private final List<TransferGate> gates = new CopyOnWriteArrayList<>();
    private final List<Consumer<TransferEvent>> listeners = new CopyOnWriteArrayList<>();
    /** server → times players were sent there (room accounting until the next pings catch up). */
    private final Map<String, Deque<Instant>> sent = new ConcurrentHashMap<>();
    private volatile Duration pingInterval = Duration.ofSeconds(5);
    /** Players handled in the current second, by all transfers together (F3); a new second starts with each tick. */
    private int budgetUsed;

    public TransferServiceImpl(final NetworkImpl network, final PlayerDirectory players, final AdaptiveRate rate, final Clock clock, final Logger logger) {
        this.network = network;
        this.players = players;
        this.rate = rate;
        this.clock = clock;
        this.logger = logger;
    }

    public void rate(final AdaptiveRate fresh) {
        this.rate = fresh;
    }

    public AdaptiveRate rate() {
        return this.rate;
    }

    public void pingInterval(final Duration interval) {
        this.pingInterval = interval;
    }

    // ---- API -----------------------------------------------------------------------------------

    @Override
    public TransferHandle move(final TransferRequest request) {
        final Transfer transfer = new Transfer(this.ids.incrementAndGet(), request);
        this.transfers.put(transfer.id, transfer);
        if (request.players().isEmpty()) {
            transfer.finishIfDone();
        } else {
            // What is left of this second's budget, shared with every other transfer; the rest waits for the ticks.
            this.runWave(List.of(transfer), request.players().size());
        }
        return transfer;
    }

    @Override
    public Optional<TransferHandle> handle(final int id) {
        return Optional.ofNullable(this.transfers.get(id));
    }

    @Override
    public List<TransferHandle> active() {
        final List<TransferHandle> active = new ArrayList<>();
        this.transfers.values().stream().sorted(Comparator.comparingInt(t -> t.id)).filter(t -> !t.progress().done()).forEach(active::add);
        return active;
    }

    @Override
    public void addGate(final TransferGate gate) {
        this.gate(gate);
    }

    public Runnable gate(final TransferGate gate) {
        this.gates.add(gate);
        return () -> this.gates.remove(gate);
    }

    @Override
    public GateDecision check(final Player player, final String server, final TransferCause cause) {
        final String group = this.network.groupOf(server).map(GroupInfo::name).orElse(null);
        for (final TransferGate gate : this.gates) {
            try {
                final GateDecision decision = gate.check(player, group, server, cause);
                if (decision != null && !(decision instanceof GateDecision.Allow)) {
                    return decision;
                }
            } catch (final RuntimeException | LinkageError e) {
                // A failing gate never locks players out.
                this.logger.error("A transfer gate failed; the player is let through", e);
            }
        }
        return GateDecision.ALLOW;
    }

    @Override
    public boolean withdraw(final UUID player) {
        boolean found = false;
        for (final Transfer transfer : this.transfers.values()) {
            found |= transfer.withdraw(player);
        }
        return found;
    }

    @Override
    public int playersPerSecond() {
        return this.rate.perWave();
    }

    @Override
    public void onTransfer(final Consumer<TransferEvent> listener) {
        this.listen(listener);
    }

    public Runnable listen(final Consumer<TransferEvent> listener) {
        this.listeners.add(listener);
        return () -> this.listeners.remove(listener);
    }

    /** Cancels every running transfer (core stop). */
    public void cancelAll() {
        this.transfers.values().forEach(Transfer::cancel);
    }

    // ---- waves ---------------------------------------------------------------------------------

    /** One wave for all running transfers (every second); finished transfers are forgotten after a minute. */
    public void tick() {
        final Instant now = this.clock.instant();
        this.transfers.values().removeIf(t -> t.finishedAt != null && Duration.between(t.finishedAt, now).toSeconds() > 60);
        synchronized (this) {
            this.budgetUsed = 0;
        }
        final List<Transfer> running = this.transfers.values().stream().filter(t -> !t.progress().done())
            .sorted(Comparator.comparingInt(t -> t.id)).toList();
        if (!running.isEmpty()) {
            this.runWave(running, Integer.MAX_VALUE);
        }
    }

    /** Takes up to {@code wanted} from this second's budget. */
    private synchronized int reserve(final int wanted) {
        final int granted = Math.max(0, Math.min(wanted, this.rate.perWave() - this.budgetUsed));
        this.budgetUsed += granted;
        return granted;
    }

    private synchronized void refund(final int unused) {
        this.budgetUsed = Math.max(0, this.budgetUsed - unused);
    }

    private void runWave(final List<Transfer> running, final int wanted) {
        final int budget = this.reserve(wanted);
        if (budget <= 0) {
            return;
        }
        final Wave wave = new Wave(this.rate);
        int left = budget;
        for (final Transfer transfer : running) {
            if (left <= 0) {
                break;
            }
            left -= transfer.wave(wave, left);
        }
        this.refund(left);
        wave.close();
    }

    /** Counts the connects of one wave; when all are done, tells the rate whether any failed. */
    private static final class Wave {
        private final AdaptiveRate rate;
        private int started;
        private int pending;
        private boolean failures;
        private boolean closed;
        private boolean reported;

        Wave(final AdaptiveRate rate) {
            this.rate = rate;
        }

        synchronized void started() {
            this.started++;
            this.pending++;
        }

        synchronized void done(final boolean failed) {
            this.pending--;
            this.failures |= failed;
            this.report();
        }

        synchronized void close() {
            this.closed = true;
            this.report();
        }

        private void report() {
            if (this.closed && this.pending == 0 && this.started > 0 && !this.reported) {
                this.reported = true;
                this.rate.waveFinished(this.failures);
            }
        }
    }

    private int room(final String server, final ServerSnapshot snapshot, final Instant now) {
        if (snapshot.max() <= 0) {
            return Integer.MAX_VALUE;
        }
        final Deque<Instant> times = this.sent.computeIfAbsent(server, s -> new ArrayDeque<>());
        synchronized (times) {
            while (!times.isEmpty() && Duration.between(times.peekFirst(), now).compareTo(this.pingInterval.multipliedBy(2)) > 0) {
                times.pollFirst();
            }
            return snapshot.max() - snapshot.online() - times.size();
        }
    }

    private void sentTo(final String server, final Instant now) {
        final Deque<Instant> times = this.sent.computeIfAbsent(server, s -> new ArrayDeque<>());
        synchronized (times) {
            times.addLast(now);
        }
    }

    private void publish(final TransferEvent event) {
        for (final Consumer<TransferEvent> listener : this.listeners) {
            try {
                listener.accept(event);
            } catch (final RuntimeException e) {
                this.logger.error("A transfer listener failed", e);
            }
        }
    }

    /** Where one player could go now. */
    private sealed interface Pick {
        record Server(String name) implements Pick {
        }

        record Already() implements Pick {
        }

        record Failed(String reason) implements Pick {
        }

        record Full() implements Pick {
        }

        record Down() implements Pick {
        }

        record Waiting() implements Pick {
        }
    }

    private final class Transfer implements TransferHandle {
        final int id;
        final TransferRequest request;
        final Deque<UUID> queue;
        final CompletableFuture<TransferProgress> completion = new CompletableFuture<>();
        String target;
        int chainIndex;
        int moved;
        int failed;
        int skipped;
        int inFlight;
        boolean cancelled;
        @Nullable String note;
        @Nullable Instant fullSince;
        volatile @Nullable Instant finishedAt;

        Transfer(final int id, final TransferRequest request) {
            this.id = id;
            this.request = request;
            this.queue = new ArrayDeque<>(new java.util.LinkedHashSet<>(request.players()));
            this.target = request.target();
        }

        @Override
        public int id() {
            return this.id;
        }

        @Override
        public TransferCause cause() {
            return this.request.cause();
        }

        @Override
        public synchronized String target() {
            return this.target;
        }

        @Override
        public synchronized TransferProgress progress() {
            final int total = this.request.players().size();
            final int remaining = this.cancelled ? total - this.moved - this.failed - this.skipped : this.queue.size() + this.inFlight;
            return new TransferProgress(total, this.moved, this.failed, this.skipped, Math.max(0, remaining), this.cancelled, this.note);
        }

        @Override
        public void cancel() {
            synchronized (this) {
                if (this.cancelled || this.finishedAt != null) {
                    return;
                }
                this.cancelled = true;
                this.queue.clear();
            }
            this.finishIfDone();
        }

        @Override
        public CompletableFuture<TransferProgress> completion() {
            return this.completion;
        }

        synchronized boolean withdraw(final UUID player) {
            if (this.finishedAt == null && this.queue.remove(player)) {
                this.skipped++;
                return true;
            }
            return false;
        }

        /** Handles up to {@code budget} players; returns how many it used. */
        int wave(final Wave wave, final int budget) {
            final Instant now = TransferServiceImpl.this.clock.instant();
            final List<Runnable> connects = new ArrayList<>();
            int used = 0;
            synchronized (this) {
                players:
                while (used < budget && !this.queue.isEmpty() && !this.cancelled) {
                    final UUID id = this.queue.peekFirst();
                    final Optional<Player> online = TransferServiceImpl.this.players.player(id);
                    if (online.isEmpty()) {
                        this.queue.pollFirst();
                        this.skipped++;
                        TransferServiceImpl.this.publish(new TransferEvent(this.id, id, null, this.target, this.request.cause(),
                            TransferEvent.Outcome.SKIPPED, "left the network"));
                        continue;
                    }
                    final Player player = online.get();
                    final String from = TransferServiceImpl.this.players.server(player).orElse(null);
                    final Pick pick = this.pick(player, from, now);
                    switch (pick) {
                        case Pick.Down _ -> {
                            if (!this.nextInChain()) {
                                this.failRest("target went down; the rest stay where they are");
                            }
                            continue;
                        }
                        case Pick.Full _ -> {
                            if (this.fullSince == null) {
                                this.fullSince = now;
                            }
                            if (Duration.between(this.fullSince, now).compareTo(FULL_WAIT) > 0) {
                                this.failRest("target stayed full");
                            }
                            break players;
                        }
                        default -> {
                        }
                    }
                    this.queue.pollFirst();
                    used++;
                    switch (pick) {
                        case Pick.Already _ -> {
                            this.skipped++;
                            TransferServiceImpl.this.publish(new TransferEvent(this.id, id, from, this.target, this.request.cause(),
                                TransferEvent.Outcome.SKIPPED, "already there"));
                        }
                        case Pick.Waiting _ -> {
                            this.skipped++;
                            TransferServiceImpl.this.publish(new TransferEvent(this.id, id, from, this.target, this.request.cause(),
                                TransferEvent.Outcome.SKIPPED, "a gate keeps the player waiting"));
                        }
                        case Pick.Failed failure -> {
                            this.failed++;
                            TransferServiceImpl.this.publish(new TransferEvent(this.id, id, from, this.target, this.request.cause(),
                                TransferEvent.Outcome.FAILED, failure.reason()));
                        }
                        case Pick.Server server -> {
                            this.fullSince = null;
                            this.inFlight++;
                            TransferServiceImpl.this.sentTo(server.name(), now);
                            wave.started();
                            connects.add(() -> this.connect(wave, player, from, server.name()));
                        }
                        default -> throw new IllegalStateException("unreachable");
                    }
                }
            }
            connects.forEach(Runnable::run);
            this.finishIfDone();
            return used;
        }

        private Pick pick(final Player player, final @Nullable String from, final Instant now) {
            final List<String> servers = TransferServiceImpl.this.network.resolve(this.target);
            if (from != null && servers.contains(from)) {
                return new Pick.Already();
            }
            boolean anyUp = false;
            boolean versionOnly = true;
            String needed = "";
            for (final String server : this.ordered(servers)) {
                final ServerSnapshot snapshot = TransferServiceImpl.this.network.state(server);
                if (snapshot.state() != ServerState.ONLINE) {
                    continue;
                }
                anyUp = true;
                final int protocol = player.getProtocolVersion().getProtocol();
                if (!TransferServiceImpl.this.network.accepts(server, protocol)) {
                    needed = TransferServiceImpl.this.network.versionsText(server);
                    continue;
                }
                versionOnly = false;
                if (TransferServiceImpl.this.room(server, snapshot, now) <= 0) {
                    continue;
                }
                final GateDecision decision = TransferServiceImpl.this.check(player, server, this.request.cause());
                switch (decision) {
                    case GateDecision.Allow _ -> {
                        return new Pick.Server(server);
                    }
                    case GateDecision.Deny deny -> {
                        return new Pick.Failed("refused: " + PlainTextComponentSerializer.plainText().serialize(deny.reason()));
                    }
                    case GateDecision.Wait _ -> {
                        return new Pick.Waiting();
                    }
                    case GateDecision.Redirect redirect -> {
                        final List<String> other = TransferServiceImpl.this.network.resolve(redirect.target());
                        for (final String alternative : other) {
                            if (TransferServiceImpl.this.network.state(alternative).state() == ServerState.ONLINE && !alternative.equals(from)) {
                                return new Pick.Server(alternative);
                            }
                        }
                        return new Pick.Failed("redirected to " + redirect.target() + ", which isn't online");
                    }
                }
            }
            if (!anyUp) {
                return new Pick.Down();
            }
            if (versionOnly) {
                return new Pick.Failed("needs Minecraft " + needed);
            }
            return new Pick.Full();
        }

        /** The target's servers, emptiest first. */
        private List<String> ordered(final List<String> servers) {
            final List<String> sorted = new ArrayList<>(servers);
            sorted.sort(Comparator.comparingInt(server -> TransferServiceImpl.this.network.state(server).online()));
            return sorted;
        }

        /** Switches a fallback transfer to the next entry of its chain; false when there is none (or it isn't one). */
        private boolean nextInChain() {
            if (this.request.cause() != TransferCause.FALLBACK) {
                return false;
            }
            final List<String> chain = this.request.fallbackChain();
            while (this.chainIndex < chain.size()) {
                final String next = chain.get(this.chainIndex++);
                if (next.equals(this.target)) {
                    continue;
                }
                final String before = this.target;
                this.target = next;
                this.note = before + " went down: the rest go to " + next;
                TransferServiceImpl.this.logger.info("Transfer #{}: {}", this.id, this.note);
                return true;
            }
            return false;
        }

        private void failRest(final String reason) {
            this.note = reason;
            while (!this.queue.isEmpty()) {
                final UUID id = this.queue.pollFirst();
                this.failed++;
                TransferServiceImpl.this.publish(new TransferEvent(this.id, id, null, this.target, this.request.cause(),
                    TransferEvent.Outcome.FAILED, reason));
            }
        }

        private void connect(final Wave wave, final Player player, final @Nullable String from, final String server) {
            final CompletableFuture<PlayerDirectory.ConnectResult> result;
            try {
                result = TransferServiceImpl.this.players.connect(player, server);
            } catch (final RuntimeException e) {
                this.connected(wave, player, from, server, new PlayerDirectory.ConnectResult(PlayerDirectory.Kind.FAILED, null));
                return;
            }
            result.whenComplete((outcome, error) -> this.connected(wave, player, from, server,
                error != null || outcome == null ? new PlayerDirectory.ConnectResult(PlayerDirectory.Kind.FAILED, null) : outcome));
        }

        private void connected(final Wave wave, final Player player, final @Nullable String from, final String server,
                               final PlayerDirectory.ConnectResult result) {
            final TransferEvent event;
            synchronized (this) {
                this.inFlight--;
                switch (result.kind()) {
                    case SUCCESS -> this.moved++;
                    case ALREADY -> this.skipped++;
                    case FAILED -> this.failed++;
                }
                event = new TransferEvent(this.id, player.getUniqueId(), from, server, this.request.cause(), switch (result.kind()) {
                    case SUCCESS -> TransferEvent.Outcome.MOVED;
                    case ALREADY -> TransferEvent.Outcome.SKIPPED;
                    case FAILED -> TransferEvent.Outcome.FAILED;
                }, result.kind() == PlayerDirectory.Kind.FAILED
                    ? result.reason() == null ? "connection failed" : PlainTextComponentSerializer.plainText().serialize(result.reason()) : null);
            }
            wave.done(result.kind() == PlayerDirectory.Kind.FAILED);
            if (result.kind() == PlayerDirectory.Kind.SUCCESS && this.request.onArrival() != null) {
                try {
                    this.request.onArrival().accept(new TransferRequest.Arrival(player.getUniqueId(), server));
                } catch (final RuntimeException e) {
                    TransferServiceImpl.this.logger.error("A transfer arrival callback failed", e);
                }
            }
            TransferServiceImpl.this.publish(event);
            this.finishIfDone();
        }

        void finishIfDone() {
            final TransferProgress progress;
            synchronized (this) {
                if (this.finishedAt != null || this.inFlight > 0 || !this.queue.isEmpty() && !this.cancelled) {
                    return;
                }
                this.finishedAt = TransferServiceImpl.this.clock.instant();
                progress = this.progress();
            }
            this.completion.complete(progress);
        }
    }
}
