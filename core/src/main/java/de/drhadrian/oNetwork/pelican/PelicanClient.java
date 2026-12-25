package de.drhadrian.oNetwork.pelican;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import de.drhadrian.oNetwork.state.ServerStates;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Reads each mapped server's power state from Pelican's client API (C3):
 * {@code GET <panel-url>/api/client/servers/<uuid>/resources}, field {@code current_state}, and sends power
 * actions ({@code POST …/power}, signal start, stop or restart) for {@code /network start|stop|restart}.
 * Off by default.
 *
 * <p>Requests are asynchronous ({@link HttpClient#sendAsync}) on the client's own two threads, with a
 * connect and a request timeout; nothing waits for them, and each result is applied to {@link ServerStates}
 * under that server's lock. A 429 answer pauses all requests (the limit is per API key) for its
 * {@code Retry-After}, or a doubling pause when it has none. The only host contacted is the panel URL's;
 * redirects are not followed. The API key comes only from the environment and is never logged or shown.
 */
public final class PelicanClient implements AutoCloseable {

    /** The environment variable holding the API key. */
    public static final String KEY_VARIABLE = "ONETWORK_PELICAN_API_KEY";
    /** Pelican's default client API limit (APP_API_CLIENT_RATELIMIT): requests per minute and key. */
    public static final int DEFAULT_LIMIT_PER_MINUTE = 256;
    static final Duration MAX_BACKOFF = Duration.ofMinutes(5);

    /**
     * The {@code pelican} section of config.yml.
     *
     * @param servers Velocity server name → Pelican server UUID
     */
    public record Settings(boolean enabled, @Nullable URI panel, Duration interval, Duration timeout, Map<String, String> servers) {

        public Settings {
            servers = Map.copyOf(servers);
        }

        public static Settings off() {
            return new Settings(false, null, Duration.ofSeconds(5), Duration.ofSeconds(5), Map.of());
        }

        /** Requests per minute these settings make. */
        public int requestsPerMinute() {
            return (int) Math.ceil(this.servers.size() * 60_000.0 / Math.max(1, this.interval.toMillis()));
        }
    }

    /** A power signal (never {@code kill}). */
    public enum Signal {
        START, STOP, RESTART;

        String wire() {
            return this.name().toLowerCase(Locale.ROOT);
        }
    }

    /** How a power action ended: {@code ok}, or why not. */
    public record PowerResult(boolean ok, String detail) {
    }

    /** What /network status shows for one server. */
    public record ServerStatus(String server, String id, @Nullable String state, @Nullable Instant at, @Nullable String error) {
    }

    /** What /network status shows. */
    public record Status(boolean enabled, @Nullable String problem, @Nullable Instant pausedUntil, @Nullable String lastError,
                         List<ServerStatus> servers, int requestsPerMinute) {
    }

    private static final class PerServer {
        volatile boolean inFlight;
        volatile @Nullable String state;
        volatile @Nullable Instant at;
        volatile @Nullable String error;
    }

    private final Settings settings;
    private final @Nullable String key;
    private final ServerStates states;
    private final Clock clock;
    private final Logger logger;
    private final @Nullable ExecutorService executor;
    private final @Nullable HttpClient http;
    private final @Nullable String problem;
    private final Map<String, PerServer> servers = new ConcurrentHashMap<>();
    private volatile @Nullable Instant pausedUntil;
    private volatile @Nullable String lastError;
    private final AtomicInteger backoffs = new AtomicInteger();

    /**
     * @param key the API key from {@link #KEY_VARIABLE} (null or blank when not set)
     */
    public PelicanClient(final Settings settings, final @Nullable String key, final ServerStates states, final Clock clock, final Logger logger) {
        this.settings = settings;
        this.key = key == null || key.isBlank() ? null : key.strip();
        this.states = states;
        this.clock = clock;
        this.logger = logger;
        settings.servers().keySet().forEach(server -> this.servers.put(server, new PerServer()));
        String found = null;
        if (settings.enabled()) {
            if (settings.panel() == null) {
                found = "pelican.panel-url is not set";
            } else if (this.key == null) {
                found = KEY_VARIABLE + " is not set in the proxy's environment";
            } else if (settings.servers().isEmpty()) {
                found = "pelican.servers maps no server";
            }
        }
        this.problem = found;
        if (settings.enabled() && found == null) {
            final AtomicInteger thread = new AtomicInteger();
            this.executor = Executors.newFixedThreadPool(2, runnable -> {
                final Thread created = new Thread(runnable, "oNetwork-pelican-" + thread.incrementAndGet());
                created.setDaemon(true);
                return created;
            });
            this.http = HttpClient.newBuilder().executor(this.executor).connectTimeout(settings.timeout())
                .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
            if (settings.requestsPerMinute() > DEFAULT_LIMIT_PER_MINUTE * 3 / 4) {
                logger.warn("Pelican: {} servers every {} s are {} requests per minute; Pelican's default limit is {} per key. "
                        + "Raise pelican.poll-interval or Pelican's APP_API_CLIENT_RATELIMIT.", settings.servers().size(),
                    settings.interval().toSeconds(), settings.requestsPerMinute(), DEFAULT_LIMIT_PER_MINUTE);
            }
        } else {
            this.executor = null;
            this.http = null;
            if (found != null) {
                logger.warn("Pelican is enabled but can't be used: {}. Server states come from pings and the bridge only.", found);
            }
        }
    }

    /** Whether requests are made. */
    public boolean active() {
        return this.http != null;
    }

    public Settings settings() {
        return this.settings;
    }

    /**
     * Starts a request for every mapped server that has none running (the poll task). Returns at once;
     * the future completes when these requests are done (tests wait on it, the poll task doesn't).
     */
    public CompletableFuture<Void> poll() {
        final HttpClient client = this.http;
        if (client == null) {
            return CompletableFuture.completedFuture(null);
        }
        final Instant paused = this.pausedUntil;
        if (paused != null && this.clock.instant().isBefore(paused)) {
            return CompletableFuture.completedFuture(null);
        }
        final List<CompletableFuture<?>> running = new ArrayList<>();
        for (final Map.Entry<String, String> mapping : this.settings.servers().entrySet()) {
            final PerServer per = this.servers.get(mapping.getKey());
            if (per == null || per.inFlight) {
                continue;
            }
            per.inFlight = true;
            final HttpRequest request;
            try {
                request = HttpRequest.newBuilder(this.uri(mapping.getValue())).timeout(this.settings.timeout())
                    .header("Accept", "application/json").header("Authorization", "Bearer " + this.key).GET().build();
            } catch (final IllegalArgumentException e) {
                per.inFlight = false;
                per.error = "bad request URL";
                continue;
            }
            running.add(client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .whenComplete((response, error) -> {
                    try {
                        this.handle(mapping.getKey(), per, response, error);
                    } catch (final RuntimeException e) {
                        this.logger.error("Handling Pelican's answer for {} failed", mapping.getKey(), e);
                    } finally {
                        per.inFlight = false;
                    }
                }).exceptionally(error -> null));
        }
        return CompletableFuture.allOf(running.toArray(CompletableFuture[]::new));
    }

    /** Whether {@code server} is mapped and requests are made. */
    public boolean canPower(final String server) {
        return this.http != null && this.settings.servers().containsKey(server);
    }

    /**
     * Sends a power signal to the server's Pelican server. Never throws and never blocks: the future
     * completes with the outcome (204 = accepted by the panel). Not paused by a 429 of the poll, so a
     * staff action is never lost silently; a 429 here is reported as a failure.
     */
    public CompletableFuture<PowerResult> power(final String server, final Signal signal) {
        final HttpClient client = this.http;
        final String id = this.settings.servers().get(server);
        if (client == null) {
            return CompletableFuture.completedFuture(new PowerResult(false, this.problem != null ? this.problem : "Pelican is off"));
        }
        if (id == null) {
            return CompletableFuture.completedFuture(new PowerResult(false, server + " isn't mapped in pelican.servers"));
        }
        final HttpRequest request;
        try {
            request = HttpRequest.newBuilder(this.endpoint(id, "power")).timeout(this.settings.timeout())
                .header("Accept", "application/json").header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + this.key)
                .POST(HttpRequest.BodyPublishers.ofString("{\"signal\":\"" + signal.wire() + "\"}")).build();
        } catch (final IllegalArgumentException e) {
            return CompletableFuture.completedFuture(new PowerResult(false, "bad request URL"));
        }
        return client.sendAsync(request, HttpResponse.BodyHandlers.discarding()).handle((response, error) -> {
            if (error != null || response == null) {
                final Throwable cause = error != null && error.getCause() != null ? error.getCause() : error;
                return this.powerFailed(server, signal, "no answer (" + (cause == null ? "unknown" : cause.getClass().getSimpleName()) + ")");
            }
            return switch (response.statusCode()) {
                case 204, 200 -> new PowerResult(true, "accepted");
                case 401, 403 -> this.powerFailed(server, signal, "HTTP " + response.statusCode()
                    + ": the API key's user lacks control." + signal.wire() + " on this server");
                case 404 -> this.powerFailed(server, signal, "HTTP 404: no server with this UUID on the panel");
                case 409 -> this.powerFailed(server, signal, "HTTP 409: the panel refused (the server may be suspended, installing or busy)");
                case 429 -> this.powerFailed(server, signal, "HTTP 429: rate limited by Pelican");
                default -> this.powerFailed(server, signal, "HTTP " + response.statusCode());
            };
        });
    }

    private PowerResult powerFailed(final String server, final Signal signal, final String detail) {
        this.logger.warn("Pelican {} of {} failed: {}", signal.wire(), server, detail);
        return new PowerResult(false, detail);
    }

    URI uri(final String id) {
        return this.endpoint(id, "resources");
    }

    private URI endpoint(final String id, final String what) {
        final URI panel = this.settings.panel();
        if (panel == null) {
            throw new IllegalArgumentException("no panel");
        }
        String base = panel.toString();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return URI.create(base + "/api/client/servers/" + id + "/" + what);
    }

    private void handle(final String server, final PerServer per, final @Nullable HttpResponse<String> response, final @Nullable Throwable error) {
        if (error != null || response == null) {
            final Throwable cause = error != null && error.getCause() != null ? error.getCause() : error;
            this.fail(server, per, "no answer (" + (cause == null ? "unknown" : cause.getClass().getSimpleName()) + ")");
            return;
        }
        final int code = response.statusCode();
        if (code == 429) {
            final Duration wait = this.retryAfter(response.headers().firstValue("Retry-After").orElse(null));
            this.pausedUntil = this.clock.instant().plus(wait);
            this.fail(server, per, "rate limited by Pelican (429); paused for " + wait.toSeconds() + " s");
            return;
        }
        if (code == 401 || code == 403) {
            this.fail(server, per, "HTTP " + code + ": the API key is wrong or may not see this server");
            return;
        }
        if (code == 404) {
            this.fail(server, per, "HTTP 404: no server with this UUID on the panel");
            return;
        }
        if (code != 200) {
            this.fail(server, per, "HTTP " + code);
            return;
        }
        final String state = parseState(response.body());
        final ServerStates.Power power = power(state);
        if (power == null) {
            this.fail(server, per, state == null ? "answer has no current_state" : "unknown state " + shorten(state));
            return;
        }
        this.backoffs.set(0);
        per.state = state.toLowerCase(Locale.ROOT);
        per.at = this.clock.instant();
        per.error = null;
        this.states.pelican(server, power);
    }

    private void fail(final String server, final PerServer per, final String error) {
        per.error = error;
        final String before = this.lastError;
        this.lastError = server + ": " + error;
        if (!this.lastError.equals(before)) {
            this.logger.warn("Pelican, server {}: {}", server, error);
        }
    }

    /** {@code Retry-After} as seconds or an HTTP date; without one, a pause that doubles each time (up to 5 min). */
    Duration retryAfter(final @Nullable String header) {
        if (header != null) {
            final String value = header.strip();
            try {
                final long seconds = Long.parseLong(value);
                if (seconds >= 0) {
                    return clamp(Duration.ofSeconds(seconds));
                }
            } catch (final NumberFormatException ignored) {
                try {
                    final Instant at = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                    return clamp(Duration.between(this.clock.instant(), at));
                } catch (final DateTimeParseException ignoredToo) {
                    // fall through to the doubling pause
                }
            }
        }
        final int count = Math.min(this.backoffs.incrementAndGet(), 10);
        final Duration doubled = this.settings.interval().multipliedBy(1L << count);
        return clamp(doubled);
    }

    private static Duration clamp(final Duration wait) {
        if (wait.isNegative() || wait.isZero()) {
            return Duration.ofSeconds(1);
        }
        return wait.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : wait;
    }

    /** {@code current_state} from the answer, wrapped in {@code attributes} or not. */
    static @Nullable String parseState(final @Nullable String body) {
        if (body == null || body.length() > 65_536) {
            return null;
        }
        try {
            final JsonElement root = JsonParser.parseString(body);
            if (!root.isJsonObject()) {
                return null;
            }
            JsonObject object = root.getAsJsonObject();
            if (object.get("attributes") instanceof final JsonObject attributes) {
                object = attributes;
            }
            if (object.get("is_suspended") instanceof final com.google.gson.JsonPrimitive suspended && suspended.isBoolean() && suspended.getAsBoolean()) {
                return "offline";
            }
            final JsonElement state = object.get("current_state");
            return state != null && state.isJsonPrimitive() && state.getAsJsonPrimitive().isString() ? state.getAsString() : null;
        } catch (final JsonParseException | IllegalStateException e) {
            return null;
        }
    }

    static ServerStates.@Nullable Power power(final @Nullable String state) {
        if (state == null) {
            return null;
        }
        return switch (state.toLowerCase(Locale.ROOT)) {
            case "running" -> ServerStates.Power.RUNNING;
            case "starting" -> ServerStates.Power.STARTING;
            case "stopping" -> ServerStates.Power.STOPPING;
            case "offline" -> ServerStates.Power.OFFLINE;
            default -> null;
        };
    }

    private static String shorten(final String text) {
        return text.length() > 24 ? text.substring(0, 24) + "…" : text;
    }

    public Status status() {
        final List<ServerStatus> list = new ArrayList<>();
        new TreeMap<>(this.settings.servers()).forEach((server, id) -> {
            final PerServer per = this.servers.get(server);
            list.add(new ServerStatus(server, id, per == null ? null : per.state, per == null ? null : per.at, per == null ? null : per.error));
        });
        final Instant paused = this.pausedUntil;
        return new Status(this.settings.enabled(), this.problem, paused != null && this.clock.instant().isBefore(paused) ? paused : null,
            this.lastError, list, this.settings.requestsPerMinute());
    }

    @Override
    public void close() {
        if (this.http != null) {
            this.http.shutdownNow();
        }
        if (this.executor != null) {
            this.executor.shutdownNow();
        }
    }
}
