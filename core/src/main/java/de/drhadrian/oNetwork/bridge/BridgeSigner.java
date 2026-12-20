package de.drhadrian.oNetwork.bridge;

import org.jspecify.annotations.Nullable;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;

/**
 * Signs proxy → backend requests (PROTOCOL.md §5): HMAC-SHA256 with the network's shared secret over the
 * canonical string, base64url without padding. The secret is never logged, shown or put in
 * {@link #toString()}.
 */
public final class BridgeSigner {

    /** The proxy's environment variable holding the shared secret. */
    public static final String SECRET_VARIABLE = "ONETWORK_BRIDGE_SECRET";
    /** Shortest secret accepted. */
    public static final int MIN_SECRET_LENGTH = 32;

    private final byte[] key;

    private BridgeSigner(final byte[] key) {
        this.key = key;
    }

    /** A signer for {@code secret} (whitespace around it removed), or null when it is missing or too short. */
    public static @Nullable BridgeSigner of(final @Nullable String secret) {
        if (secret == null) {
            return null;
        }
        final String stripped = secret.strip();
        if (stripped.codePointCount(0, stripped.length()) < MIN_SECRET_LENGTH) {
            return null;
        }
        return new BridgeSigner(stripped.getBytes(StandardCharsets.UTF_8));
    }

    /** The canonical string of a request (§5). */
    public static String canonical(final BridgeMessage.Request request) {
        return switch (request) {
            case BridgeMessage.CountdownRequest countdown -> canonical("countdown-request", countdown.server(), countdown.id(), "",
                countdown.action().wire(), Integer.toString(countdown.seconds()), countdown.reason() == null ? "" : countdown.reason(), countdown.ts());
            case BridgeMessage.CancelRequest cancel -> canonical("cancel-request", cancel.server(), cancel.id(), cancel.countdown(), "", "", "",
                cancel.ts());
        };
    }

    private static String canonical(final String type, final String server, final String id, final String countdown, final String action,
                                     final String seconds, final String reason, final long ts) {
        return String.join("\n", "onetwork-bridge", Integer.toString(BridgeCodec.VERSION), type, server, id, countdown, action, seconds,
            reason, Long.toString(ts));
    }

    /** The {@code sig} of a canonical string. */
    public String sign(final String canonical) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(this.mac(canonical));
    }

    /**
     * Whether {@code sig} is the signature of {@code request}: the expected base64url text and the received
     * one are compared as ASCII bytes in constant time. Never by decoding the received text: base64url's last
     * character carries two unused bits, so "…e8" and "…e9" decode to the same bytes (PROTOCOL.md vector 24).
     */
    public boolean verify(final BridgeMessage.Request request) {
        return MessageDigest.isEqual(this.sign(canonical(request)).getBytes(StandardCharsets.US_ASCII),
            request.sig().getBytes(StandardCharsets.US_ASCII));
    }

    /** A countdown request, signed. */
    public BridgeMessage.CountdownRequest countdown(final String server, final String id, final BridgeMessage.Action action, final int seconds,
                                                    final @Nullable String reason, final long ts) {
        final BridgeMessage.CountdownRequest unsigned = new BridgeMessage.CountdownRequest(server, id, action, seconds, reason, ts, "");
        return new BridgeMessage.CountdownRequest(server, id, action, seconds, reason, ts, this.sign(canonical(unsigned)));
    }

    /** A cancel request, signed. */
    public BridgeMessage.CancelRequest cancel(final String server, final String id, final String countdown, final long ts) {
        final BridgeMessage.CancelRequest unsigned = new BridgeMessage.CancelRequest(server, id, countdown, ts, "");
        return new BridgeMessage.CancelRequest(server, id, countdown, ts, this.sign(canonical(unsigned)));
    }

    private byte[] mac(final String canonical) {
        try {
            final Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(this.key, "HmacSHA256"));
            return mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
        } catch (final GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    @Override
    public String toString() {
        return "BridgeSigner[secret hidden]";
    }
}
