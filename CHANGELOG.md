# Changelog

## 1.1.0 (unreleased)

Velocity 4.4.1, Java 25. Backends: Paper / Folia 26.3. **No upgrade path from 1.0** (config-version 2; see the
README).

### Added

- Groups (`groups` in `config.yml`): role, display name, servers, Minecraft versions (`auto` or explicit
  ranges); every other server is a group of its own.
- Server states from pings, the bridge, Pelican, the connection and kick texts, with the rules of the plan
  review (announced restarts with ETA, crash during a countdown, clean stops, timeouts, state sources;
  during a countdown, failed pings count as down only after 3 in a row with nobody connected);
  `/network servers`; state changes logged; warnings in `/network status`.
- The bridge channel `onetwork:bridge` (protocol v1, `PROTOCOL.md`): player messages dropped, backend
  messages identified by their connection, size, version and rate limits, counted in status; states push to
  subscribed backends; `/network restart <group> <seconds> [reason]` and `/network restart cancel <group>`.
- Pelican client (off by default): power states from the client API, key only from
  `ONETWORK_PELICAN_API_KEY`, asynchronous with timeouts, 429 back-off.
- Transfers in waves with an adaptive rate: `/network send player|server|group|all`, `send status`,
  `send cancel`; gates, state sources, MOTD providers and events for later modules.
- `/network start <server|group>` (Pelican), `/network restart|stop <server|group> <time> [reason]` and
  `… cancel`: a signed countdown request to the bridge (protocol v2, one shared secret in
  `ONETWORK_BRIDGE_SECRET`), players moved early, then Pelican's power restart or stop at the end; nobody on
  the server: Pelican right away. A countdown is over (staff are told) once its server was really seen
  down before the end or another power action was sent for it; a late answer from the bridge still arms it;
  a failed ping between the request and the bridge's first answer doesn't end it (F9); a request the bridge
  hasn't answered yet isn't replaced by the answer to an older one or by an update of a running countdown (F10);
  `restart cancel` only cancels a restart, `stop cancel` only a stop. Permissions `onetwork.admin.start|restart|stop`; every action logged with
  who did it.
- Server-list line for game groups that aren't online (off while kennytv's Maintenance is installed).
- join: targets are groups or servers; version checks with a version screen; gates.
- fallback: chains on groups; early moves before an announced restart; the way back with a [Return] button
  (`/network fallback return`, `onetwork.fallback.return`); action bar while away; a crash during a
  countdown is told as a restart.

### Changed
- **Chat colours: the o-net raspberry palette** (decided 24 Dec 2026), the same as the o-net website's dark mode: `<primary>` #F2798F, `<hl>` #EAEBEF (white), `<success>` #74D3B3, `<error>` #FFA474, `<warn>` #F2C14E, `<muted>` #909298, base text #BABDC6; `<separator>` stays #555555. Shared class `Palette` changed; the new shared `PaletteColoursTest` checks it against a copy of the website's `colours.json` (`src/test/resources/kit/`). Language files are unchanged.

- join `targets` entries use `target:` instead of `server:`; fallback `display-names` removed (names come from
  the groups).
- Bridge protocol v2 (PROTOCOL.md): countdowns with an action, signed requests, `request-rejected`; v1 is gone.
- `pelican.servers` takes full UUIDs only.

## 1.0.0 (unreleased)

Velocity 4.4.1, Java 25. Backends: Paper / Folia 26.3.

### Added

- Core: module system (dependency order, cycle detection, rollback of a failing module, runtime
  enable/disable/reload, typed services), `/network help|info|version|reload|status` and
  `/network module list|enable|disable|reload`, `config.yml`, per-module configs, en/de lang files,
  health checks, background server pings, `ONET_ENV` in status.
- Module `join`: ordered join targets with permissions, skipping servers that are down or full, last
  resort, forced hosts; `/network join status`.
- Module `fallback`: players of a server that stops, restarts or crashes are moved to a fallback server
  with a message and title; real kicks are passed through; clear disconnect screen when no fallback is up;
  `FallbackService`; `/network fallback status` and `/network fallback test <player>`.
