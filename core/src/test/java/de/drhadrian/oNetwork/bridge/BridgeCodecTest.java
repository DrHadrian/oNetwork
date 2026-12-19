package de.drhadrian.oNetwork.bridge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The test vectors of PROTOCOL.md §6, and round trips. */
class BridgeCodecTest {

    private static BridgeCodec.Decoded decode(final String text) {
        return BridgeCodec.decode(text.getBytes(StandardCharsets.UTF_8));
    }

    private static BridgeMessage ok(final String text) {
        return assertInstanceOf(BridgeCodec.Decoded.Ok.class, decode(text), text).message();
    }

    private static BridgeCodec.Problem rejected(final String text) {
        return assertInstanceOf(BridgeCodec.Decoded.Rejected.class, decode(text), text).problem();
    }

    @Test
    void validVectors() {
        assertEquals(new BridgeMessage.Hello("1.0.0", "m4u"), ok("{\"v\":1,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"server\":\"m4u\"}"));
        assertEquals(new BridgeMessage.RestartScheduled("daily-2026-12-19", 300, "daily-restart"),
            ok("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"daily-2026-12-19\",\"seconds\":300,\"reason\":\"daily-restart\"}"));
        assertEquals(new BridgeMessage.RestartScheduled("a", 1, null), ok("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"a\",\"seconds\":1}"));
        assertEquals(new BridgeMessage.RestartCancelled("daily-2026-12-19"), ok("{\"v\":1,\"type\":\"restart-cancelled\",\"id\":\"daily-2026-12-19\"}"));
        assertEquals(new BridgeMessage.CountdownEnded("daily-2026-12-19"), ok("{\"v\":1,\"type\":\"countdown-ended\",\"id\":\"daily-2026-12-19\"}"));
        assertEquals(new BridgeMessage.Stopping(null), ok("{\"v\":1,\"type\":\"stopping\"}"));
        assertEquals(new BridgeMessage.SubscribeStates(), ok("{\"v\":1,\"type\":\"subscribe-states\"}"));
        assertEquals(new BridgeMessage.RestartRequest("r-7f3a", 120, "update"),
            ok("{\"v\":1,\"type\":\"restart-request\",\"id\":\"r-7f3a\",\"seconds\":120,\"reason\":\"update\"}"));
        assertEquals(new BridgeMessage.CancelRequest("r-7f3a"), ok("{\"v\":1,\"type\":\"cancel-request\",\"id\":\"r-7f3a\"}"));
    }

    @Test
    void invalidVectors() {
        final BridgeCodec.Decoded.Rejected version = assertInstanceOf(BridgeCodec.Decoded.Rejected.class,
            decode("{\"v\":2,\"type\":\"hello\",\"bridge\":\"9.0.0\",\"server\":\"m4u\"}"));
        assertEquals(BridgeCodec.Problem.UNKNOWN_VERSION, version.problem());
        assertEquals(2, version.version());
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"x\",\"seconds\":0}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"x\",\"seconds\":86401}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"has space\",\"seconds\":5}"));
        assertEquals(BridgeCodec.Problem.UNKNOWN_TYPE, rejected("{\"v\":1,\"type\":\"launch-rockets\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":1,\"type\":\"hello\"}"));
        assertEquals(BridgeCodec.Problem.NOT_JSON, rejected("not json"));
        final String big = "{\"v\":1,\"type\":\"hello\",\"bridge\":\"1\",\"server\":\"m4u\",\"pad\":\"" + "x".repeat(4100) + "\"}";
        assertEquals(BridgeCodec.Problem.TOO_BIG, rejected(big));
    }

    @Test
    void theReasonIsPlainText() {
        assertEquals(new BridgeMessage.RestartScheduled("x", 5, "<red>boom"),
            ok("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"x\",\"seconds\":5,\"reason\":\"<red>boom\"}"));
    }

    @Test
    void edgeCases() {
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"x\",\"seconds\":5.5}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"x\",\"seconds\":\"5\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":\"1\",\"type\":\"stopping\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"type\":\"stopping\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"" + "a".repeat(37) + "\",\"seconds\":5}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":1,\"type\":\"restart-scheduled\",\"id\":\"x\",\"seconds\":5,\"reason\":\"\"}"));
        assertEquals(BridgeCodec.Problem.NOT_JSON, rejected("[1,2]"));
        assertEquals(BridgeCodec.Problem.NOT_JSON, rejected("{\"v\":1,"));
        assertEquals(BridgeCodec.Problem.NOT_JSON, BridgeCodec.decode(new byte[] {(byte) 0xff, (byte) 0xfe}) instanceof final BridgeCodec.Decoded.Rejected r
            ? r.problem() : null);
        assertEquals(new BridgeMessage.Stopping("daily"), ok("{\"v\":1,\"type\":\"stopping\",\"id\":\"daily\",\"extra\":[1,2,3]}"),
            "unknown fields are ignored");
    }

    @Test
    void encodingIsCompactAndRoundTrips() {
        assertArrayEquals("{\"v\":1,\"type\":\"restart-request\",\"id\":\"r-7f3a\",\"seconds\":120,\"reason\":\"update\"}".getBytes(StandardCharsets.UTF_8),
            BridgeCodec.encode(new BridgeMessage.RestartRequest("r-7f3a", 120, "update")));
        final List<BridgeMessage> messages = List.of(new BridgeMessage.Hello("1.0.0", "m4u"), new BridgeMessage.RestartScheduled("a", 9, null),
            new BridgeMessage.RestartCancelled("a"), new BridgeMessage.CountdownEnded("a"), new BridgeMessage.Stopping(null),
            new BridgeMessage.SubscribeStates(), new BridgeMessage.CancelRequest("b"),
            new BridgeMessage.States(1766150400L, List.of(
                new BridgeMessage.GroupState("smp", "M4U", "game", "RESTARTING", 1766150460L, 0, 150),
                new BridgeMessage.GroupState("lobby", "Lobby", "hub", "ONLINE", null, 12, 100))));
        for (final BridgeMessage message : messages) {
            assertEquals(message, ok(new String(BridgeCodec.encode(message), StandardCharsets.UTF_8)));
        }
        assertEquals("{\"v\":1,\"type\":\"states\",\"at\":1766150400,\"groups\":[{\"name\":\"lobby\",\"display\":\"Lobby\",\"role\":\"hub\","
                + "\"state\":\"ONLINE\",\"eta\":null,\"online\":12,\"max\":100}]}",
            new String(BridgeCodec.encode(new BridgeMessage.States(1766150400L,
                List.of(new BridgeMessage.GroupState("lobby", "Lobby", "hub", "ONLINE", null, 12, 100)))), StandardCharsets.UTF_8));
    }

    @Test
    void aMessageThatWouldBeTooBigIsNeverSent() {
        assertThrows(IllegalArgumentException.class, () -> BridgeCodec.encode(new BridgeMessage.Hello("1", "x".repeat(5000))));
    }
}
