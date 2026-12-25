package de.drhadrian.oNetwork.bridge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The signed vectors of PROTOCOL.md §7 with the test secret: the proxy must produce exactly these. */
class BridgeSignerTest {

    static final String SECRET = "o-net-test-secret-0123456789abcdef";
    private final BridgeSigner signer = BridgeSigner.of(SECRET);

    private BridgeMessage.Request request(final String json) {
        return (BridgeMessage.Request) BridgeCodecTest.ok(json);
    }

    @Test
    void theProxySignsExactlyTheVectors() {
        assertEquals(new BridgeMessage.CountdownRequest("m4u", "r-7f3a", BridgeMessage.Action.RESTART, 120, "update", 1766200000L,
            "A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8"), this.signer.countdown("m4u", "r-7f3a", BridgeMessage.Action.RESTART, 120, "update", 1766200000L));
        assertEquals("lhd-_h0XsGnBSE_D5YlLXnRCtEK8jlgCEm3xR-8MJPo",
            this.signer.countdown("m4u", "r-7f3b", BridgeMessage.Action.STOP, 300, "Wartung für Update", 1766200000L).sig());
        assertEquals("zCQYkgIFNfwoLeerWDcsjZSmaxFU4ihHQVRw8xtRTlE",
            this.signer.countdown("m4u", "r-7f3c", BridgeMessage.Action.RESTART, 60, null, 1766200000L).sig());
        assertEquals("HiyF1vRoIr93a6ix_s3GFsf2RTCruaGxqYjP579FFrg", this.signer.cancel("m4u", "c-19d2", "r-7f3a", 1766200005L).sig());
        assertEquals("0nRjQfkc0GxykOyicqWbrXYZTgWinej7YsJp0r1SUxA",
            this.signer.countdown("m4u", "r-old1", BridgeMessage.Action.RESTART, 120, "update", 1766199960L).sig());
        assertEquals("5uiZgVO29hu4k9U03DnnVa8ob4bNEHF84DQFw3OOsTI",
            this.signer.countdown("lobby", "r-7f3d", BridgeMessage.Action.RESTART, 120, "update", 1766200000L).sig());
    }

    @Test
    void theCanonicalStringsAreAsWritten() {
        assertEquals("onetwork-bridge\n2\ncountdown-request\nm4u\nr-7f3a\n\nrestart\n120\nupdate\n1766200000",
            BridgeSigner.canonical(this.request("{\"v\":2,\"type\":\"countdown-request\",\"server\":\"m4u\",\"id\":\"r-7f3a\",\"action\":\"restart\","
                + "\"seconds\":120,\"reason\":\"update\",\"ts\":1766200000,\"sig\":\"A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8\"}")));
        assertEquals("onetwork-bridge\n2\ncancel-request\nm4u\nc-19d2\nr-7f3a\n\n\n\n1766200005",
            BridgeSigner.canonical(this.request("{\"v\":2,\"type\":\"cancel-request\",\"server\":\"m4u\",\"id\":\"c-19d2\",\"countdown\":\"r-7f3a\","
                + "\"ts\":1766200005,\"sig\":\"HiyF1vRoIr93a6ix_s3GFsf2RTCruaGxqYjP579FFrg\"}")));
    }

    @Test
    void verificationCatchesAWrongSignatureAndAChangedField() {
        final String vector20 = "{\"v\":2,\"type\":\"countdown-request\",\"server\":\"m4u\",\"id\":\"r-7f3a\",\"action\":\"restart\",\"seconds\":120,"
            + "\"reason\":\"update\",\"ts\":1766200000,\"sig\":\"A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8\"}";
        assertTrue(this.signer.verify(this.request(vector20)));
        assertFalse(this.signer.verify(this.request(vector20.replace("KacKe8", "KacKe9"))), "vector 24");
        assertFalse(this.signer.verify(this.request(vector20.replace("\"seconds\":120", "\"seconds\":10"))), "vector 25");
        assertTrue(this.signer.verify(this.request(vector20.replace("\"update\"", "\"upd\\u0061te\""))), "escapes sign like the decoded text");
        assertFalse(BridgeSigner.of("another-secret-with-at-least-32-chars").verify(this.request(vector20)));
    }

    @Test
    void aMissingOrShortSecretSignsNothingAndTheSecretIsNeverShown() {
        assertNull(BridgeSigner.of(null));
        assertNull(BridgeSigner.of("   "));
        assertNull(BridgeSigner.of("too-short"));
        assertEquals("A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8",
            BridgeSigner.of("  " + SECRET + "\n").countdown("m4u", "r-7f3a", BridgeMessage.Action.RESTART, 120, "update", 1766200000L).sig(),
            "whitespace around the secret is removed");
        for (final Object shown : List.of(this.signer.toString(), String.valueOf(this.signer))) {
            assertFalse(shown.toString().contains(SECRET));
        }
    }
}
