# oNetwork

o-net's own network plugin for the **Velocity** proxy: one plugin built from modules. Version 1.1.0 has the
core (groups, server states, the bridge to the backends, Pelican, transfers in waves) and two modules:
**join** (where players land) and **fallback** (no disconnect screen when a server restarts or crashes,
players moved before an announced restart and offered a way back).

- [Overview](#overview)
- [Installation](#installation)
- [How it works](#how-it-works)
- [Server states](#server-states)
- [The bridge](#the-bridge)
- [Pelican](#pelican)
- [Modules](#modules)
- [Commands](#commands)
- [Permissions](#permissions)
- [Configuration](#configuration)
- [Messages & languages](#messages--languages)
- [Status & troubleshooting](#status--troubleshooting)
- [Network setup](#network-setup)
- [Threads](#threads)
- [Decisions](#decisions)
- [Upgrading](#upgrading)
- [For developers](#for-developers)

## Overview

Players connect to Velocity, which sends them to a backend server (on o-net: **M4U**, the SMP on Folia,
or the **lobby** on Paper). oNetwork takes over two decisions Velocity otherwise makes with its fixed
settings:

- **join**: the first server a player lands on: an ordered list of targets with optional permissions,
  skipping servers that are down or full, plus forced hosts (a hostname → its own targets).
- **fallback**: when a server stops, restarts or crashes, its players are moved to a fallback server (the
  lobby) with a short message, instead of being disconnected. Bans, anticheat and staff kicks are never
  redirected.

Since 1.1 the core also knows **groups** (servers that belong together, e.g. `m4u`), works out each server's
**state** (online, starting, restarting with an ETA, stopping, maintenance, crashed, offline) from pings,
the bridge plugin on the backends and optionally Pelican, and **moves players in waves** (`/network send`,
early moves before an announced restart, returns).

Each module can be turned on, off and reloaded while the proxy runs. If a module fails, the proxy still lets
players in with Velocity's own behaviour; a module never locks anyone out.

## Installation

**Requirements**

- Velocity **4.4.1** (what the o-net Velocity egg installs), Java **25**
- Backends: Paper or Folia **26.3** (any version works for oNetwork itself; the kick messages it recognizes
  are configurable)
- A permissions plugin on the proxy (LuckPerms) to grant the staff permissions; without one only the console
  can use `/network`
- No other dependencies. Nothing connects anywhere except Velocity's own pings to its backend servers and,
  only when `pelican.enabled` is on, the Pelican panel URL from `config.yml`.
- Optional: oNetworkBridge on the backends (restart countdowns, server states in their scoreboards);
  without it everything still works from pings and kick texts.

**Steps**

1. Put `oNetwork-1.1.0.jar` into Velocity's `plugins/` folder (on o-net: through `plugins/velocity.lock.yml` in
   onet-infra).
2. Start the proxy. oNetwork creates `plugins/onetwork/` with `config.yml`, `lang/en.yml`, `lang/de.yml` and
   `modules/join/config.yml`, `modules/fallback/config.yml`.
3. Check the console line `Startup checks: … 0 failed` and run `/network status`.
4. The defaults are o-net's setup (`m4u` then `lobby`, fallback to `lobby`). Define your groups in
   `config.yml` (`groups`), for another network change the names in the module configs, and run
   `/network reload`.

The jar is self-contained: SnakeYAML is shaded and relocated (`de.drhadrian.oNetwork.libs.snakeyaml`);
Adventure, MiniMessage, Brigadier, Guice and SLF4J come from Velocity.

## How it works

### Where players land (module `join`)

When a player has logged in, Velocity fires `PlayerChooseInitialServerEvent` with the server it picked from
its own `try` list and forced hosts. The join module changes that pick (the same event and method every
hub plugin uses):

1. If the player connected with a hostname listed under `forced-hosts`, its targets are tried first.
2. Then `targets`, in order. A target is a group or a server. A server of it can be used when the player has
   the target's `permission` (if set), the server's [state](#server-states) is online (a server not checked
   yet counts as usable), it isn't full, it takes the player's Minecraft version (the group's `versions`)
   and no gate (a later queue or maintenance module) refuses (unless the target has
   `when-unavailable: true`). Of a group's usable servers the emptiest wins.
3. Then `last-resort`, unless it is known to be down.
4. If nothing can be used, the module leaves Velocity's pick alone. Only when every server it looked at
   was skipped because of the player's version does the player get a screen naming the versions the
   network takes (*"This network needs Minecraft 26.1-26.3."*).

The decision never waits: servers are pinged in the background (`server-pings` in `config.yml`). If the
chosen server refuses the connection after all, the fallback module handles it like any other failed
connection.

### Never a disconnect screen on a restart or crash (module `fallback`)

When a backend disconnects a player, Velocity fires `KickedFromServerEvent` and waits for it; this is also
how Velocity reports a connection that broke or couldn't be opened (with the egg's
`failover-on-unexpected-server-disconnect = true`). The fallback module sets the event's result:

| Situation | Result |
|---|---|
| The kick message matches `restart-reasons` (Paper/Folia stop, `/restart`) | Moved to the next fallback of the server's chain, message *"M4U is restarting. You're in the Lobby for now."* |
| It matches `crash-reasons`, or the connection broke or couldn't be opened (no message) | Moved, message *"Lost connection to M4U. You're in the Lobby for now."* |
| The player's very first connection failed that way | Moved, message *"M4U isn't available right now. You're in the Lobby for now."* |
| Any other kick (ban, anticheat, whitelist, staff `/kick`) | Disconnected with that server's own message, never moved |
| The player was switching servers and the target refused them | Left to Velocity (they stay where they are and see why) |
| No fallback of the chain is up | Disconnected with a clear screen: *"Network / M4U is not available right now. / Please try again in a few minutes."* |

Chains name groups or servers. They skip servers that aren't online (or not checked yet), that don't take
the player's version or that a gate refuses, and never try a server twice for one move; a fallback that
refuses the player too continues the same move with the next one. The chat message (and a title, on by
default) is shown once the player has arrived on the fallback server, in their client language.

A crash during an announced countdown is told to players as a restart (*"M4U is restarting"*), while staff
see `CRASHED` "during an announced restart" in `/network servers`, `/network status` and the log.

**Before an announced restart** (a countdown from oNetworkBridge), players are moved early, in waves of
`transfers.players-per-second`: the move starts `early-move.lead` (10 s) before the countdown ends, or
earlier when the waves need longer (players ÷ rate + 5 s). If the countdown is cancelled, the move stops;
players already moved stay. A player the server kicks while still waiting in a wave is taken out of the
wave and moved by the kick path, once.

**The way back:** when the server is online again, players moved away from it get a chat message with a
**[Return]** button (`/network fallback return`), valid for `return.valid-for` (10 min). It needs the
permission `onetwork.fallback.return` (give it to players). If the restart took longer than
`server-states.restart-timeout`, no way back is offered. While players are away, the action bar shows their
server's state (*"M4U is restarting · 1m 20s"*).

Moves are kept in memory and offered to other modules as `FallbackService` (who was moved, from where, why,
when).

**Compared to Velocity alone:** Velocity itself doesn't look at the kick's reason: depending on its `try`
list, a kicked player is sent to another server or disconnected, so a banned player can end up in the
lobby and a crash can end in a disconnect screen. oNetwork uses the same event, but decides by the reason.

## Server states

Each server's state comes from several sources; the core applies these rules in order (plan review C1):

1. A registered **state source** (the later maintenance module) wins over everything.
2. An **announced restart** (bridge `countdown-scheduled` with `action: restart`) is `RESTARTING` with an ETA
   (an announced **stop** is `STOPPING` with an ETA, then `OFFLINE` once down, with no restart timeout). Pings don't end it
   until the server was *seen down* (a lost connection, a crash or restart kick, bridge `stopping`, Pelican
   stopping/offline, a failed ping as below, or the countdown end); the first successful ping after that is
   `ONLINE`. **Failed pings before the countdown's end** count as down only after 3 in a row, and only while
   no player is connected to that server through the proxy; a good ping starts the count again. So one slow
   ping on a lagging server doesn't end the countdown (and doesn't stop the early move or the Pelican call at
   the end). During a countdown, a failed ping with players connected, and a new countdown, start the count
   again. After the end, and with no countdown, one failed ping counts as before. A ping only
   counts when it finished more than the ping timeout after the down (10 s after a bare countdown end,
   since the server may still be shutting down). If nothing went down by the ETA + `restart-grace` (2 min),
   the countdown is dropped with the warning "announced restart didn't happen". If the server stays down
   longer than `restart-timeout` (10 min), it is `OFFLINE` with a warning and the way back is dropped.
   `countdown-cancelled` goes back to the ping state; a late cancel for an older countdown id changes nothing.
3. A **crash during a countdown**: `CRASHED` "during an announced restart" for staff, the restart message for
   players.
4. A **clean stop** (bridge `stopping`, Pelican stopping): `STOPPING`, then `OFFLINE` once down, until a
   ping succeeds (`ONLINE`) or Pelican says starting (`STARTING`).
5. **Incidents**: a lost connection or a crash kick text is `CRASHED`; a restart kick text (no bridge) is a
   restart without ETA. `CRASHED` becomes `STARTING` (Pelican) or `ONLINE` (a ping).
6. **Pelican running with failing pings** is `STARTING`. Pelican offline while pings succeed: the pings
   win, with the warning "Pelican mapping looks wrong".
7. **Pings alone**: `ONLINE`, `OFFLINE` or `UNKNOWN` (not checked yet).
8. A **group** has the best state of its servers (ONLINE > STARTING > RESTARTING > STOPPING > MAINTENANCE >
   CRASHED > OFFLINE > UNKNOWN) and the earliest ETA; a state source can set a state on the whole group.

`/network servers` shows every group and server with its state, ETA, note, the source that decided it and
recent warnings; state changes are logged (`Server m4u is now restarting, back in about 60 s.`).

**Groups and versions** (`groups` in `config.yml`): `versions: auto` takes only the exact version the server
reports in its ping. A server running **ViaVersion** reports its own version, so such a group needs an
explicit list (`versions: [26.1-26.3]`). A server that hasn't been pinged yet takes every version. Every
server in no group is a group of its own with its name; a group may only share its name with a server if
that server is its only member (anything else is a config problem and the group is skipped).

## The bridge

The plugin channel `onetwork:bridge` connects the proxy with oNetworkBridge on the backends; the protocol is
in [PROTOCOL.md](PROTOCOL.md). The proxy registers the channel and handles every message on it: a message
sent by a **player** is dropped (logged at most once per player per minute) and never reaches a backend; a
message from a **backend** is identified only by the connection it came on (the `server` in `hello` is just
a check), limited to 30 per 10 s per server and 4096 bytes, and never forwarded to the player. Bad,
oversized and unknown-version messages are counted per server in `/network status` (Bridge).

Subscribed backends get the group states at most once per second.

## Starting, restarting and stopping servers

Staff can start, restart and stop servers from in game (decided 20 Dec 2026). Every action is logged with
who did it.

- **`/network start <server|group>`**: Pelican's power `start` for each server. The bridge isn't involved.
- **`/network restart <server|group> <time> [reason]`** and **`/network stop <server|group> <time> [reason]`**
  (time like `90`, `30s`, `5m`, 1 s to 24 h): oNetwork sends each server's bridge a **signed**
  `countdown-request`. The bridge runs the countdown on the server (players read "restarts in …" or
  "stops in …"), oNetwork moves the players away before the end (early move), and **at zero oNetwork calls
  Pelican's power `restart` or `stop`** for that server, once. The end is `countdown-ended` or the ETA,
  whichever comes first (after the early move there is usually nobody left on the server to carry the
  message).
- **`/network restart cancel <server|group>`** / **`/network stop cancel …`**: a signed `cancel-request`;
  Pelican is never called for a cancelled countdown. If nobody is on the server, the countdown is cancelled
  on the proxy, and the bridge is told again when it next speaks.
- **Nobody on the server** (plugin messages need a player, and there is nobody to warn): restart or stop
  goes to Pelican right away and staff are told the time was ignored (decided 20 Dec 2026).
- Staff get one line per server: request sent, countdown started, refused by the bridge (and why), no
  answer within 10 s, Pelican accepted or refused. A server that isn't in `pelican.servers`, a bridge that
  said in `hello` it doesn't take requests, or a proxy without the secret is refused before anything is sent.

**Signing:** requests to the bridge are HMAC-SHA256-signed with **one shared secret for the whole network**
(Adrian's choice; known risk: a secret leaked from any server lets someone sign requests for every server).
Each request names its server, carries a timestamp and a unique id; the bridge refuses a request for another
server, one more than 30 s old or new, a repeated id or a wrong signature (PROTOCOL.md §5). On the proxy the
secret is the environment variable **`ONETWORK_BRIDGE_SECRET`** (at least 32 characters; never logged or
shown); on each backend a hidden Pelican variable for the bridge. Without it, `/network status` warns and
restart/stop are refused; start and everything else work.

## Pelican

Optional and **off by default** (`pelican` in `config.yml`); needed for `/network start|restart|stop`.
oNetwork asks `GET <panel-url>/api/client/servers/<uuid>/resources` for each mapped server every
`poll-interval` and reads `current_state` (running, starting, stopping, offline); power actions are
`POST <panel-url>/api/client/servers/<uuid>/power` with `start`, `stop` or `restart` (never `kill`). Servers
are mapped by their **full UUID** (the route binds `{server:uuid}`). Only the panel URL's host is contacted, over
https (http only for localhost); redirects are not followed.

- **Key:** a *client* API key of a **separate panel account** that is a **subuser** of each game server
  with only **`control.start`, `control.stop` and `control.restart`** (Pelican 1.0 `SubuserPermission`;
  decided 20 Dec 2026, replacing `allocation.read`). Reading the state needs no extra permission: the
  resources endpoint only needs access to the server. Note that Pelican's `kill` signal also falls under
  `control.stop`; oNetwork never sends it. Put the key in the proxy's environment as
  `ONETWORK_PELICAN_API_KEY` (egg variable); it is never written to a file, logged or shown.
- **Request limit:** Pelican allows `APP_API_CLIENT_RATELIMIT` = 256 requests per minute per key by default.
  At 5 s that is at most 21 servers; `/network status` shows the requests per minute, and oNetwork warns
  above three quarters of the limit. An HTTP 429 pauses all requests for its `Retry-After` (or a doubling
  pause up to 5 min). Requests run on their own two threads with timeouts and never hold up anything else.
- **Behind Cloudflare:** the panel's WAF or bot protection may block requests from the proxy. Add a WAF
  skip rule for the proxy's address on `/api/client/*`, and test it on staging (see below).
- **Status** shows each server's last Pelican state and last error.

**To check on staging (not testable in CI):** that the subuser with only the three `control.*` permissions
can call the resources and power endpoints (and whether Pelican 1.0 adds console viewing like Pterodactyl's
`websocket.connect`), and that the requests pass Cloudflare.

## Modules

| Id | What it does | Default | Needs | Permissions | Commands | Config |
|---|---|---|---|---|---|---|
| `join` | Where players land when they connect | on | – | `onetwork.join.status` | `/network servers` | Every group and server: state, ETA, players, versions, which source decided, warnings | `onetwork.admin.servers` |
| `/network send player <player> <target>` | Moves a player to a group or server | `onetwork.admin.send.player` |
| `/network send server <server> <target>` | Moves everyone on a server, in waves | `onetwork.admin.send.server` |
| `/network send group <group> <target>` | Moves everyone in a group, in waves | `onetwork.admin.send.group` |
| `/network send all <target>` | Moves everyone on the network, in waves | `onetwork.admin.send.all` |
| `/network send status` | Running transfers: moved, failed, skipped, left | any `onetwork.admin.send.…` |
| `/network send cancel <id>` | Stops a transfer; players not moved yet stay where they are | any `onetwork.admin.send.…` |
| `/network start <server\|group>` | Starts the server(s) through Pelican | `onetwork.admin.start` |
| `/network restart <server\|group> <time> [reason]` | Countdown on the server(s) through the bridge, players moved, then Pelican restarts them; nobody on a server: Pelican now | `onetwork.admin.restart` |
| `/network restart cancel <server\|group>` | Cancels the restart countdown; Pelican isn't called | `onetwork.admin.restart` |
| `/network stop <server\|group> <time> [reason]` | The same with a stop (no way back is offered) | `onetwork.admin.stop` |
| `/network stop cancel <server\|group>` | Cancels the stop countdown | `onetwork.admin.stop` |
| `/network join status` | `modules/join/config.yml`: `targets`, `last-resort`, `forced-hosts` |
| `fallback` | Moves players to a fallback server when their server stops or crashes, early before an announced restart, and offers the way back | on | – | `onetwork.fallback.status`, `onetwork.fallback.test`, `onetwork.fallback.return` | `/network fallback status`, `/network fallback test <player>`, `/network fallback return` | `modules/fallback/config.yml`: `chains`, `default-chain`, `restart-reasons`, `crash-reasons`, `lost-connection-is-crash`, `title`, `early-move`, `return`, `action-bar` |

Every module has its own folder (`plugins/onetwork/modules/<id>/`) and config file, its own permissions
(`onetwork.<id>.*`), commands (`/network <id> …`), messages (`onetwork.<id>.*` in the lang files) and health
checks (its block in `/network status`). Whether a module is on is set in the main `config.yml`
(`modules.<id>.enabled`) or with `/network module enable|disable <id>`, which saves it there.

## Commands

All commands work from the console. `/network` without arguments is the same as `/network help`.

| Command | What it does | Permission |
|---|---|---|
| `/network help` | Lists the commands you can use (click one to insert it) | `onetwork.command.help` |
| `/network info` | What the plugin does, version and author | `onetwork.command.info` |
| `/network version` | Plugin and proxy version | `onetwork.admin.version` |
| `/network reload` | Reads `config.yml` and the lang files again and restarts every module with its config | `onetwork.admin.reload` |
| `/network status` | Health of the core and every module | `onetwork.admin.status` |
| `/network module list` | Modules, their state, version and dependencies | `onetwork.admin.module` |
| `/network module enable <module>` | Turns a module on (and saves it in `config.yml`) | `onetwork.admin.module` |
| `/network module disable <module>` | Turns a module off (refused while another enabled module needs it) | `onetwork.admin.module` |
| `/network module reload <module>` | Reloads one module and its config (modules that need it restart too) | `onetwork.admin.module` |
| `/network join status` | Join targets and their state, last resort, forced hosts, where the next player goes | `onetwork.join.status` |
| `/network fallback status` | Fallback chains with server states, players moved away right now, kicks handled | `onetwork.fallback.status` |
| `/network fallback return` | Back to the server you were moved away from, while the offer is valid (players click it in chat) | `onetwork.fallback.return` |
| `/network fallback test <player>` | Moves the player to their server's fallback as if it restarted (they get the restart message). If no fallback is up, only staff is told; the player is never disconnected | `onetwork.fallback.test` |

A module's commands appear and disappear with it. Players already online see a new command in tab completion
after their next server switch (Velocity sends the command list then).

## Permissions

Velocity has no permission defaults: **every permission is false unless granted**, also for operators.
Wildcards are resolved by LuckPerms.

| Permission | Allows |
|---|---|
| `onetwork.command.help` | `/network help` (and `/network` alone) |
| `onetwork.command.info` | `/network info` |
| `onetwork.admin.version` | `/network version` |
| `onetwork.admin.reload` | `/network reload` |
| `onetwork.admin.status` | `/network status` |
| `onetwork.admin.module` | `/network module list|enable|disable|reload` |
| `onetwork.admin.servers` | `/network servers` |
| `onetwork.admin.send.player` | `/network send player …` (and `send status`, `send cancel`) |
| `onetwork.admin.send.server` | `/network send server …` |
| `onetwork.admin.send.group` | `/network send group …` |
| `onetwork.admin.send.all` | `/network send all …` |
| `onetwork.admin.send.*` | Every kind of `/network send` |
| `onetwork.admin.start` | `/network start …` |
| `onetwork.admin.restart` | `/network restart …` |
| `onetwork.admin.stop` | `/network stop …` |
| `onetwork.join.status` | `/network join status` |
| `onetwork.fallback.return` | `/network fallback return`, and the [Return] offer (**give this to players**) |
| `onetwork.fallback.status` | `/network fallback status` |
| `onetwork.fallback.test` | `/network fallback test <player>` |
| `onetwork.command.*` | All `onetwork.command.…` permissions |
| `onetwork.admin.*` | All `onetwork.admin.…` permissions |
| `onetwork.join.*` | Everything of the join module |
| `onetwork.fallback.*` | Everything of the fallback module |
| `onetwork.*` | Everything |

Join targets can name their own permissions (`permission:` in `modules/join/config.yml`), e.g.
`onetwork.join.target.staff`; those are whatever the admin writes there.

**Recommended (LuckPerms on the proxy):** players get `onetwork.fallback.return`. Staff (moderators):
`onetwork.command.*`, `onetwork.admin.servers`, `onetwork.join.status`, `onetwork.fallback.status`. Admins:
`onetwork.*`.

## Configuration

Every file has comments for each key and a `config-version` (2 since 1.1). Settings added by an update are filled in
automatically, keeping your values and comments. An invalid value is reported in the console (key, bad
value, the value used instead) and in `/network status`; the plugin keeps running with the default.
Durations are written as `500ms`, `5s`, `2m`, `1h` (a plain number means seconds).

### `config.yml`

| Key | Default | Allowed | Effect |
|---|---|---|---|
| `prefix-name` | `Network` | 1–32 characters | Name in the chat prefix `Network »` and the title line of the disconnect screen |
| `default-locale` | `en` | `en`, `de`, `de_DE`, … | Language for players whose client language isn't known yet |
| `server-pings.interval` | `5s` | 1s–5m | How often the servers the modules use are pinged |
| `server-pings.timeout` | `2500ms` | 100ms–30s | A server that doesn't answer in time counts as down |
| `groups.<name>` | none (every server is its own group) | name: lowercase letters, digits, `-`, `_` (≤ 32) | `role` (`hub`, `game`, `event`; default `game`), `display-name` (1–32, what players see), `servers` (velocity.toml names), `versions` (`auto` or a list of versions and ranges like `[26.1-26.3]`) |
| `server-states.restart-grace` | `2m` | 30s–1h | An announced restart where nothing went down by its end + this is dropped |
| `server-states.restart-timeout` | `10m` | 1m–6h | A restarting server down longer than this is offline; no way back is offered |
| `pelican.enabled` | `false` | `true` / `false` | Read power states from Pelican (needs `ONETWORK_PELICAN_API_KEY`) |
| `pelican.panel-url` | `""` | `https://…` (http only for localhost) | The panel; the only host contacted |
| `pelican.poll-interval` | `5s` | 2s–5m | How often each mapped server is asked |
| `pelican.timeout` | `5s` | 1s–30s | Connect and request timeout |
| `pelican.servers.<server>` | none | the panel's full server UUID | Which Pelican server a velocity.toml server is |
| `transfers.players-per-second` | `20` | 1–500 | Players per wave (one wave per second) |
| `transfers.adaptive` | `true` | `true` / `false` | Halve the rate when a wave has a failed connect, grow back by a quarter after good waves, never below 1 |
| `motd.state-line` | `true` | `true` / `false` | Second server-list line for a game group that isn't online (*"M4U is restarting (about 2 min)"*); off by itself while kennytv's Maintenance is installed |
| `modules.<id>.enabled` | `true` | `true` / `false` | Whether the module is on (also changed by `/network module enable|disable`) |

### `modules/join/config.yml`

| Key | Default | Effect |
|---|---|---|
| `targets` | `m4u`, then `lobby` | Ordered list; each entry: `target` (group or server name), `permission` (`""` = everyone), `when-unavailable` (`true` = use it even when down or full) |
| `last-resort` | `lobby` | A group or server used when no target can be used, unless it is down (`""` = none) |
| `forced-hosts` | none | `hostname:` followed by a target list (same format as `targets`), tried before `targets`. Hostnames match without port, ignoring case. While the module is on, these replace velocity.toml's `[forced-hosts]` |

### `modules/fallback/config.yml`

| Key | Default | Effect |
|---|---|---|
| `chains.<group>` | `m4u: [lobby]` | Where that group's players go, in order (groups or servers) |
| `default-chain` | `[lobby]` | For groups without their own chain |
| `restart-reasons` | `multiplayer.disconnect.server_shutdown`, `Server closed`, `Server is restarting` | Kick messages that mean a planned stop/restart: each entry is looked for in the kick's text and translation keys, ignoring case; MiniMessage tags in entries are ignored |
| `crash-reasons` | `velocity.error.internal-server-connection-error`, `disconnect.timeout`, `Timed out` | Kick messages that mean a lost connection |
| `lost-connection-is-crash` | `true` | A kick without any message (connection broke or couldn't be opened) counts as a crash |
| `title.enabled` | `true` | Also show a title when a player is moved |
| `title.fade-in` / `stay` / `fade-out` | `250ms` / `3s` / `750ms` | Title timing (0–10s / 0.5–30s / 0–10s) |
| `early-move.enabled` / `lead` | `true` / `10s` | Move players before an announced restart ends (1s–5m before, or earlier when the waves need longer) |
| `return.enabled` / `valid-for` | `true` / `10m` | Offer moved players a way back when their server is online again (1m–6h) |
| `action-bar` | `true` | Show players who are away their server's state in the action bar |

The names players see come from the groups' `display-name` in `config.yml` (1.0's `display-names` is gone).

## Messages & languages

All player-facing text is in `plugins/onetwork/lang/en.yml` and `de.yml` (MiniMessage). Players see their
client language (German client → `de`, everything else → `en`); the console gets English plain text. Add a
language by adding a file with the full key set (e.g. `fr.yml`). Keys missing after an update are added
automatically; a value that doesn't parse or uses an unknown tag is replaced by the default and reported.

Tags in every message: `<prefix>` (`Network » `) and the palette `<primary> <separator> <hl> <success> <error>
<warn> <muted>`. Each message also has its own values, listed here for the ones admins usually change:

| Key | Values |
|---|---|
| `onetwork.fallback.moved-restart`, `moved-stop`, `moved-crash`, `moved-unavailable` | `<server>` (display name of the server they left), `<target>` (display name of the fallback) |
| `onetwork.fallback.title-restart`, `title-stop`, `title-crash`, `title-unavailable` | `<server>` |
| `onetwork.fallback.subtitle` | `<target>` |
| `onetwork.fallback.disconnect` (disconnect screen) | `<network>` (prefix name), `<server>` |

The bundled wording says "in the Lobby" / "in der Lobby" (decided for o-net); if your fallback server has
another kind of name, adjust these lines.

## Status & troubleshooting

`/network status` shows the core, then one block per module, then `OK · Warnings · Failed`. The same checks
run (without pings) at startup and after `/network reload`; warnings and failures are logged.

| Line | Warning / failure means | Fix |
|---|---|---|
| Version | Not a Velocity 4.4.x | Tested with 4.4.x only; check the plugin works, then tell the developers |
| Config | Invalid values in `config.yml` (the first one is shown, all are in the console) | Fix the value, `/network reload` |
| Language files | Keys were added or invalid values replaced | Look at the console lines; edit the lang file |
| Modules | A dependency cycle between modules | A development error; report it |
| Environment | `ONET_ENV` is neither `production` nor `staging` | Fix the egg variable |
| *module* `failed` | The module threw while starting; everything it registered was removed | The reason is shown and the stack trace is in the console; fix and `/network module enable <id>` |
| *module* `waiting` | A module it needs is off or failed | Enable that module first |
| Config (in a module block) | Invalid values in the module's config | Fix, `/network module reload <id>` |
| join · Servers / fallback · Servers | A server named in the config isn't in velocity.toml `[servers]` | Fix the name or add the server |
| join · Reachable | No target answered the last ping | Check the backends |
| fallback · Fallback servers | A fallback server is down: players of a crashing server may be disconnected | Start the lobby |
| fallback · Kicks handled | Always OK; how many kicks were handled and how many players are away right now | – |
| Groups | Always OK; groups and how many come from `config.yml` | – |
| Server states | A server has a state warning (restart didn't happen, took too long, Pelican mapping looks wrong) | See `/network servers` |
| Bridge | A backend's bridge calls itself by another name, or messages were dropped (counts per reason) | Check the bridge's config and version; player messages are expected noise |
| Pelican | Off, or: no key / URL / mapping (failed), a server's last request failed, paused after HTTP 429 | Set `ONETWORK_PELICAN_API_KEY`, check the mapping and the subuser permission, raise the poll interval |

## Network setup

oNetwork expects:

- Velocity's `[servers]` to contain every server named in the module configs (o-net: `m4u`, `lobby`). A
  missing one is a warning in `status` and is skipped; nothing crashes.
- `failover-on-unexpected-server-disconnect = true` (the o-net egg's default, `FAILOVER`): then a crash or a
  broken connection reaches the fallback module as a kick without a message. With it off, Velocity
  disconnects such players itself and the fallback module can't help.
- Velocity's `try` list stays as it is: it is used whenever the join module finds nothing usable, is off,
  or fails.
- `ONET_ENV` / `-Donet.env` (set by the egg) is only shown in `status`.
- `ONETWORK_PELICAN_API_KEY` in the proxy's environment when Pelican is on.
- `ONETWORK_BRIDGE_SECRET` in the proxy's environment (and the same secret as a hidden variable for each
  bridge) for `/network restart|stop`.
- Velocity pings the servers in the background through its normal ping (`server-pings`); no extra ports.
- Maintenance (kennytv) and Simple Voice Chat run alongside; oNetwork doesn't touch their events. While
  kennytv's Maintenance is installed, oNetwork adds no MOTD line (oNetwork's own maintenance module will
  replace it later).

## Threads

Velocity has no main thread: events, commands and scheduled tasks run on different threads at the same time.

- **Login-path handlers never wait.** `PlayerChooseInitialServerEvent` and `KickedFromServerEvent` read only
  in-memory state (settings, last ping results, the fallback tracker) and return at once.
- **Server pings** run on Velocity's network threads; the results go into a `ConcurrentHashMap` that every
  thread reads.
- **Module state** a handler reads is one immutable snapshot in a `volatile` field, replaced as a whole on
  enable and cleared on disable; the fallback tracker uses `ConcurrentHashMap`s and an `AtomicLong`.
- **Lifecycle changes** (enable, disable, reload, `/network reload`) are serialized by the module registry;
  reading module states is safe from any thread.
- **Server states** are kept per server under that server's own lock; listeners are called after the lock
  is released. A one-second core task runs the time-based rules, a transfer wave and the states push.
- **Transfers** pick players under the transfer's lock and connect them outside it; connects finish on
  Velocity's threads. Each player is moved at most once.
- **Pelican** requests run on the client's own two threads (`sendAsync`), never awaited by a handler.
- **Every task and listener has an owner** (the core or a module) and is removed when the owner stops.

## Decisions

Answered by Adrian on 2026-12-18 before the build:

- **Remember a player's last server:** not in 1.0.0; later, with the `return` module and the lobby project.
- **Forced hosts:** in 1.0.0 (`forced-hosts` in the join config).
- **Crash vs. planned restart:** different messages ("is restarting" / "Lost connection to").
- **Wording:** draft A (short and calm), as in the lang files; title on by default.
- **Package:** the same as the other o-plugins: `de.drhadrian.oNetwork`.
- **Modules on by default:** both `join` and `fallback`.
- **CI integration test:** mineflayer as a Minecraft 26.1 client, with ViaVersion/ViaBackwards only on the
  two throw-away CI backends (mineflayer doesn't support 26.3 yet; the tested flows are proxy logic).

Made while building (for the audit):

- A module reload is always disable + enable by the core (the skill's `Module#reload` default is not part of
  the interface), so tracked registrations can never be registered twice.
- A player's very first connection that fails gets its own message ("isn't available right now").
- Kicks are classified on the kick's text **and** its translation keys, because Paper sends
  `multiplayer.disconnect.server_shutdown` as a key.

Answered by Adrian on 2026-12-19 for 1.1:

- ~~Restarts are started by a Pelican schedule or the panel~~ and ~~Pelican permission `allocation.read`~~:
  replaced on 20 Dec, see below.
- **Waves:** configurable, adaptive and on by default (20 per second).
- **Early move lead** 10 s, **return** valid 10 min, both configurable.
- **`/network servers`:** staff only.
- **Protocol:** compact JSON.
- **Maintenance:** oNetwork's own module after 1.1 replaces kennytv's; until then no MOTD line while it runs.
- **No config migration from 1.0** (config-version 2).
- **A crash during an announced countdown:** players see the restart message, staff see `CRASHED` "during an
  announced restart".

Answered by Adrian on 2026-12-20 (before 1.1 and oNetworkBridge 1.0 are released):

- **Power actions from in game** go through Pelican's client API from oNetwork: a separate panel account,
  subuser on each game server with only `control.start`, `control.stop`, `control.restart`; the key stays
  in the proxy's environment.
- **Commands:** `/network start <server|group>`, `/network restart|stop <server|group> <time> [reason]`,
  cancel as before; one permission per action; every action logged with who did it.
- **restart/stop:** signed request → the bridge's countdown → players moved → `countdown-ended` → Pelican
  restart/stop. Cancel never calls Pelican. start: Pelican only.
- **One shared secret** for the whole network (known risk: one leak signs for all servers).
- **Nobody on the server:** Pelican right away.

Made while building 1.1 (for the audit):

- `/network send` uses words instead of `server:<name>` (`send player|server|group|all …`), because
  Brigadier's words can't contain `:`.
- A ping only ends a restart, stop or crash when it finished more than the ping timeout after the server
  went down; after a bare countdown end, 10 s (the server may still answer while shutting down).
- Every server in no group is a group of its own, so modules and the bridge can always work with groups.
- `versions: auto` shows the version name from Velocity's table ("26.3"), not the server software.
- A state source's setting on a group name sets the group's state, on a server name the server's.
- The bridge listener runs last (`Short.MIN_VALUE`), so no other plugin can forward a bridge message again.
- Pelican servers are mapped by full UUID only (the client API's route binds `{server:uuid}`; a short id
  isn't guaranteed to resolve).
- The end of a proxy countdown is `countdown-ended` **or** the ETA, whichever comes first, since the early
  move usually leaves nobody to carry `countdown-ended`.
- A countdown request carries its own countdown id; a cancel request has its own id and names the countdown,
  so the bridge's replay check never blocks a cancel.
- Signatures are compared as text, not decoded (base64url's last character has two unused bits).
- A crash during an announced **stop** is `CRASHED` "during an announced stop" for staff; players read the
  stop message.
- The integration test uses a test-only bridge plugin (`.github/integration/bridge/`), not oNetworkBridge.

## Upgrading

**There is no upgrade path from 1.0.** The config layout changed (`config-version: 2`: groups, `target:`
instead of `server:` in the join targets, chains on groups, no `display-names`). oNetwork doesn't migrate
old files: it reports a 1.0 file in the console and `/network status` and keeps using what still fits. To
upgrade, move `plugins/onetwork/config.yml` and `modules/*/config.yml` away, start the proxy to get the new
defaults, and copy your settings over. The lang files fill in new keys by themselves.

## For developers

**Build:** `./gradlew build` (Java 25). The plugin jar is `plugin/build/libs/oNetwork-<version>.jar`. CI builds
append the commit (`1.0.0+abc1234`), shown by `/network version`.

**Projects:** `api` (what modules see), `core` (module system, `/network`, config, lang, health, pings,
groups, server states, bridge, Pelican, transfers, MOTD),
`module-join`, `module-fallback`, `plugin` (the `@Plugin` entry point and the shaded jar). Modules depend only
on `api`.

**Writing a module:** implement `Module` (`info()`, `enable(ModuleContext)`, `disable(ModuleContext)`,
`healthChecks()`, `freeFormConfigSections()`), put its default config at
`src/main/resources/onetwork/modules/<id>/config.yml`, its messages under `onetwork.<id>.*` in both lang files,
its permissions in its own `Permissions` class and this README, and add it to the list in `ONetworkPlugin`.
Register everything through the context (`listen`, `runLater`, `repeat`, `command`, `services().provide`,
`servers().watch`, `network().onStateChange|onKick|registerStateSource|addMotdProvider`,
`transfers().move|addGate|onTransfer`): the core removes all of it, and cancels the module's transfers,
when the module stops or fails.

**Hooks for later modules (C6):** `Network#registerStateSource(name, priority)` (maintenance),
`TransferService#addGate` (allow / deny with a reason / send elsewhere / wait: queue, maintenance),
`Network#addMotdProvider`, events `onStateChange`, `onKick`, `onTransfer`, and returns going through
`TransferService` with cause `RETURN` (the queue's hook).

**Services:** `FallbackService` (version 1, in `api`): `movedAway(uuid)`, `movedAway()`, `kicksHandled()`.
Consumers declare the dependency on `fallback` or handle `Optional.empty()`.

**Storage:** none in 1.0.0; `ModuleContext#storage()` is always empty and the main config has no storage
block. The API's `StorageService`/`StorageType` show the shape the `return` module will get.

**Tests:** `./gradlew test`: unit tests for every decision (join routing, kick classification, fallback
chains, configs, lang, the state rules, the protocol vectors, the bridge, Pelican against a fake panel,
transfers and waves), module-system tests (order, cycles, missing dependencies, rollback, cleanup, runtime
control), concurrency tests, and the standard `LangFilesTest`, `PermissionsTest`, `ConfigDefaultsTest`,
`DescriptorTest`. Shared fakes are in `core/src/testFixtures`.

**CI:** `.github/workflows/build.yml` builds, tests, runs the integration test (Velocity 4.4.1, two Paper 26.3
backends, a test bridge plugin on m4u, mineflayer clients: B1 fake message, states push, `send all`, an
announced restart with early moves and m4u restarting) and pushes the results to the `ci-results` branch (`ci/<run>/summary.txt`,
`build.log`, JUnit XML, integration logs; API sources jars in `api/`).
