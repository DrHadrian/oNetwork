# oNetwork bridge protocol

The plugin-message protocol between **oNetwork** (Velocity proxy) and **oNetworkBridge** (every Paper/Folia
backend). This file is identical in both repositories (`DrHadrian/oNetwork` is the source); a change is
made here first, with a new protocol version if old peers can't read it, and then copied.

**Protocol version: 1.** Channel: **`onetwork:bridge`**.

## 1. Transport

- One message = one plugin message on `onetwork:bridge`: a **UTF-8 JSON object**, at most **4096 bytes**.
- Every message has `"v"` (the protocol version, an integer) and `"type"` (a string). Fields not listed
  here are ignored, so a newer peer may add optional fields without a new version.
- A message with another `"v"` is dropped and logged once per server and version. A message that isn't
  valid JSON, is bigger than 4096 bytes, has an unknown `"type"` or a field out of range is dropped and
  counted; the proxy shows the counts in `/network status`.
- Plugin messages travel through a **player's connection**. A backend can only send while at least one
  player is on it, and the proxy can only reach a backend that has a player on it. With nobody online,
  nothing is sent and nothing needs to be: an empty server has nobody to move, and pings and Pelican's
  API cover its state.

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

So a bridge can treat every `onetwork:bridge` message it receives as coming from the proxy, **as long as
oNetwork runs on the proxy**. Without oNetwork, Velocity forwards unregistered channels from clients to
backends, so a bridge must not act on proxy → backend requests while it has no sign that oNetwork is there
(for example: only after it has sent `hello` and the network is known to run oNetwork, or by a config
switch the admin sets; the bridge decides and documents how). A request can only ever start or cancel a
countdown; it never runs a command.

## 3. Common fields

| Field | Type | Rules |
|---|---|---|
| `v` | integer | `1` |
| `type` | string | one of the types below |
| `id` | string | countdown id: 1–36 characters `A–Z a–z 0–9 -`. Whoever starts a countdown makes the id (the bridge for `/bridge restart`, the proxy for `restart-request`); a countdown started from a `restart-request` keeps the request's id |
| `seconds` | integer | time left until the countdown ends, counted from when the message is sent: **1 to 86400** (24 h) |
| `reason` | string | optional, 1–64 characters, plain text (never parsed as MiniMessage), e.g. `daily-restart` |

## 4. Backend → proxy

### `hello`
Sent when the first player joins after the server started (and may be sent again later).

| Field | Rules |
|---|---|
| `bridge` | the bridge's version, 1–32 characters |
| `server` | the server name the bridge was configured with, 1–64 characters |

The proxy compares `server` with the name of the connection it came on; a mismatch is a warning in
`/network status`, never used for anything.

```json
{"v":1,"type":"hello","bridge":"1.0.0","server":"m4u"}
```

### `restart-scheduled`
A countdown started or is still running. Sending it again with the **same `id`** updates the time left
(for example when a player joins mid-countdown); a new `id` replaces the old countdown.

```json
{"v":1,"type":"restart-scheduled","id":"daily-2026-12-19","seconds":300,"reason":"daily-restart"}
```

### `restart-cancelled`
The countdown with this `id` was cancelled. A cancel for an id that isn't the active countdown changes
nothing.

```json
{"v":1,"type":"restart-cancelled","id":"daily-2026-12-19"}
```

### `countdown-ended`
The countdown with this `id` reached zero (the server stops now, or waits for its Pelican schedule to
restart it).

```json
{"v":1,"type":"countdown-ended","id":"daily-2026-12-19"}
```

### `stopping`
The server starts a clean stop now (console `stop`, a Pelican stop or restart, the end of a countdown).
`id` is optional: the countdown that led to it.

```json
{"v":1,"type":"stopping"}
```

### `subscribe-states`
The server wants the proxy's `states` messages (a lobby plugin that shows server states). Valid until the
server is seen going down; send it again after a restart.

```json
{"v":1,"type":"subscribe-states"}
```

## 5. Proxy → backend

### `restart-request`
Staff ran `/network restart`. The bridge starts a countdown with this `id`, `seconds` and `reason` and
answers with `restart-scheduled` (same `id`). Whatever restarts the server at the end (a Pelican schedule,
a Panel click) is not part of the protocol.

```json
{"v":1,"type":"restart-request","id":"r-7f3a","seconds":120,"reason":"update"}
```

### `cancel-request`
Staff ran `/network restart cancel`. The bridge cancels the countdown with this `id` and answers with
`restart-cancelled`; an unknown id changes nothing.

```json
{"v":1,"type":"cancel-request","id":"r-7f3a"}
```

### `states`
Sent only to servers that sent `subscribe-states`: the state of every group, at most once per second
per server, and only while a player is on that server. At most 32 groups; `eta` is `null` when unknown.
States: `ONLINE`, `STARTING`, `RESTARTING`, `STOPPING`, `CRASHED`, `MAINTENANCE`, `OFFLINE`, `UNKNOWN`.
Times are Unix seconds.

```json
{"v":1,"type":"states","at":1766150400,"groups":[
  {"name":"smp","display":"M4U","role":"game","state":"RESTARTING","eta":1766150460,"online":0,"max":150},
  {"name":"lobby","display":"Lobby","role":"hub","state":"ONLINE","eta":null,"online":12,"max":100}]}
```

## 6. Test vectors

Both repositories test their codecs against these. Each line is one message as sent (UTF-8):

| # | Message | Valid |
|---|---|---|
| 1 | `{"v":1,"type":"hello","bridge":"1.0.0","server":"m4u"}` | yes |
| 2 | `{"v":1,"type":"restart-scheduled","id":"daily-2026-12-19","seconds":300,"reason":"daily-restart"}` | yes |
| 3 | `{"v":1,"type":"restart-scheduled","id":"a","seconds":1}` | yes (no reason) |
| 4 | `{"v":1,"type":"restart-cancelled","id":"daily-2026-12-19"}` | yes |
| 5 | `{"v":1,"type":"countdown-ended","id":"daily-2026-12-19"}` | yes |
| 6 | `{"v":1,"type":"stopping"}` | yes |
| 7 | `{"v":1,"type":"subscribe-states"}` | yes |
| 8 | `{"v":1,"type":"restart-request","id":"r-7f3a","seconds":120,"reason":"update"}` | yes |
| 9 | `{"v":1,"type":"cancel-request","id":"r-7f3a"}` | yes |
| 10 | `{"v":2,"type":"hello","bridge":"9.0.0","server":"m4u"}` | no: unknown version |
| 11 | `{"v":1,"type":"restart-scheduled","id":"x","seconds":0}` | no: seconds out of range |
| 12 | `{"v":1,"type":"restart-scheduled","id":"x","seconds":86401}` | no: seconds out of range |
| 13 | `{"v":1,"type":"restart-scheduled","id":"has space","seconds":5}` | no: bad id |
| 14 | `{"v":1,"type":"launch-rockets"}` | no: unknown type |
| 15 | `{"v":1,"type":"hello"}` | no: missing fields |
| 16 | `not json` | no: not JSON |
| 17 | any message longer than 4096 bytes | no: too big |
| 18 | `{"v":1,"type":"restart-scheduled","id":"x","seconds":5,"reason":"<red>boom"}` | yes: the reason is plain text and is shown as `<red>boom` |
