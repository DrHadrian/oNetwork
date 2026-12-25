# oNetwork 1.1.0: manual test plan

_Written 2026-12-19 by the oNetwork build chat. Covers what CI can't: real 26.3 clients in English and
German, M4U on Folia with the real oNetworkBridge, a real crash during a countdown, Pelican behind Cloudflare,
the o-net egg with LuckPerms. The 1.0.0 plan (Project file `testing/onetwork-1.0.0-test-plan.md`) still
applies; steps 20 and 21 of it change as noted at the end._

**Jar:** the `oNetwork-jar` artifact of the PR #2 CI run (branch `onetwork-1.1.0`); `/network version` shows
`1.1.0+<sha>`.
**Setup:** staging as for 1.0.0, plus: oNetworkBridge on M4U (and the lobby, once it has one); fresh
`plugins/onetwork/` (no upgrade path from 1.0, see the README); in `config.yml` the groups

```yaml
groups:
  lobby: {role: hub, display-name: Lobby, servers: [lobby], versions: [26.1-26.4.1]}
  m4u: {role: game, display-name: M4U, servers: [m4u], versions: auto}
```

and Pelican on (`pelican.enabled: true`, the staging panel URL, `servers: {m4u: <uuid>, lobby: <uuid>}`, full
UUIDs), the egg variable `ONETWORK_PELICAN_API_KEY` set to a client key of a **separate panel account** that is
a subuser of both servers with only `control.start`, `control.stop`, `control.restart`, and
`ONETWORK_BRIDGE_SECRET` on the proxy with the same secret as the bridges' hidden variable. Player group: `onetwork.fallback.return`. Staff group: `onetwork.*`. Accounts **EN**,
**DE** (game languages) and a third account **X**.

CI already covers (integration test, Paper + test bridge + mineflayer 26.1 via ViaVersion): B1 fake message
dropped, the states push, `send all` in waves and back, a stop countdown cancelled (no Pelican call),
`/network restart` with early moves and one Pelican restart at the end (fake panel), `/network start`, plus
the 1.0 flows. These steps repeat them with real clients and add what CI can't see.

| # | Step | Expected |
|---|---|---|
| 1 | Start the proxy | `Startup checks: … 0 failed`; `/network status`: Groups 2 (2 from config.yml), Bridge OK, Pelican "2 servers · 24 requests per minute" OK |
| 2 | Staff: `/network servers` | M4U and Lobby with role, versions and state `online (n/max)`, source `ping`, version 26.3; no warnings |
| 3 | **Subuser check (staging only):** in the panel, look at what the subuser with the three `control.*` permissions can see; note whether Pelican added console viewing | Pelican status OK for both servers (state "running"); write down the subuser's extra permissions, if any |
| 4 | **Cloudflare check (staging only):** the panel behind Cloudflare as in production | Pelican status OK, no 403/challenge errors; if blocked: add the WAF skip rule for the proxy's IP on `/api/client/*` (README) |
| 5 | EN and DE join | Both on M4U; server list (MOTD) has no second line |
| 6 | Staff: `/network restart m4u 60s update` with EN and DE on M4U | "countdown requested", then "m4u's bridge started the countdown"; the bridge shows "restarts in …"; log `<staff> asked m4u to restart in 60 s (update)` and `Server m4u is now restarting, back in about 60 s.`; MOTD "M4U is restarting (about 1 min)" |
| 7 | Wait | About 10 s before the end, EN and DE are moved to the Lobby: EN "M4U is restarting. You're in the Lobby for now.", DE in German; action bar "M4U is restarting · …" while away |
| 8 | At zero | Staff: "Pelican is doing the restart"; log `Pelican: restart of m4u for <staff> … accepted`; exactly one restart in the panel's activity log; `/network servers`: restarting → starting → online; never "online" while the countdown ran; when online: EN and DE get "M4U is back. [Return] (for 10m)" |
| 9 | EN clicks **[Return]**; DE waits 10 min, then types `/network fallback return` | EN back on M4U; DE: "There is nothing to return to …" |
| 10 | `/network restart m4u 2m`, then after 20 s `/network restart cancel m4u` | Countdown cancelled on M4U; state back to online; nobody moved; **no** power action in the panel's activity log |
| 11 | **Crash during a countdown:** `/network restart m4u 2m`, then kill M4U in the panel after 30 s | Players in the Lobby with the **restart** message (not "lost connection"); staff: `/network servers` and the log show `crashed – during an announced restart`; no Pelican restart from oNetwork afterwards (check the activity log) |
| 11a | **Frozen server, middle of a countdown** (jar with F9; EN on M4U; for 11a to 11d wait half a minute after each restart before the next step, because the Panel's state can be 20 s old): `/network restart m4u 2m`; after about 60 s freeze M4U for about 8 s, on its node: `sudo docker pause <server uuid>; sleep 8; sudo docker unpause <server uuid>` | Staff don't get "went down before the countdown ended"; `/network servers` stays restarting; EN is moved about 10 s before the end; at the end Pelican restarts M4U exactly once (activity log) |
| 11b | **Frozen server, before the bridge answers** (jar with F9; EN on M4U, staff in the Lobby or on the proxy console): freeze first, `sudo docker pause <server uuid>; sleep 8; sudo docker unpause <server uuid>`, then send `/network restart m4u 60s` within 2 s. Once is enough | "m4u's bridge started the countdown" once M4U runs again, never "went down before the countdown ended"; EN is moved early; Pelican restarts M4U exactly once |
| 11c | **Normal countdown with several players** (at least three on M4U): `/network restart m4u 60s` | All of them are moved early; the countdown runs to its end; Pelican restarts M4U exactly once |
| 11d | **Restart sent twice before the bridge answers** (jar with F10; EN on M4U, staff in the Lobby or on the proxy console): freeze for 20 s, `sudo docker pause <server uuid>; sleep 20; sudo docker unpause <server uuid>`; send `/network restart m4u 60s` within 2 s, wait for "m4u's bridge didn't answer" (after about 10 s) and send it again at once, before M4U runs again | Once M4U runs again: the first countdown starts and is replaced by the second at once; EN is moved early; at the end of the second countdown Pelican restarts M4U exactly once (activity log) |
| 12 | Empty M4U: `/network restart m4u 60s` | "nobody is on it, so Pelican does the restart now (the time is ignored)"; M4U restarts |
| 12a | `/network stop m4u 30s` with EN on M4U, wait | Bridge "stops in …"; EN moved with "M4U is stopping"; Pelican stops M4U at zero; M4U stays offline; no [Return] offer when it is started again |
| 12b | `/network start m4u` | "asking Pelican to start it", then "m4u is starting"; log `<staff> starts m4u through Pelican.` |
| 12c | Player group: `/network start m4u`, `/network restart m4u 1m`, `/network stop m4u 1m` | Not available (permissions `onetwork.admin.start`, `.restart`, `.stop`) |
| 12d | Remove `ONETWORK_BRIDGE_SECRET` from the bridge on M4U, restart it, `/network restart m4u 1m` | "its bridge doesn't take requests (no-secret)"; nothing happens; `/network status` Bridge warns |
| 12e | Remove `ONETWORK_BRIDGE_SECRET` from the proxy, restart it | Startup warning; Bridge status warns; `/network restart` says the variable isn't set; `/network start` still works; the secret appears nowhere in logs or status |
| 13 | Staff: `/network send all lobby`, then `/network send status` and `/network send cancel <id>` quickly with ≥ 3 players | Players move in waves; status shows the transfer; cancel stops it, the rest stay |
| 14 | `/network send player EN m4u`, `/network send group lobby m4u` | EN, then everyone from the lobby, move to M4U |
| 15 | X joins with a 26.1 client (ViaVersion on the lobby only) | X lands in the Lobby (M4U is `auto` = 26.3 only); with the lobby down: the version screen "This network needs Minecraft …" |
| 16 | Stop M4U in the panel (no countdown) | Players moved with the restart message (bridge `stopping`, kick text); `/network servers`: stopping → offline |
| 17 | Set a wrong Pelican id for m4u, `/network reload` | Pelican status warns "HTTP 404 …"; with a wrong-but-existing id of an offline server: Server states warns "Pelican mapping looks wrong for m4u" |
| 18 | Unset `ONETWORK_PELICAN_API_KEY`, restart the proxy | Pelican status **failed** "ONETWORK_PELICAN_API_KEY is not set …"; everything else works from pings; the key appears nowhere in the log or status at any step |
| 19 | Install kennytv's Maintenance, restart M4U with `/network restart` | No oNetwork MOTD line while Maintenance is installed |
| 20 | Start the proxy with a 1.0 `config.yml` | Console and `/network status` report `config-version` "is from an older oNetwork; there is no upgrade path"; the plugin still starts |

Changes to the 1.0.0 plan: step 20 (display names) is now `display-name` of the group in `config.yml` with
`/network reload`; step 21 uses `targets: - target: nope`.

Write down anything unexpected with the time, so the proxy log can be matched.
