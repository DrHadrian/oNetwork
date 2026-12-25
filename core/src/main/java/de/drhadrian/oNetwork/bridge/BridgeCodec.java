package de.drhadrian.oNetwork.bridge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Reads and writes the messages of PROTOCOL.md (version 2): compact UTF-8 JSON, at most 4096 bytes,
 * every field checked against its range. Never throws for bad input: {@link #decode} returns a
 * {@link Decoded.Rejected} with the reason.
 */
public final class BridgeCodec {

    public static final int VERSION = 2;
    public static final int MAX_BYTES = 4096;
    public static final int MAX_GROUPS = 32;
    public static final int MAX_SECONDS = 86_400;

    private static final Pattern ID = Pattern.compile("[A-Za-z0-9-]{1,36}");
    private static final Pattern SIG = Pattern.compile("[A-Za-z0-9_-]{43}");

    /** Why a message was dropped (counted per server in /network status). */
    public enum Problem { TOO_BIG, NOT_JSON, UNKNOWN_VERSION, UNKNOWN_TYPE, INVALID }

    /** The result of {@link #decode}. */
    public sealed interface Decoded {
        record Ok(BridgeMessage message) implements Decoded {
        }

        /** {@code version} is the message's {@code v} for {@link Problem#UNKNOWN_VERSION}, else -1. */
        record Rejected(Problem problem, String detail, int version) implements Decoded {
        }
    }

    private BridgeCodec() {
    }

    public static Decoded decode(final byte[] data) {
        if (data.length > MAX_BYTES) {
            return reject(Problem.TOO_BIG, data.length + " bytes");
        }
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(data)).toString();
        } catch (final CharacterCodingException e) {
            return reject(Problem.NOT_JSON, "not UTF-8");
        }
        final JsonObject json;
        try {
            final JsonElement element = JsonParser.parseString(text);
            if (!element.isJsonObject()) {
                return reject(Problem.NOT_JSON, "not a JSON object");
            }
            json = element.getAsJsonObject();
        } catch (final JsonParseException | IllegalStateException e) {
            return reject(Problem.NOT_JSON, "not JSON");
        }
        final Integer version = integer(json, "v");
        if (version == null) {
            return reject(Problem.INVALID, "v is missing or not a whole number");
        }
        if (version != VERSION) {
            return new Decoded.Rejected(Problem.UNKNOWN_VERSION, "version " + version, version);
        }
        final String type = string(json, "type");
        if (type == null) {
            return reject(Problem.INVALID, "type is missing");
        }
        try {
            return new Decoded.Ok(switch (type) {
                case "hello" -> hello(json);
                case "countdown-scheduled" -> new BridgeMessage.CountdownScheduled(id(json, "id"), action(json), seconds(json), reason(json));
                case "countdown-cancelled" -> new BridgeMessage.CountdownCancelled(id(json, "id"));
                case "countdown-ended" -> new BridgeMessage.CountdownEnded(id(json, "id"));
                case "stopping" -> new BridgeMessage.Stopping(json.has("id") && !json.get("id").isJsonNull() ? id(json, "id") : null);
                case "subscribe-states" -> new BridgeMessage.SubscribeStates();
                case "request-rejected" -> rejected(json);
                case "countdown-request" -> new BridgeMessage.CountdownRequest(text(json, "server", 64), id(json, "id"), action(json),
                    seconds(json), reason(json), ts(json), sig(json));
                case "cancel-request" -> new BridgeMessage.CancelRequest(text(json, "server", 64), id(json, "id"), id(json, "countdown"),
                    ts(json), sig(json));
                case "states" -> states(json);
                default -> throw new UnknownType(type);
            });
        } catch (final UnknownType e) {
            return reject(Problem.UNKNOWN_TYPE, "type " + shorten(e.getMessage()));
        } catch (final Invalid e) {
            return reject(Problem.INVALID, type + ": " + e.getMessage());
        }
    }

    public static byte[] encode(final BridgeMessage message) {
        final JsonObject json = new JsonObject();
        json.addProperty("v", VERSION);
        switch (message) {
            case BridgeMessage.Hello hello -> {
                json.addProperty("type", "hello");
                json.addProperty("bridge", hello.bridge());
                if (hello.server() != null && !hello.server().isEmpty()) {
                    json.addProperty("server", hello.server());
                }
                json.addProperty("requests", hello.requests());
                if (!hello.requests() && hello.why() != null) {
                    json.addProperty("why", hello.why());
                }
            }
            case BridgeMessage.CountdownScheduled scheduled -> {
                json.addProperty("type", "countdown-scheduled");
                json.addProperty("id", scheduled.id());
                json.addProperty("action", scheduled.action().wire());
                json.addProperty("seconds", scheduled.seconds());
                if (scheduled.reason() != null) {
                    json.addProperty("reason", scheduled.reason());
                }
            }
            case BridgeMessage.CountdownCancelled cancelled -> {
                json.addProperty("type", "countdown-cancelled");
                json.addProperty("id", cancelled.id());
            }
            case BridgeMessage.CountdownEnded ended -> {
                json.addProperty("type", "countdown-ended");
                json.addProperty("id", ended.id());
            }
            case BridgeMessage.Stopping stopping -> {
                json.addProperty("type", "stopping");
                if (stopping.id() != null) {
                    json.addProperty("id", stopping.id());
                }
            }
            case BridgeMessage.SubscribeStates subscribe -> json.addProperty("type", "subscribe-states");
            case BridgeMessage.RequestRejected rejected -> {
                json.addProperty("type", "request-rejected");
                json.addProperty("id", rejected.id());
                json.addProperty("why", rejected.why().wire());
            }
            case BridgeMessage.CountdownRequest request -> {
                json.addProperty("type", "countdown-request");
                json.addProperty("server", request.server());
                json.addProperty("id", request.id());
                json.addProperty("action", request.action().wire());
                json.addProperty("seconds", request.seconds());
                if (request.reason() != null) {
                    json.addProperty("reason", request.reason());
                }
                json.addProperty("ts", request.ts());
                json.addProperty("sig", request.sig());
            }
            case BridgeMessage.CancelRequest cancel -> {
                json.addProperty("type", "cancel-request");
                json.addProperty("server", cancel.server());
                json.addProperty("id", cancel.id());
                json.addProperty("countdown", cancel.countdown());
                json.addProperty("ts", cancel.ts());
                json.addProperty("sig", cancel.sig());
            }
            case BridgeMessage.States states -> {
                json.addProperty("type", "states");
                json.addProperty("at", states.at());
                final JsonArray groups = new JsonArray();
                for (final BridgeMessage.GroupState group : states.groups().subList(0, Math.min(MAX_GROUPS, states.groups().size()))) {
                    final JsonObject entry = new JsonObject();
                    entry.addProperty("name", group.name());
                    entry.addProperty("display", group.display());
                    entry.addProperty("role", group.role());
                    entry.addProperty("state", group.state());
                    entry.add("eta", group.eta() == null ? JsonNull.INSTANCE : new JsonPrimitive(group.eta()));
                    entry.addProperty("online", group.online());
                    entry.addProperty("max", group.max());
                    groups.add(entry);
                }
                json.add("groups", groups);
            }
        }
        final byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IllegalArgumentException("message is " + bytes.length + " bytes, more than " + MAX_BYTES);
        }
        return bytes;
    }

    /** Whether {@code id} is a valid countdown id. */
    public static boolean validId(final String id) {
        return ID.matcher(id).matches();
    }

    /** Whether {@code reason} is a valid reason: 1-64 code points, no control characters. */
    public static boolean validReason(final String reason) {
        return validText(reason, 64);
    }

    /** 1 to {@code max} code points, no control characters (U+0000-U+001F, U+007F-U+009F). */
    static boolean validText(final String text, final int max) {
        final int count = text.codePointCount(0, text.length());
        return count >= 1 && count <= max && text.codePoints().noneMatch(Character::isISOControl);
    }

    private static BridgeMessage.Hello hello(final JsonObject json) {
        final String bridge = text(json, "bridge", 32);
        String server = null;
        if (json.has("server") && !json.get("server").isJsonNull()) {
            final String value = string(json, "server");
            if (value == null || !value.isEmpty() && !validText(value, 64)) {
                throw new Invalid("server must be 1-64 characters or empty");
            }
            server = value.isEmpty() ? null : value;
        }
        if (!(json.get("requests") instanceof final JsonPrimitive requests) || !requests.isBoolean()) {
            throw new Invalid("requests must be true or false");
        }
        final String why = requests.getAsBoolean() ? null : string(json, "why");
        return new BridgeMessage.Hello(bridge, server, requests.getAsBoolean(), why == null ? null : shorten(why));
    }

    private static BridgeMessage.RequestRejected rejected(final JsonObject json) {
        final String id = string(json, "id");
        if (id == null || !id.isEmpty() && !validId(id)) {
            throw new Invalid("id must be a request id or empty");
        }
        final BridgeMessage.Why why = BridgeMessage.Why.of(string(json, "why"));
        if (why == null) {
            throw new Invalid("why is not a known reason");
        }
        return new BridgeMessage.RequestRejected(id, why);
    }

    private static BridgeMessage.Action action(final JsonObject json) {
        final BridgeMessage.Action action = BridgeMessage.Action.of(string(json, "action"));
        if (action == null) {
            throw new Invalid("action must be restart or stop");
        }
        return action;
    }

    private static long ts(final JsonObject json) {
        final Long ts = number(json, "ts");
        if (ts == null || ts < 0) {
            throw new Invalid("ts must be a whole number of 0 or more");
        }
        return ts;
    }

    private static String sig(final JsonObject json) {
        final String sig = string(json, "sig");
        if (sig == null || !SIG.matcher(sig).matches()) {
            throw new Invalid("sig must be 43 base64url characters");
        }
        return sig;
    }

    private static BridgeMessage.States states(final JsonObject json) {
        final Long at = number(json, "at");
        if (at == null || at < 0) {
            throw new Invalid("at must be a whole number");
        }
        if (!(json.get("groups") instanceof final JsonArray array) || array.size() > MAX_GROUPS) {
            throw new Invalid("groups must be a list of at most " + MAX_GROUPS);
        }
        final List<BridgeMessage.GroupState> groups = new ArrayList<>();
        for (final JsonElement element : array) {
            if (!(element instanceof final JsonObject group)) {
                throw new Invalid("a group must be an object");
            }
            final Long eta = group.has("eta") && !group.get("eta").isJsonNull() ? number(group, "eta") : null;
            if (group.has("eta") && !group.get("eta").isJsonNull() && eta == null) {
                throw new Invalid("eta must be a whole number or null");
            }
            groups.add(new BridgeMessage.GroupState(text(group, "name", 64), text(group, "display", 64), text(group, "role", 16),
                text(group, "state", 16), eta, count(group, "online"), count(group, "max")));
        }
        return new BridgeMessage.States(at, groups);
    }

    private static String id(final JsonObject json, final String field) {
        final String id = string(json, field);
        if (id == null || !validId(id)) {
            throw new Invalid(field + " must be 1-36 characters A-Z a-z 0-9 -");
        }
        return id;
    }

    private static int seconds(final JsonObject json) {
        final Integer seconds = integer(json, "seconds");
        if (seconds == null || seconds < 1 || seconds > MAX_SECONDS) {
            throw new Invalid("seconds must be 1 to " + MAX_SECONDS);
        }
        return seconds;
    }

    private static @Nullable String reason(final JsonObject json) {
        if (!json.has("reason") || json.get("reason").isJsonNull()) {
            return null;
        }
        final String reason = string(json, "reason");
        if (reason == null || !validReason(reason)) {
            throw new Invalid("reason must be 1-64 characters");
        }
        return reason;
    }

    private static String text(final JsonObject json, final String field, final int max) {
        final String value = string(json, field);
        if (value == null || !validText(value, max)) {
            throw new Invalid(field + " must be 1-" + max + " characters");
        }
        return value;
    }

    private static int count(final JsonObject json, final String field) {
        final Integer value = integer(json, field);
        if (value == null || value < 0) {
            throw new Invalid(field + " must be a whole number of 0 or more");
        }
        return value;
    }

    private static @Nullable String string(final JsonObject json, final String field) {
        final JsonElement element = json.get(field);
        return element instanceof final JsonPrimitive primitive && primitive.isString() ? primitive.getAsString() : null;
    }

    private static @Nullable Integer integer(final JsonObject json, final String field) {
        final Long value = number(json, field);
        return value == null || value < Integer.MIN_VALUE || value > Integer.MAX_VALUE ? null : (int) (long) value;
    }

    private static @Nullable Long number(final JsonObject json, final String field) {
        final JsonElement element = json.get(field);
        if (!(element instanceof final JsonPrimitive primitive) || !primitive.isNumber()) {
            return null;
        }
        try {
            return new BigDecimal(primitive.getAsString()).longValueExact();
        } catch (final ArithmeticException | NumberFormatException e) {
            return null;
        }
    }

    private static Decoded reject(final Problem problem, final String detail) {
        return new Decoded.Rejected(problem, detail, -1);
    }

    private static String shorten(final @Nullable String text) {
        if (text == null) {
            return "";
        }
        return text.length() > 32 ? text.substring(0, 32) + "…" : text;
    }

    private static final class Invalid extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Invalid(final String message) {
            super(message, null, false, false);
        }
    }

    private static final class UnknownType extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UnknownType(final String type) {
            super(type, null, false, false);
        }
    }
}
