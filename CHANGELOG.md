# Changelog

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
