# Planet Evolution Self-Iteration Progress

> PM/Coordinator: Antigravity Swarm (`@working` Frontend, `@backend` Backend, `@check` QA read-only)
> Auto-save & pause rule: Stop new iterations when 5h `quota_remaining <= 10%`.

## Roadmap — ALL COMPLETE

- [x] **Backend Phase 0** (`64c8b0a`): `@Scheduled` clock (`WorldClockScheduler`), unified `WorldStateLock`, `TechTree` 8 self-penalty fixes, `RegionMap` bidirectional symmetry, `WorldController.agree()` cleanup, JUnit 5 tests (11/11 PASS, `@check` PASS).
- [x] **Real Numeric Terrain Sprint** (`28d9bc9`): `TerrainType` 6-terrain numeric yields + elevation/fertility/15 strategic resources wired into combat/growth/four pillars/expansion + Civ VI 6-terrain SVG map, yield overlay (`Y`), lenses, legend & XSS fix (15/15 PASS, `@check` PASS).
- [x] **Sprint A — Civ VI Full HUD, 5-Era Tech Tree, WASD & Phase 1A Multi-Civ Isolation** (`f70744c`): High-contrast royal-navy & gold theme, top yield bar + `#leaderRibbon`, circular `#openTechTree` medallion, bottom-left gilded minimap + lenses + zoom, bottom-right Turn Wheel, 5-Era × 4-Branch SVG Tech Tree, `#appModal`, `#aiSettingsModal` shell, WASD/Arrow smooth panning, per-civ Fog of War + alliance vision sharing, per-civ diplomacy queues + deterministic zero-LLM `POST /api/diplomacy/respond` (19/19 PASS, `@check` PASS).
- [x] **Sprint B — Phase 1B WebSocket, Bounded Memory, PvP Diplomacy/Chat & UI Polish** (`10a8398`): `/ws/world` push + HTTP fallback, strict zero-fallback `WorldBroadcaster`, bounded `WorldMapperImpl` ring buffer (`5000` / `50` per region), `PlayerService` TTL eviction + reconnect recovery, `ChatRoomService` (`WORLD`/`ALLIANCE`/`DIRECT`), `POST /api/diplomacy/propose`, `POST /api/chat/send`, `GET /api/chat/messages`, `--civ-muted` & Turn Wheel `50x` fixes (25/25 PASS, `@check` PASS).
- [x] **Sprint C — Phase 2 AI Multi-Provider Engine** (`ff0b1dd`): `AiConfigService` (5 presets: DeepSeek/MiniMax/SiliconFlow/OpenAI/Ollama, atomic gitignored `ai-config.local.json`, strict key masking), `AiSettingsController`, `AiNarrator` (5s/25s timeouts, `FAST`/`SMART` dual-model routing, `system`/`user` Prompt Cache split, `response_format` 400 fallback, `extractJson`, 429/5xx exponential backoff, SLF4J), split `NarrativeExecutor` bounded pools, `ChatController` local fast-path + ~70% trimmed prompt, live `#aiSettingsModal` (33/33 PASS, `@check` PASS).
- [x] **Sprint D — Phase 3 SQLite Multi-Slot Saves, Modularization & Portable Scripts**:
  - `@backend`: `org.xerial:sqlite-jdbc:3.47.1.0`, `SaveSlotService` + `SaveSlotController` (`GET/POST/DELETE /api/saves`, `POST /api/saves/{id}/load`), `TerrainCalculator` extracted helper, `ChatController.tryFastPath()` multiplayer guard, portable `run.ps1` (cached `target\cp.txt`) & `start.bat` (auto-detect Maven), `SaveSlotServiceTest` (34/34 PASS).
  - `@working`: Civ VI `#saveSlotsModal` wired to `/api/saves` with `#openSaveSlots` & `#saveWorld`, `createElement`+`textContent` XSS-safe rendering, modal/WASD/`Y` guards (`node --check`, `check-dom-ids.js` 182/154 PASS).
  - `@check`: `VERDICT: PASS` (full E2E smoke test on `18089` PASS, 34/34 JUnit 5 PASS).

- [x] **Camera Auto-Center & Backend Compression**:
  - `@working`: `app.js` (+29/-0) auto-centers `#mainMap` once on player civilization's starting territory / centroid (`centerOnPlayerTerritory`), resets on `startNewGame`/`loadSaveSlot`/`switchToCiv`, leaves Turn Wheel speed pills and `resetMapView()` untouched (`node --check`, `check-dom-ids.js` 182/154 PASS).
  - `@backend`: `src/main/java` compressed `11,589 → 8,299` lines (`-3,290`, `-28.4%`) across `EvolutionEngine` (`3,378→2,428`), `ChatController` (`2,059→949`), `WorldController` (`899→536`), `Civilization` (`882→308`), `SaveService` (`434→257`); fixed `SaveSlotService.loadSlot` closing SQLite `Connection` before snapshot import & broadcast, fixed `WorldController.setResearchMode`/`setAiLevel` multi-lock TOCTOU, deduplicated `World`/`TerrainCalculator`/`AiNarrator.extractJson`/`WorldStateLock` helpers (34/34 JUnit 5 PASS).
  - `@check`: `VERDICT: PASS` (`18089` 8/8 APIs HTTP 200, 34/34 JUnit 5 PASS, `node --check` & `check-dom-ids.js` PASS).

## Iteration Log

| Iter | Commit | Status | 5h Quota | Notes |
| --- | --- | --- | --- | --- |
| Baseline | `404b7c7` | done | 68% | Initial snapshot before Civ VI frontend & swarm self-iteration |
| Backend Phase 0 | `64c8b0a` | done | 57% | `WorldStateLock`, `WorldClockScheduler`, `TechTree` & `RegionMap` fixes, 11/11 JUnit 5 PASS (`@check` PASS) |
| Real Numeric Terrain | `28d9bc9` | done | 51% | `TerrainType` + engine mechanics + Civ VI 6-terrain SVG map & XSS fix, 15/15 JUnit 5 PASS (`@check` PASS) |
| Sprint A | `f70744c` | done | 31% | Civ VI full HUD/tech tree + WASD panning + Phase 1A multi-civ isolation, 19/19 JUnit 5 PASS (`@check` PASS) |
| Sprint B | `10a8398` | done | 22% | WebSocket `/ws/world`, bounded events/index, TTL/reconnect, PvP diplomacy/chat, `--civ-muted` & `50x` fix, 25/25 JUnit 5 PASS (`@check` PASS) |
| Sprint C | `ff0b1dd` | done | 18% | Multi-provider AI, Fast/Smart routing, timeouts/retries, dual pools, local fast-path, `#aiSettingsModal`, 33/33 JUnit 5 PASS (`@check` PASS) |
| Sprint D | `65589ba` | done | 96% | SQLite multi-slot saves, `TerrainCalculator`, portable `run.ps1`/`start.bat`, multiplayer fast-path guard, `#saveSlotsModal`, 34/34 JUnit 5 PASS (`@check` PASS) |
| Sprint E (Auto-Center + Backend Compress) | `c3c11bd` / `32fd3fa` / `9e249db` | done | 61% | Player territory camera auto-center + 29/30 SVG mapping + `no-cache` headers + `src/main/java` `-3,290` lines (`-28.4%`), 34/34 JUnit 5 PASS (`@check` PASS + live browser PASS) |
| Wave 1 (#1 #2 #3 #4 #5 #6) | `741b386` | done | 48% | Multi-round negotiation/treaties, secret pacts/diaries, 5 espionage missions, map wonders, doctrines/spread, era-gated custom units, `GameplayTickHook` (`ObjectProvider`), `expansion.js`/`expansion.css`, 39/39 JUnit 5 PASS (`@check` PASS + live UI PASS) |
| Wave 2 (#8 #9 #11 #12 #13) | `e05e407` | done | 38% | 4 regimes & 4-minister cabinet/coup, living heroes (recruiting/assignment/lifespan), Silk Road trade routes & scarcity, climate warming/nuclear winter & megaprojects (canal/greening/bridge), multi-turn siege campaigns, 44/44 JUnit 5 PASS (`@check` PASS) |
| Wave 3 (#14 #15 #16) | `c684a1f` | done | 38% | God/Tiandao mode (7 miracles), 3 endgame crises (Ice Age/AI Rebellion/Alien Invasion w/ coalition & betray-humanity), 4-track Civ VI victory + colony ship, single-row `#expansionDock`, 47/47 JUnit 5 PASS (`@check` PASS) |
| Wave 4 (#17 #18 #19 #20) | `4eda18a` / `7414d84` | done | 32% | Map timelapse replay (`#timelapseBar`), vintage *Imperial Gazette* + escaped MD/HTML export, World Congress (propose/lobby/vote + diplomacy victory pts), LLM Arena (provider binding + spectator leaderboard), 51/51 JUnit 5 PASS (`@check` PASS + live UI PASS) |
| Self-Iter 1 (Persistence + Synergy + VFX) | pending | done | 24% | All 6 gameplay services persisted in `SaveService` JSON/SQLite (incl. Canal/Greening replay + legacy 17-arg compat), nuke nuclear winter & non-proliferation sanction, `FREE_TRADE` +50%, `CLIMATE_ACCORD` ×0.5 warming, General/Governor combat bonuses, `#regionExpansionInfo` badges, world-reset sync, miracle SVG shockwave FX, 56/56 JUnit 5 PASS (`@check` PASS) |
