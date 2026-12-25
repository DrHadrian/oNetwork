# oNetwork bridge protocol

The plugin-message protocol between **oNetwork** (Velocity proxy) and **oNetworkBridge** (every Paper/Folia
backend). This file is identical in both repositories (`DrHadrian/oNetwork` is the source); a change is
made here first, with a new protocol version if old peers can't read it, and then copied.

**Protocol version: 2** (20 Dec 2026). Channel: **`onetwork:bridge`**. Version 1 was never released; v2
replaces it completely (peers drop v1 messages).

What changed from v1: countdowns have an `action` (`restart` or `stop`) and are named `countdown-…`;
proxy → backend requests carry the target `server`, a timestamp and an HMAC signature with the network's
shared secret; `hello` says whether the bridge acts on requests; the bridge answers a refused request with
`request-rejected`; at the end of a countdown the proxy asked for, **the proxy** restarts or stops the
server through Pelican, not the bridge.

## 1. Transport

- One message = one plugin message on `onetwork:bridge`: a **UTF-8 JSON object**, at most **4096 bytes**.
- Every message has `"v"` (the protocol version, an integer) and `"type"` (a string). Fields not listed
  here are ignored, so a newer peer may add optional fields without a new version. Field order doesn't
  matter.
- A message with another `"v"` is dropped and logged once per server and version. A message that isn't
  valid JSON, is bigger than 4096 bytes, has an unknown `"type"` or a field out of range is dropped and
  counted; the proxy shows the counts in `/network status`.
- Plugin messages travel through a **player's connection**. A backend can only send while at least one
  player is on it, and the proxy can only reach a backend that has a player on it. Section 6 says what
  each side does when a message can't be sent.

## 2. Who can send what (security)

**Guarantee of the proxy (oNetwork 1.1 and later):** oNetwork registers `onetwork:bridge` with Velocity's
channel registrar when it starts, and handles every message on it:

- A message on `onetwork:bridge` that comes **from a player's client is dropped**: it never reaches any
  backend. It is logged at most once per player per minute.
- A message that comes **from a backend** is read by the proxy and **never forwarded to the player**.
- Which server a backend message is about comes **only from the connection it arrived on** (Velocity's
  `ServerConnection` of a server registered in `velocity.toml`), never from the message. A compromised
  backend can only affect its own server's state.
- Per server at most **30 messages per 10 seconds** are read; more are dropped and counted.

**Requests are signed (section 5).** Backend → proxy messages are not signed (the proxy knows where they
come from). Proxy → backend **requests** (`countdown-request`, `cancel-request`) are signed with the
network's shared secret, name the server they are for, and carry a timestamp and a unique id. A bridge acts
on a request only when all four checks pass, so a request can't come from a player (without oNetwork on
the proxy, Velocity would forward a player's message), can't be replayed, and an M4U request can't work on
the lobby.

**The shared secret** is one secret for the whole network (Adrian's decision, 20 Dec 2026). Known risk: a
secret leaked from any server lets someone sign requests for every server. A request can still only start
or cancel a countdown; it never runs a command. The secret is at least 32 characters; on the proxy it is
the environment variable `ONETWORK_BRIDGE_SECRET`, on a backend a hidden Pelican variable. Neither side
ever logs or shows it, nor a signature.

`states` (proxy → backend) is **not signed**: it is for display only, and a bridge never decides anything
from it.

## 3. Common fields

| Field | Type | Rules |
|---|---|---|
| `v` | integer | `2` |
| `type` | string | one of the types below |
| `id` | string | 1–36 characters `A–Z a–z 0–9 -`. For a countdown: the countdown's id. Whoever starts a countdown makes the id (the bridge for a countdown started on the server, the proxy for `countdown-request`); a countdown started from a `countdown-request` keeps the request's id |
| `action` | string | `restart` or `stop`: what happens at the end of the countdown, and what players read ("restarts in …" / "stops in …") |
| `seconds` | integer | time left until the countdown ends, counted from when the message is sent: **1 to 86400** (24 h) |
| `reason` | string | optional, 1–64 characters, plain text (never parsed as MiniMessage), e.g. `daily-restart` |
| `server` | string | a Velocity server name from `velocity.toml`, 1–64 characters |
| `ts` | integer | Unix time in seconds (UTC) when the proxy sent the request |
| `sig` | string | the request's signature, section 5 |

"Characters" are Unicode code points. `id`, `reason` and `server` never contain control characters
(U+0000–U+001F, U+007F–U+009F); a message with one is invalid.

## 4. Backend → proxy

### `hello`
Sent when the first player joins after the server started (and may be sent again later).

| Field | Rules |
|---|---|
| `bridge` | the bridge's version, 1–32 characters |
| `server` | optional: the bridge's configured server name (its `server-name`), 1–64 characters. Absent or `""` when not set |
| `requests` | boolean: `true` when this bridge acts on signed requests, that is it has a secret **and** a `server-name`. A bridge without either never acts on requests |
| `why` | when `requests` is `false`: `no-secret`, `no-server-name` or `no-secret-no-server-name` |

The proxy compares a non-empty `server` with the name of the connection it came on; a mismatch is a
warning in `/network status`, never used for anything. With `requests: false`, `/network restart` and
`/network stop` for that server tell staff why the countdown can't start (and that `/network start`, which
doesn't use the bridge, still works).

```json
{"v":2,"type":"hello","bridge":"1.0.0","server":"m4u","requests":true}
{"v":2,"type":"hello","bridge":"1.0.0","server":"m4u","requests":false,"why":"no-secret"}
```

### `countdown-scheduled`
A countdown started or is still running. Sending it again with the **same `id`** updates the time left
(for example when a player joins mid-countdown); a new `id` replaces the old countdown.

| Field | Rules |
|---|---|
| `id`, `action`, `seconds` | required |
| `reason` | optional |

```json
{"v":2,"type":"countdown-scheduled","id":"r-7f3a","action":"restart","seconds":120,"reason":"update"}
```

### `countdown-cancelled`
The countdown with this `id` was cancelled. A cancel for an id that isn't the active countdown changes
nothing.

```json
{"v":2,"type":"countdown-cancelled","id":"r-7f3a"}
```

### `countdown-ended`
The countdown with this `id` reached zero.

```json
{"v":2,"type":"countdown-ended","id":"r-7f3a"}
```

### `stopping`
The server starts a clean stop now (console `stop`, a Pelican stop or restart, the end of a countdown the
bridge started itself). `id` is optional: the countdown that led to it.

```json
{"v":2,"type":"stopping"}
```

### `request-rejected`
The bridge refused a `countdown-request` or `cancel-request`. Sent only when it can be (a player is on
the server); the proxy treats a missing answer like an unreachable server.

| Field | Rules |
|---|---|
| `id` | the refused request's `id` (copied as received; 1–36 characters, or `""` when the request had no valid id) |
| `why` | `disabled` (no secret or no server-name), `server` (the request is for another server), `expired` (`ts` more than 30 s off), `replay` (id already seen), `signature` (wrong `sig`), `invalid` (a field missing or out of range), `unknown-countdown` (a cancel for a countdown that isn't running) |

```json
{"v":2,"type":"request-rejected","id":"r-7f3a","why":"expired"}
```

### `subscribe-states`
The server wants the proxy's `states` messages (a lobby plugin that shows server states). Valid until the
server is seen going down; send it again after a restart.

```json
{"v":2,"type":"subscribe-states"}
```

## 5. Proxy → backend

### Signing

Every request (`countdown-request`, `cancel-request`) carries `server`, `id`, `ts` and `sig`.

**Canonical string:** these ten parts joined with a line feed (`\n`, U+000A), with no line feed at the end:

```
onetwork-bridge
<v>
<type>
<server>
<id>
<countdown>
<action>
<seconds>
<reason>
<ts>
```

- `onetwork-bridge` is the literal text.
- Numbers (`v`, `seconds`, `ts`) in decimal ASCII digits, no sign, no leading zeros, no spaces.
- Strings are the JSON values **after decoding** (`"f\u00fcr"` and `"für"` sign the same), taken as they
  are: no trimming, no case change, no Unicode normalization.
- A field the message doesn't have (because its type has no such field, or an optional one is absent) is
  the empty string: `cancel-request` has empty `action`, `seconds` and `reason`; a `countdown-request`
  without `reason` has an empty `reason`; `countdown-request` has an empty `countdown`.
- The canonical string is encoded as **UTF-8**.

Fields can't contain line feeds (section 3), so the string is unambiguous.

**Signature:** `sig` = **base64url without padding** (RFC 4648 §5, `A–Z a–z 0–9 - _`, 43 characters) of
**HMAC-SHA256**(key = the secret's UTF-8 bytes, message = the canonical string's UTF-8 bytes). Both sides
take the secret exactly as configured, after removing leading and trailing whitespace.

**The bridge's checks**, in this order; the first that fails decides the `why` of `request-rejected`:

1. `disabled`: the bridge has no secret or no `server-name`.
2. `invalid`: a required field is missing or out of range (section 3), or `sig` isn't 43 base64url
   characters.
3. `server`: `server` isn't exactly the bridge's `server-name` (case-sensitive).
4. `expired`: `ts` is more than **30 seconds** before or after the bridge's clock.
5. `signature`: the signature doesn't match. Compute the expected `sig` text and compare it with the
   received `sig` **as text** (their ASCII bytes), in **constant time** (e.g. `MessageDigest.isEqual`).
   Don't decode the received `sig` and compare bytes: the last of the 43 characters carries two unused
   bits, so a lenient decoder reads `…KacKe8` and `…KacKe9` as the same signature (vector 24).
6. `replay`: a request with this `id` was already accepted. The bridge keeps the ids of accepted requests
   for at least **120 seconds** (longer than the 30 s window both ways), so a repeat within the window is
   always caught. Only requests that passed checks 1–5 are remembered, so nobody can block an id by
   sending junk.

Hosts run in UTC with NTP (onet-infra), so 30 s is a wide margin.

### `countdown-request`
Staff ran `/network restart` or `/network stop`. The bridge starts a countdown with this `id`, `action`,
`seconds` and `reason` and answers with `countdown-scheduled` (same `id`). A running countdown is replaced,
as with a new id from any source.

| Field | Rules |
|---|---|
| `server`, `id`, `action`, `seconds`, `ts`, `sig` | required |
| `reason` | optional |

At zero the bridge sends `countdown-ended` and **does not stop the server itself**: the proxy calls
Pelican's power `restart` or `stop` for it (section 6). If the server is still running 120 s after the end,
the bridge logs a warning and does nothing else.

```json
{"v":2,"type":"countdown-request","server":"m4u","id":"r-7f3a","action":"restart","seconds":120,"reason":"update","ts":1766200000,"sig":"A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8"}
```

### `cancel-request`
Staff ran `/network restart cancel` or `/network stop cancel`. `id` is the request's own id (unique, like
every request's); `countdown` is the id of the countdown to cancel (1–36 characters, as `id`). The bridge
cancels that countdown and answers with `countdown-cancelled`, or with `request-rejected`
(`unknown-countdown`) if it isn't running.

| Field | Rules |
|---|---|
| `server`, `id`, `countdown`, `ts`, `sig` | required |

```json
{"v":2,"type":"cancel-request","server":"m4u","id":"c-19d2","countdown":"r-7f3a","ts":1766200005,"sig":"HiyF1vRoIr93a6ix_s3GFsf2RTCruaGxqYjP579FFrg"}
```

### `states`
Sent only to servers that sent `subscribe-states`: the state of every group, at most once per second
per server, and only while a player is on that server. At most 32 groups; `eta` is `null` when unknown.
States: `ONLINE`, `STARTING`, `RESTARTING`, `STOPPING`, `CRASHED`, `MAINTENANCE`, `OFFLINE`, `UNKNOWN`.
Times are Unix seconds. Not signed: for display only.

```json
{"v":2,"type":"states","at":1766150400,"groups":[
  {"name":"smp","display":"M4U","role":"game","state":"RESTARTING","eta":1766150460,"online":0,"max":150},
  {"name":"lobby","display":"Lobby","role":"hub","state":"ONLINE","eta":null,"online":12,"max":100}]}
```

## 6. Who does what at the end, and when a message can't be sent

**Countdowns the proxy asked for** (`countdown-request`): the proxy moves the players away before the end
(oNetwork's early move) and, at the end, calls Pelican's client API for that server:
`POST /api/client/servers/<uuid>/power` with `{"signal":"restart"}` or `{"signal":"stop"}`, **once per
countdown id**. "The end" is whichever comes first: `countdown-ended` with that id, or the ETA from the
last `countdown-scheduled` for it (the early move often leaves nobody on the server to carry
`countdown-ended`). A countdown cancelled on either side, or replaced by another id, never leads to a
Pelican call.

**Countdowns the bridge started itself** (staff on the server, a Pelican schedule): the proxy shows them
and moves players, but never calls Pelican for them. What happens at their end is the bridge's business
(as in v1: it stops the server, or waits for the Pelican schedule).

**Start** (`/network start`): Pelican only (`{"signal":"start"}`); the bridge isn't involved.

**When a message can't be sent** (nobody is on the server):

- `countdown-request`: with nobody to warn, the proxy calls Pelican right away (restart or stop) and
  tells staff that the countdown time was not used. Any other countdown the proxy started for that server
  is over at that moment and is never called for.
- `cancel-request`: the proxy marks the countdown cancelled anyway and never calls Pelican for it. If the
  bridge later sends `countdown-scheduled` for an id the proxy cancelled, the proxy sends a new
  `cancel-request` for it.
- A bridge must **refuse a local cancel** (a command on the server) of a countdown the proxy asked for
  while it can't send `countdown-cancelled` (nobody online), and tell whoever tried to use
  `/network restart|stop cancel` instead; otherwise the proxy would still call Pelican at the end.

## 7. Test vectors

Both repositories test their codecs and the bridge's checks against these. Each line is one message as
sent (UTF-8).

**Test secret:** `o-net-test-secret-0123456789abcdef` (34 characters, for tests only). For vectors 20–28 the
bridge has `server-name: m4u` and its clock reads **1766200000**.

Messages:

| # | Message | Valid |
|---|---|---|
| 1 | `{"v":2,"type":"hello","bridge":"1.0.0","server":"m4u","requests":true}` | yes |
| 2 | `{"v":2,"type":"hello","bridge":"1.0.0","requests":false,"why":"no-server-name"}` | yes (no server name, so no requests) |
| 3 | `{"v":2,"type":"countdown-scheduled","id":"daily-2026-12-19","action":"restart","seconds":300,"reason":"daily-restart"}` | yes |
| 4 | `{"v":2,"type":"countdown-scheduled","id":"a","action":"stop","seconds":1}` | yes (no reason) |
| 5 | `{"v":2,"type":"countdown-cancelled","id":"daily-2026-12-19"}` | yes |
| 6 | `{"v":2,"type":"countdown-ended","id":"daily-2026-12-19"}` | yes |
| 7 | `{"v":2,"type":"stopping"}` | yes |
| 8 | `{"v":2,"type":"subscribe-states"}` | yes |
| 9 | `{"v":2,"type":"request-rejected","id":"r-7f3a","why":"expired"}` | yes |
| 10 | `{"v":1,"type":"hello","bridge":"1.0.0","server":"m4u"}` | no: unknown version |
| 11 | `{"v":2,"type":"countdown-scheduled","id":"x","action":"restart","seconds":0}` | no: seconds out of range |
| 12 | `{"v":2,"type":"countdown-scheduled","id":"x","action":"restart","seconds":86401}` | no: seconds out of range |
| 13 | `{"v":2,"type":"countdown-scheduled","id":"has space","action":"restart","seconds":5}` | no: bad id |
| 14 | `{"v":2,"type":"countdown-scheduled","id":"x","action":"reboot","seconds":5}` | no: bad action |
| 15 | `{"v":2,"type":"launch-rockets"}` | no: unknown type |
| 16 | `{"v":2,"type":"hello","bridge":"1.0.0"}` | no: `requests` missing |
| 17 | `not json` | no: not JSON |
| 18 | any message longer than 4096 bytes | no: too big |
| 19 | `{"v":2,"type":"countdown-scheduled","id":"x","action":"restart","seconds":5,"reason":"<red>boom"}` | yes: the reason is plain text and is shown as `<red>boom` |

Signed requests (secret, `server-name` and clock as above):

| # | Message | Bridge's answer |
|---|---|---|
| 20 | `{"v":2,"type":"countdown-request","server":"m4u","id":"r-7f3a","action":"restart","seconds":120,"reason":"update","ts":1766200000,"sig":"A2LeQhOKKBjKPmq4SvYih57yx2aHaofKd6oy4KacKe8"}` | accepted: countdown `r-7f3a`, restart in 120 s |
| 21 | `{"v":2,"type":"countdown-request","server":"m4u","id":"r-7f3b","action":"stop","seconds":300,"reason":"Wartung für Update","ts":1766200000,"sig":"lhd-_h0XsGnBSE_D5YlLXnRCtEK8jlgCEm3xR-8MJPo"}` | accepted (non-ASCII reason, signed as UTF-8) |
| 22 | `{"v":2,"type":"countdown-request","server":"m4u","id":"r-7f3c","action":"restart","seconds":60,"ts":1766200000,"sig":"zCQYkgIFNfwoLeerWDcsjZSmaxFU4ihHQVRw8xtRTlE"}` | accepted (no reason: empty in the canonical string) |
| 23 | `{"v":2,"type":"cancel-request","server":"m4u","id":"c-19d2","countdown":"r-7f3a","ts":1766200005,"sig":"HiyF1vRoIr93a6ix_s3GFsf2RTCruaGxqYjP579FFrg"}` | accepted after #20: cancels `r-7f3a` |
| 24 | #20 with the last character of `sig` changed to `9` (`…KacKe9`) | rejected: `signature` |
| 25 | #20 with `"seconds":10` and the same `sig` | rejected: `signature` |
| 26 | `{"v":2,"type":"countdown-request","server":"m4u","id":"r-old1","action":"restart","seconds":120,"reason":"update","ts":1766199960,"sig":"0nRjQfkc0GxykOyicqWbrXYZTgWinej7YsJp0r1SUxA"}` | rejected: `expired` (40 s old; the signature is right) |
| 27 | `{"v":2,"type":"countdown-request","server":"lobby","id":"r-7f3d","action":"restart","seconds":120,"reason":"update","ts":1766200000,"sig":"5uiZgVO29hu4k9U03DnnVa8ob4bNEHF84DQFw3OOsTI"}` | rejected: `server` (signed correctly, for the lobby) |
| 28 | #20 sent a second time | rejected: `replay` |

The canonical strings of #20 and #23, with `\n` for the line feeds:

```
onetwork-bridge\n2\ncountdown-request\nm4u\nr-7f3a\n\nrestart\n120\nupdate\n1766200000
onetwork-bridge\n2\ncancel-request\nm4u\nc-19d2\nr-7f3a\n\n\n\n1766200005
```
