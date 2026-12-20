package de.drhadrian.oNetwork.bridge;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The test vectors of PROTOCOL.md §7 (v2), and round trips. */
class BridgeCodecTest {

    static BridgeCodec.Decoded decode(final String text) {
        return BridgeCodec.decode(text.getBytes(StandardCharsets.UTF_8));
    }

    static BridgeMessage ok(final String text) {
        return assertInstanceOf(BridgeCodec.Decoded.Ok.class, decode(text), text).message();
    }

    private static BridgeCodec.Problem rejected(final String text) {
        return assertInstanceOf(BridgeCodec.Decoded.Rejected.class, decode(text), text).problem();
    }

    @Test
    void validVectors() {
        assertEquals(new BridgeMessage.Hello("1.0.0", "m4u", true, null), ok("{\"v\":2,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"server\":\"m4u\",\"requests\":true}"));
        assertEquals(new BridgeMessage.Hello("1.0.0", null, false, "no-server-name"),
            ok("{\"v\":2,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"requests\":false,\"why\":\"no-server-name\"}"));
        assertEquals(new BridgeMessage.CountdownScheduled("daily-2026-12-19", BridgeMessage.Action.RESTART, 300, "daily-restart"),
            ok("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"daily-2026-12-19\",\"action\":\"restart\",\"seconds\":300,\"reason\":\"daily-restart\"}"));
        assertEquals(new BridgeMessage.CountdownScheduled("a", BridgeMessage.Action.STOP, 1, null),
            ok("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"a\",\"action\":\"stop\",\"seconds\":1}"));
        assertEquals(new BridgeMessage.CountdownCancelled("daily-2026-12-19"), ok("{\"v\":2,\"type\":\"countdown-cancelled\",\"id\":\"daily-2026-12-19\"}"));
        assertEquals(new BridgeMessage.CountdownEnded("daily-2026-12-19"), ok("{\"v\":2,\"type\":\"countdown-ended\",\"id\":\"daily-2026-12-19\"}"));
        assertEquals(new BridgeMessage.Stopping(null), ok("{\"v\":2,\"type\":\"stopping\"}"));
        assertEquals(new BridgeMessage.SubscribeStates(), ok("{\"v\":2,\"type\":\"subscribe-states\"}"));
        assertEquals(new BridgeMessage.RequestRejected("r-7f3a", BridgeMessage.Why.EXPIRED),
            ok("{\"v\":2,\"type\":\"request-rejected\",\"id\":\"r-7f3a\",\"why\":\"expired\"}"));
    }

    @Test
    void invalidVectors() {
        final BridgeCodec.Decoded.Rejected version = assertInstanceOf(BridgeCodec.Decoded.Rejected.class,
            decode("{\"v\":1,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"server\":\"m4u\"}"));
        assertEquals(BridgeCodec.Problem.UNKNOWN_VERSION, version.problem());
        assertEquals(1, version.version());
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"x\",\"action\":\"restart\",\"seconds\":0}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"x\",\"action\":\"restart\",\"seconds\":86401}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"has space\",\"action\":\"restart\",\"seconds\":5}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"x\",\"action\":\"reboot\",\"seconds\":5}"));
        assertEquals(BridgeCodec.Problem.UNKNOWN_TYPE, rejected("{\"v\":2,\"type\":\"launch-rockets\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"hello\",\"bridge\":\"1.0.0\"}"));
        assertEquals(BridgeCodec.Problem.NOT_JSON, rejected("not json"));
        final String big = "{\"v\":2,\"type\":\"stopping\",\"pad\":\"" + "x".repeat(4100) + "\"}";
        assertEquals(BridgeCodec.Problem.TOO_BIG, rejected(big));
    }

    @Test
    void theReasonIsPlainText() {
        assertEquals(new BridgeMessage.CountdownScheduled("x", BridgeMessage.Action.RESTART, 5, "<red>boom"),
            ok("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"x\",\"action\":\"restart\",\"seconds\":5,\"reason\":\"<red>boom\"}"));
    }

    @Test
    void edgeCases() {
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"x\",\"action\":\"restart\",\"seconds\":5.5}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":\"2\",\"type\":\"stopping\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"type\":\"stopping\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"x\",\"action\":\"restart\",\"seconds\":5,\"reason\":\"\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"countdown-scheduled\",\"id\":\"x\",\"action\":\"restart\",\"seconds\":5,\"reason\":\"a\\nb\"}"),
            "no control characters");
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"request-rejected\",\"id\":\"x\",\"why\":\"bored\"}"));
        assertEquals(BridgeCodec.Problem.INVALID, rejected("{\"v\":2,\"type\":\"cancel-request\",\"server\":\"m4u\",\"id\":\"c\",\"countdown\":\"r\",\"ts\":1,\"sig\":\"short\"}"));
        assertEquals(new BridgeMessage.RequestRejected("", BridgeMessage.Why.INVALID), ok("{\"v\":2,\"type\":\"request-rejected\",\"id\":\"\",\"why\":\"invalid\"}"));
        assertEquals(new BridgeMessage.Hello("1.0.0", null, true, null), ok("{\"v\":2,\"type\":\"hello\",\"bridge\":\"1.0.0\",\"server\":\"\",\"requests\":true}"),
            "an empty server name is not set");
        assertEquals(new BridgeMessage.Stopping("daily"), ok("{\"v\":2,\"type\":\"stopping\",\"id\":\"daily\",\"extra\":[1,2,3]}"), "unknown fields are ignored");
        assertEquals(BridgeCodec.Problem.NOT_JSON, BridgeCodec.decode(new byte[] {(byte) 0xff, (byte) 0xfe}) instanceof final BridgeCodec.Decoded.Rejected r
            ? r.problem() : null);
    }

    @Test
    void encodingIsCompactAndRoundTrips() {
        final List<BridgeMessage> messages = List.of(new BridgeMessage.Hello("1.0.0", "m4u", true, null),
            new BridgeMessage.Hello("1.0.0", null, false, "no-secret"),
            new BridgeMessage.CountdownScheduled("a", BridgeMessage.Action.STOP, 9, null), new BridgeMessage.CountdownCancelled("a"),
            new BridgeMessage.CountdownEnded("a"), new BridgeMessage.Stopping(null), new BridgeMessage.SubscribeStates(),
            new BridgeMessage.RequestRejected("r-1", BridgeMessage.Why.REPLAY),
            new BridgeMessage.CountdownRequest("m4u", "r-7f3a", BridgeMessage.Action.RESTART, 120, "update", 1766200000L,
                "A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8"),
            new BridgeMessage.CancelRequest("m4u", "c-19d2", "r-7f3a", 1766200005L, "HiyF1vRoIr93a6ix_s3GFsf2RTCruaGxqYjP579FFrg"),
            new BridgeMessage.States(1766150400L, List.of(
                new BridgeMessage.GroupState("smp", "M4U", "game", "RESTARTING", 1766150460L, 0, 150),
                new BridgeMessage.GroupState("lobby", "Lobby", "hub", "ONLINE", null, 12, 100))));
        for (final BridgeMessage message : messages) {
            assertEquals(message, ok(new String(BridgeCodec.encode(message), StandardCharsets.UTF_8)));
        }
        assertArrayEquals(("{\"v\":2,\"type\":\"countdown-request\",\"server\":\"m4u\",\"id\":\"r-7f3a\",\"action\":\"restart\",\"seconds\":120,"
                + "\"reason\":\"update\",\"ts\":1766200000,\"sig\":\"A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8\"}").getBytes(StandardCharsets.UTF_8),
            BridgeCodec.encode(messages.get(8)), "exactly vector 20");
    }

    @Test
    void aMessageThatWouldBeTooBigIsNeverSent() {
        assertThrows(IllegalArgumentException.class, () -> BridgeCodec.encode(new BridgeMessage.Hello("1", "x".repeat(5000), true, null)));
    }
}
