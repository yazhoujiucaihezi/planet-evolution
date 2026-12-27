# Planet Evolution Self-Iteration Progress

> PM/Coordinator: Antigravity Swarm (workers: `@working` Frontend, `@backend` Backend, `@check` QA read-only)
> Auto-save & pause rule: Stop new iterations when 5h `quota_remaining <= 10%`.

## Roadmap (Terrain-First Numeric Mechanics -> Civ VI HUD -> Multiplayer -> AI -> Architecture)

- [x] **Backend Phase 0** (`64c8b0a`): `@Scheduled` clock (`WorldClockScheduler`), unified `WorldStateLock`, `TechTree` 8 self-penalty fixes, `RegionMap` bidirectional symmetry, `WorldController.agree()` cleanup, JUnit 5 tests (11/11 PASS, `@check` PASS).
- [x] **Real Numeric Terrain Sprint** (`28d9bc9`): `TerrainType` 6-terrain numeric yields + elevation/fertility/15 strategic resources wired into combat/growth/four pillars/expansion + Civ VI 6-terrain SVG map, yield overlay (`Y`), lenses, legend & XSS fix (15/15 PASS, `@check` PASS).
- [x] **Sprint A — Civ VI Full HUD, 5-Era Tech Tree, WASD & Phase 1A Multi-Civ Isolation** (`f70744c`): High-contrast royal-navy & gold theme, top yield bar + `#leaderRibbon`, circular `#openTechTree` medallion, bottom-left gilded minimap + lenses + zoom, bottom-right Turn Wheel, 5-Era × 4-Branch SVG Tech Tree, `#appModal`, `#aiSettingsModal` shell, WASD/Arrow smooth panning, per-civ Fog of War + alliance vision sharing, per-civ diplomacy queues + deterministic zero-LLM `POST /api/diplomacy/respond` (19/19 PASS, `@check` PASS).
- [x] **Sprint B — Phase 1B WebSocket, Bounded Memory, PvP Diplomacy/Chat & UI Polish**:
  - `@backend`: `spring-boot-starter-websocket` `/ws/world`, `WorldBroadcaster` (strict zero-fallback privacy filter for anonymous/expired sessions), bounded `WorldMapperImpl` ring buffer (`5000` / `50` per region), cursor-paginated `/api/world/events`, `PlayerService` TTL eviction + reconnect recovery (skips `"匿名"`), `ChatRoomService` (`WORLD`/`ALLIANCE`/`DIRECT`), `POST /api/diplomacy/propose`, `POST /api/chat/send`, `GET /api/chat/messages`, `POST /api/world/heartbeat`, `remainingCount` in `GET /api/diplomacy` (25/25 PASS).
  - `@working`: WS client with exponential backoff + HTTP fallback + live status dot, 30s heartbeat, PvP diplomacy popover/actions, multi-channel chat tab, `--muted` -> `--civ-muted` overlay collision fix, Turn Wheel `50x` clearance fix, `eventDedupKey` (`node --check`, `check-dom-ids.js` 172/144 PASS).
  - `@check`: `VERDICT: PASS` (port `18089` HTTP+WS smoke check PASS, 25/25 JUnit 5 PASS).
- [ ] **Sprint C (Phase 2 AI Engine)**: Multi-provider `AiConfigService` + `AiSettingsController`, Fast/Smart routing, timeouts/retries/SLF4J, split `NarrativeExecutor` pools, local command fast-path.
- [ ] **Sprint D (Phase 3 Persistence & Modularization)**: SQLite multi-slot saves, `EvolutionEngine`/`ChatController` decomposition, portable `start.bat`/`run.ps1`, full regression.

## Iteration Log

| Iter | Commit | Status | 5h Quota | Notes |
| --- | --- | --- | --- | --- |
| Baseline | `404b7c7` | done | 68% | Initial snapshot before Civ VI frontend & swarm self-iteration |
| Backend Phase 0 | `64c8b0a` | done | 57% | `WorldStateLock`, `WorldClockScheduler`, `TechTree` & `RegionMap` fixes, 11/11 JUnit 5 PASS (`@check` PASS) |
| Real Numeric Terrain | `28d9bc9` | done | 51% | `TerrainType` + engine mechanics + Civ VI 6-terrain SVG map & XSS fix, 15/15 JUnit 5 PASS (`@check` PASS) |
| Sprint A | `f70744c` | done | 31% | Civ VI full HUD/tech tree + WASD panning + Phase 1A multi-civ isolation, 19/19 JUnit 5 PASS (`@check` PASS) |
| Sprint B | pending | done | 22% | WebSocket `/ws/world`, bounded events/index, TTL/reconnect, PvP diplomacy/chat, `--civ-muted` & `50x` fix, 25/25 JUnit 5 PASS (`@check` PASS) |
