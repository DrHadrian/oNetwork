package de.drhadrian.oNetwork.pelican;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.drhadrian.oNetwork.api.network.ServerState;
import de.drhadrian.oNetwork.api.server.Reachability;
import de.drhadrian.oNetwork.state.ServerStates;
import de.drhadrian.oNetwork.testing.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.Logger;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** The Pelican client against a fake panel on localhost (C3). */
class PelicanClientTest {

    private static final String KEY = "ptlc_secret-key-1234567890";

    /** What the fake panel answers per server id: status code, body, headers. */
    private record Answer(int status, String body, Map<String, String> headers) {
    }

    private final Map<String, Answer> answers = new ConcurrentHashMap<>();
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final List<String> auth = new CopyOnWriteArrayList<>();
    private final AtomicInteger requests = new AtomicInteger();
    private final MutableClock clock = new MutableClock();
    private final Logger logger = mock(Logger.class);
    private HttpServer panel;
    private ServerStates states;
    private PelicanClient client;

    @BeforeEach
    void setUp() throws IOException {
        this.panel = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        this.panel.createContext("/", this::answer);
        this.panel.start();
        this.states = new ServerStates(ServerStates.Settings.DEFAULTS, this.clock, this.logger);
    }

    @AfterEach
    void tearDown() {
        if (this.client != null) {
            this.client.close();
        }
        this.panel.stop(0);
    }

    private void answer(final HttpExchange exchange) throws IOException {
        this.requests.incrementAndGet();
        this.paths.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
        this.auth.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
        final String id = exchange.getRequestURI().getPath().split("/")[4];
        final Answer answer = this.answers.getOrDefault(id, new Answer(404, "{}", Map.of()));
        answer.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
        final byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(answer.status(), body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private static String stats(final String state) {
        return "{\"object\":\"stats\",\"attributes\":{\"current_state\":\"" + state + "\",\"is_suspended\":false,\"resources\":{\"memory_bytes\":1}}}";
    }

    private PelicanClient client(final Map<String, String> servers, final String key) {
        final URI url = URI.create("http://127.0.0.1:" + this.panel.getAddress().getPort() + "/");
        this.client = new PelicanClient(new PelicanClient.Settings(true, url, Duration.ofSeconds(5), Duration.ofSeconds(5), servers), key,
            this.states, this.clock, this.logger);
        return this.client;
    }

    private void poll() throws Exception {
        this.client.poll().get(10, TimeUnit.SECONDS);
    }

    @Test
    void readsThePowerStateFromTheClientApi() throws Exception {
        this.answers.put("1a2b3c4d", new Answer(200, stats("running"), Map.of()));
        this.client(Map.of("m4u", "1a2b3c4d"), KEY);
        this.states.ping("m4u", Reachability.down(this.clock.instant()));
        this.poll();
        assertEquals(List.of("GET /api/client/servers/1a2b3c4d/resources"), this.paths);
        assertEquals(List.of("Bearer " + KEY), this.auth);
        assertEquals(ServerState.STARTING, this.states.snapshot("m4u").state(), "running with failing pings");
        assertEquals("running", this.client.status().servers().getFirst().state());
        assertNull(this.client.status().servers().getFirst().error());
    }

    @Test
    void theAnswerWithoutTheWrapperWorksToo() {
        assertEquals("starting", PelicanClient.parseState("{\"current_state\":\"starting\"}"));
        assertEquals("offline", PelicanClient.parseState("{\"attributes\":{\"current_state\":\"running\",\"is_suspended\":true}}"));
        assertNull(PelicanClient.parseState("[]"));
        assertNull(PelicanClient.parseState("nope"));
        assertNull(PelicanClient.power("installing"));
    }

    @Test
    void aWrongMappingIsAWarningAndPingsWin() throws Exception {
        this.answers.put("1a2b3c4d", new Answer(200, stats("offline"), Map.of()));
        this.client(Map.of("m4u", "1a2b3c4d"), KEY);
        this.states.ping("m4u", Reachability.up(5, 150, this.clock.instant()));
        this.poll();
        assertEquals(ServerState.ONLINE, this.states.snapshot("m4u").state());
        assertTrue(this.states.warnings("m4u").getLast().contains("Pelican mapping looks wrong"));
    }

    @Test
    void a429PausesAllRequestsForItsRetryAfter() throws Exception {
        this.answers.put("1a2b3c4d", new Answer(429, "{}", Map.of("Retry-After", "30")));
        this.client(Map.of("m4u", "1a2b3c4d"), KEY);
        this.poll();
        assertEquals(1, this.requests.get());
        assertNotNull(this.client.status().pausedUntil());
        assertTrue(this.client.status().lastError().contains("429"));
        this.clock.advance(Duration.ofSeconds(29));
        this.poll();
        assertEquals(1, this.requests.get(), "still paused");
        this.answers.put("1a2b3c4d", new Answer(200, stats("running"), Map.of()));
        this.clock.advance(Duration.ofSeconds(2));
        this.poll();
        assertEquals(2, this.requests.get());
        assertNull(this.client.status().pausedUntil());
    }

    @Test
    void a429WithoutRetryAfterDoubles() {
        this.client(Map.of("m4u", "1a2b3c4d"), KEY);
        assertEquals(Duration.ofSeconds(10), this.client.retryAfter(null));
        assertEquals(Duration.ofSeconds(20), this.client.retryAfter(null));
        assertEquals(Duration.ofSeconds(40), this.client.retryAfter("soon"));
        assertEquals(Duration.ofMinutes(5), this.client.retryAfter("100000"));
        assertEquals(Duration.ofSeconds(7), this.client.retryAfter("7"));
    }

    @Test
    void errorsAreShownButTheKeyNeverIs() throws Exception {
        this.answers.put("aaaaaaaa", new Answer(403, "{\"errors\":[]}", Map.of()));
        this.answers.put("bbbbbbbb", new Answer(302, "", Map.of("Location", "https://evil.example.com/")));
        this.client(Map.of("m4u", "aaaaaaaa", "lobby", "bbbbbbbb", "events", "cccccccc"), KEY);
        this.poll();
        final PelicanClient.Status status = this.client.status();
        final String shown = status.toString();
        assertFalse(shown.contains(KEY));
        assertTrue(status.servers().stream().allMatch(server -> server.error() != null), shown);
        assertEquals(3, this.requests.get(), "the redirect isn't followed");
        final ArgumentCaptor<Object> arguments = ArgumentCaptor.forClass(Object.class);
        verify(this.logger, atLeast(1)).warn(org.mockito.ArgumentMatchers.anyString(), arguments.capture(), arguments.capture());
        assertTrue(arguments.getAllValues().stream().noneMatch(value -> String.valueOf(value).contains(KEY)));
    }

    @Test
    void withoutTheKeyNothingIsRequested() throws Exception {
        this.client(Map.of("m4u", "1a2b3c4d"), " ");
        assertFalse(this.client.active());
        this.poll();
        assertEquals(0, this.requests.get());
        assertTrue(this.client.status().problem().contains(PelicanClient.KEY_VARIABLE));
    }

    @Test
    void offByDefault() throws Exception {
        this.client = new PelicanClient(PelicanClient.Settings.off(), KEY, this.states, this.clock, this.logger);
        assertFalse(this.client.active());
        this.poll();
        assertEquals(0, this.requests.get());
    }

    @Test
    void aSlowPanelNeverBlocksThePollAndRequestsDontPileUp() throws Exception {
        this.panel.removeContext("/");
        this.panel.createContext("/", exchange -> {
            this.requests.incrementAndGet();
            try {
                Thread.sleep(1500);
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            final byte[] body = stats("running").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        this.client(Map.of("m4u", "1a2b3c4d"), KEY);
        final long started = System.nanoTime();
        final var first = this.client.poll();
        this.client.poll();
        this.client.poll();
        assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(500), "poll returns at once");
        first.get(10, TimeUnit.SECONDS);
        assertEquals(1, this.requests.get(), "one request per server at a time");
    }

    @Test
    void theRequestLimitIsWorkedOut() {
        final PelicanClient.Settings settings = new PelicanClient.Settings(true, URI.create("https://panel.example.com"), Duration.ofSeconds(5),
            Duration.ofSeconds(5), Map.of("a", "aaaaaaaa", "b", "bbbbbbbb"));
        assertEquals(24, settings.requestsPerMinute());
    }
}
