# oNetwork

o-net's own network plugin for the **Velocity** proxy: one plugin built from modules. Version 1.0.0 has the
core and two modules: **join** (where players land) and **fallback** (no disconnect screen when a server
restarts or crashes).

- [Overview](#overview)
- [Installation](#installation)
- [How it works](#how-it-works)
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

Each module can be turned on, off and reloaded while the proxy runs. If a module fails, the proxy still lets
players in with Velocity's own behaviour; a module never locks anyone out.

## Installation

**Requirements**

- Velocity **4.4.1** (what the o-net Velocity egg installs), Java **25**
- Backends: Paper or Folia **26.3** (any version works for oNetwork itself; the kick messages it recognizes
  are configurable)
- A permissions plugin on the proxy (LuckPerms) to grant the staff permissions; without one only the console
  can use `/network`
- No other dependencies. Nothing connects anywhere except Velocity's own pings to its backend servers.

**Steps**

1. Put `oNetwork-1.0.0.jar` into Velocity's `plugins/` folder (on o-net: through `plugins/velocity.lock.yml` in
   onet-infra).
2. Start the proxy. oNetwork creates `plugins/onetwork/` with `config.yml`, `lang/en.yml`, `lang/de.yml` and
   `modules/join/config.yml`, `modules/fallback/config.yml`.
3. Check the console line `Startup checks: … 0 failed` and run `/network status`.
4. The defaults are o-net's setup (`m4u` then `lobby`, fallback to `lobby`). For another network, change the
   server names in the module configs and run `/network reload`.

The jar is self-contained: SnakeYAML is shaded and relocated (`de.drhadrian.oNetwork.libs.snakeyaml`);
Adventure, MiniMessage, Brigadier, Guice and SLF4J come from Velocity.

## How it works

### Where players land (module `join`)

When a player has logged in, Velocity fires `PlayerChooseInitialServerEvent` with the server it picked from
its own `try` list and forced hosts. The join module changes that pick (the same event and method every
hub plugin uses):

1. If the player connected with a hostname listed under `forced-hosts`, its targets are tried first.
2. Then `targets`, in order. A target can be used when Velocity knows the server, the player has its
   `permission` (if set), and the last ping didn't find the server down or full (unless the target has
   `when-unavailable: true`). A server that hasn't been pinged yet counts as usable.
3. Then `last-resort`, unless the last ping found it down.
4. If nothing can be used, the module leaves Velocity's pick alone.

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

Chains skip servers the last ping found down and never try a server twice for one move; a fallback that
refuses the player too continues the same move with the next one. The chat message (and a title, on by
default) is shown once the player has arrived on the fallback server, in their client language.

Moves are kept in memory and offered to other modules as `FallbackService` (who was moved, from where, why,
when). The planned `return` module will use it to send players back once their server is up again.

**Compared to Velocity alone:** Velocity itself doesn't look at the kick's reason: depending on its `try`
list, a kicked player is sent to another server or disconnected, so a banned player can end up in the
lobby and a crash can end in a disconnect screen. oNetwork uses the same event, but decides by the reason.

## Modules

| Id | What it does | Default | Needs | Permissions | Commands | Config |
|---|---|---|---|---|---|---|
| `join` | Where players land when they connect | on | – | `onetwork.join.status` | `/network join status` | `modules/join/config.yml`: `targets`, `last-resort`, `forced-hosts` |
| `fallback` | Moves players to a fallback server when their server stops or crashes | on | – | `onetwork.fallback.status`, `onetwork.fallback.test` | `/network fallback status`, `/network fallback test <player>` | `modules/fallback/config.yml`: `chains`, `default-chain`, `restart-reasons`, `crash-reasons`, `lost-connection-is-crash`, `title`, `display-names` |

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
| `onetwork.join.status` | `/network join status` |
| `onetwork.fallback.status` | `/network fallback status` |
| `onetwork.fallback.test` | `/network fallback test <player>` |
| `onetwork.command.*` | All `onetwork.command.…` permissions |
| `onetwork.admin.*` | All `onetwork.admin.…` permissions |
| `onetwork.join.*` | Everything of the join module |
| `onetwork.fallback.*` | Everything of the fallback module |
| `onetwork.*` | Everything |

Join targets can name their own permissions (`permission:` in `modules/join/config.yml`), e.g.
`onetwork.join.target.staff`; those are whatever the admin writes there.

**Recommended (LuckPerms on the proxy):** players get nothing. Staff (moderators): `onetwork.command.*`,
`onetwork.join.status`, `onetwork.fallback.status`. Admins: `onetwork.*`.

## Configuration

Every file has comments for each key and a `config-version`. Settings added by an update are filled in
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
| `modules.<id>.enabled` | `true` | `true` / `false` | Whether the module is on (also changed by `/network module enable|disable`) |

### `modules/join/config.yml`

| Key | Default | Effect |
|---|---|---|
| `targets` | `m4u`, then `lobby` | Ordered list; each entry: `server` (velocity.toml name), `permission` (`""` = everyone), `when-unavailable` (`true` = use it even when down or full) |
| `last-resort` | `lobby` | Used when no target can be used, unless it is down (`""` = none) |
| `forced-hosts` | none | `hostname:` followed by a target list (same format as `targets`), tried before `targets`. Hostnames match without port, ignoring case. While the module is on, these replace velocity.toml's `[forced-hosts]` |

### `modules/fallback/config.yml`

| Key | Default | Effect |
|---|---|---|
| `chains.<server>` | `m4u: [lobby]` | Where that server's players go, in order |
| `default-chain` | `[lobby]` | For servers without their own chain |
| `restart-reasons` | `multiplayer.disconnect.server_shutdown`, `Server closed`, `Server is restarting` | Kick messages that mean a planned stop/restart: each entry is looked for in the kick's text and translation keys, ignoring case; MiniMessage tags in entries are ignored |
| `crash-reasons` | `velocity.error.internal-server-connection-error`, `disconnect.timeout`, `Timed out` | Kick messages that mean a lost connection |
| `lost-connection-is-crash` | `true` | A kick without any message (connection broke or couldn't be opened) counts as a crash |
| `title.enabled` | `true` | Also show a title when a player is moved |
| `title.fade-in` / `stay` / `fade-out` | `250ms` / `3s` / `750ms` | Title timing (0–10s / 0.5–30s / 0–10s) |
| `display-names.<server>` | `m4u: M4U`, `lobby: Lobby` | The names players see in messages (1–32 characters); others show their velocity.toml name |

## Messages & languages

All player-facing text is in `plugins/onetwork/lang/en.yml` and `de.yml` (MiniMessage). Players see their
client language (German client → `de`, everything else → `en`); the console gets English plain text. Add a
language by adding a file with the full key set (e.g. `fr.yml`). Keys missing after an update are added
automatically; a value that doesn't parse or uses an unknown tag is replaced by the default and reported.

Tags in every message: `<prefix>` (`Network » `) and the palette `<primary> <separator> <hl> <success> <error>
<warn> <muted>`. Each message also has its own values, listed here for the ones admins usually change:

| Key | Values |
|---|---|
| `onetwork.fallback.moved-restart`, `moved-crash`, `moved-unavailable` | `<server>` (display name of the server they left), `<target>` (display name of the fallback) |
| `onetwork.fallback.title-restart`, `title-crash`, `title-unavailable` | `<server>` |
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

## Network setup

oNetwork expects:

- Velocity's `[servers]` to contain every server named in the module configs (o-net: `m4u`, `lobby`). A
  missing one is a warning in `status` and is skipped; nothing crashes.
- `failover-on-unexpected-server-disconnect = true` (the o-net egg's default, `FAILOVER`): then a crash or a
  broken connection reaches the fallback module as a kick without a message. With it off, Velocity
  disconnects such players itself and the fallback module can't help.
- Velocity's `try` list stays as it is: it is used whenever the join module finds nothing usable, is off,
  or fails.
- `ONET_ENV` / `-Donet.env` (set by the egg) is only shown in `status` in 1.0.0.
- Velocity pings the servers in the background through its normal ping (`server-pings`); no extra ports.
- Maintenance (kennytv) and Simple Voice Chat run alongside; oNetwork doesn't touch their events.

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

## Upgrading

1.0.0 is the first release.

## For developers

**Build:** `./gradlew build` (Java 25). The plugin jar is `plugin/build/libs/oNetwork-<version>.jar`. CI builds
append the commit (`1.0.0+abc1234`), shown by `/network version`.

**Projects:** `api` (what modules see), `core` (module system, `/network`, config, lang, health, pings),
`module-join`, `module-fallback`, `plugin` (the `@Plugin` entry point and the shaded jar). Modules depend only
on `api`.

**Writing a module:** implement `Module` (`info()`, `enable(ModuleContext)`, `disable(ModuleContext)`,
`healthChecks()`, `freeFormConfigSections()`), put its default config at
`src/main/resources/onetwork/modules/<id>/config.yml`, its messages under `onetwork.<id>.*` in both lang files,
its permissions in its own `Permissions` class and this README, and add it to the list in `ONetworkPlugin`.
Register everything through the context (`listen`, `runLater`, `repeat`, `command`, `services().provide`,
`servers().watch`): the core removes all of it when the module stops or fails.

**Services:** `FallbackService` (version 1, in `api`): `movedAway(uuid)`, `movedAway()`, `kicksHandled()`.
Consumers declare the dependency on `fallback` or handle `Optional.empty()`.

**Storage:** none in 1.0.0; `ModuleContext#storage()` is always empty and the main config has no storage
block. The API's `StorageService`/`StorageType` show the shape the `return` module will get.

**Tests:** `./gradlew test`: unit tests for every decision (join routing, kick classification, fallback
chains, configs, lang), module-system tests (order, cycles, missing dependencies, rollback, cleanup, runtime
control), concurrency tests, and the standard `LangFilesTest`, `PermissionsTest`, `ConfigDefaultsTest`,
`DescriptorTest`. Shared fakes are in `core/src/testFixtures`.

**CI:** `.github/workflows/build.yml` builds, tests, runs the integration test (Velocity 4.4.1, two Paper 26.3
backends, a mineflayer client) and pushes the results to the `ci-results` branch (`ci/<run>/summary.txt`,
`build.log`, JUnit XML, integration logs; API sources jars in `api/`).
