# SeismoTwin — Master Build Plan & Progress Checklist

> **Purpose:** single source of truth for what we're building and what's done.
> **Owner of updates:** this file is updated as tasks are completed.
> **Legend:** `[ ]` todo · `[~]` in progress · `[x]` done · `[!]` blocked/needs decision

---

## North Star (the full vision — do NOT build this first)

A digital-twin platform: build a virtual **world**, simulate earthquakes, watch
cascading failure play out on a scrubbable timeline, and optimize response. The
*soul* is the **cascade + replay**:
`quake → building collapse → citizens injured → road blocked → ambulance rerouted → hospital overload → worse outcomes`,
replayable frame by frame.

Think **simulation platform, not CRUD app**: World → Simulation → Events → Consequences.

**Goals:** (1) portfolio piece — one polished journey that says "whoa" in 90s;
(2) potential startup — build one deep slice, then a real user's wedge.

---

## Architecture & Conventions

- **Modular monolith, not microservices.** One Spring Boot app, packages by domain.
  Split services out later *only* when a real bottleneck proves the boundary.
- **`sim-core` is a pure, framework-free module.** Plain Java. It knows only domain
  objects — `Building`, `Road`, `Hospital`, `Vehicle`, `Citizen`, `World`. **Zero
  Spring/JPA/HTTP imports.** The Spring `app` module depends on `sim-core` and wires
  it to controllers/DB at the edges. The engine never sees a Controller.
- **Tick-based engine.** The engine advances the world in discrete ticks
  (e.g. 1 simulated minute). Each tick runs the pipeline:
  `ground motion → building damage → road/bridge damage → citizen injuries →
  rescue routing → hospital capacity → statistics → next tick`.
  (Utilities + fire spread are *additional tick stages* added in Phase 2.)
- **In-memory World State.** The engine loads the world into memory once and mutates
  it each tick — never queries the DB mid-tick. Java heap only for now.
- **Deterministic + event-sourced.** `run(input, seed) -> ordered List<SimEvent>`.
  Same input+seed = identical run. One seeded RNG threaded through the engine;
  never `Math.random()`/`new Random()` ad hoc. Each tick's rules *emit events*; that
  ordered stream **is** the replay log.
- **Persistence:** Postgres stores `scenario input + seed + event log`. Optionally
  periodic **World-State snapshots (checkpoints)** for fast seeking in long runs.
  A scenario IS `(input, seed, eventLog)` — that's the whole Scenario Manager.
- **Frontend computes nothing.** It replays the event log. Scrubber = "apply all
  events with `t <= cursor`."
- **Model-based physics, not real physics.** Distance attenuation for shaking +
  fragility curves (FEMA HAZUS-style) for damage. No finite-element wave solving.
- **Spatial data in PostGIS.** Roads = graph (nodes + weighted edges); routing =
  A*/Dijkstra over the graph.
- **Stack:** Spring Boot (Java 25) · React + Vite · MapLibre GL · PostgreSQL+PostGIS ·
  Docker Compose. REST under `/api`; DTOs separate from entities; Flyway migrations.

### Deferred on purpose (do NOT add early — same "don't scale prematurely" rule)
- **No message broker (RabbitMQ/Kafka)** until there are multiple processes/services.
  In-process events = an in-memory bus/list; it also *guarantees* ordering & determinism.
- **No Redis** until the sim must outlive a single process or span machines.
- **No per-citizen agent modeling** in M1 — citizens are aggregate counts per building.
- **No auth/RBAC** until there are real users (Phase 3).

---

## Phase 0 — Foundation (thin)

- [x] Repo layout: `Backend-SeismoTwin/` + `Frontend-SeismoTwin/`; root `.gitignore`; README stub
- [x] Architecture & conventions documented in docs/ARCHITECTURE.md
- [x] `docker-compose.yml`: Postgres + PostGIS
- [x] `backend/` = **two-module Maven build**:
      - `sim-core` (plain Java, no Spring) — empty domain packages
      - `app` (Spring Boot 3.x, depends on sim-core) — Web, Data JPA, PG driver, Flyway, Validation
- [x] Flyway wired; V1 no-op migration
- [x] React + Vite skeleton; MapLibre renders a blank map; dev proxy `/api` → :8080
- [x] End-to-end "hello": frontend hits `GET /api/health` → 200
- [x] Commit this plan as `SEISMOTWIN_PLAN.md`

## Phase 1 — M1: One city, one quake, one cascade (the demo)

### 1. World data model + seed
- [~] `sim-core` domain: `World`, `Building`(+population), `RoadNode`, `RoadEdge`,
      `Hospital`, `Bridge`, `Vehicle`, `Citizen` (aggregate counts)
      *(done: Coord, BuildingType, Building, RoadNode, RoadEdge, Hospital, World — bridge as edge flag; Vehicle/Citizen later)*
- [x] JPA entities + Flyway schema (PostGIS geometry, spatial indexes) in `app`
      *(City/Building/RoadNode/RoadEdge/Hospital entities w/ JTS geometry; V2 migration, GIST indexes, FKs)*
- [x] Seed one hand-built town: ~30 buildings (with population), 2 hospitals, road graph, 1 bridge
      *(TownGenerator.generate(seed, center) — deterministic; idempotent CommandLineRunner seeds Monastir, seed=42)*
- [x] `GET /api/city` returns the world as GeoJSON
      *(three FeatureCollections: buildings/roads/hospitals; DTOs, not raw entities)*

### 2. Map rendering
- [x] Frontend draws buildings/roads/hospitals/bridge on MapLibre
      *(3 sources/layers over Monastir; buildings colored by type + legend; bridge distinct color+width; hospitals distinct)*
- [x] Click object → panel shows attributes (incl. population)
      *(popups: buildings show type/yearBuilt/floors/population; hospitals show beds/icuBeds)*

### 3. Simulation core (the spine — build before quake logic)
- [x] `SimEvent {t, type, payload}`; typed event kinds
      *(SimEvent record + SimEventType enum: STARTED/TICK_COMPLETED/ENDED, extensible payload map)*
- [x] Tick harness in `sim-core`: `run(input, seed) -> List<SimEvent>`, in-memory World, seeded RNG
      *(SimulationEngine + TickRule/WorldState/EventCollector extension points; one seeded Random threaded)*
- [x] `GET /api/scenario/{id}/events` returns the ordered log
      *(Task 9: `POST /api/simulate` runs a quake on the seeded city, persists the run + ordered event log, returns runId + events; `GET /api/runs/{runId}` replays the same. WorldAssembler maps JPA entities → pure sim-core World at the boundary; runs stored in Flyway V3 simulation_run/sim_event, payload as JSONB)*
- [x] Test: same input+seed → identical log
      *(+ structure test: STARTED@0, ENDED last, horizon+1 TICK_COMPLETED ascending)*

### 4. Ground motion (tick stage)
- [x] Input: epicenter, magnitude, depth
      *(SimulationInput extended with epicenter/magnitude/depthKm)*
- [x] Attenuation → intensity per object by distance; emits `SHAKING` events
      *(ShakingRule: MMI-like I = C1·M − C2·ln(R) − C3, clamped [0,12]; tick-0 main shock; intensity stored on WorldState)*

### 5. Building damage + citizen injuries (tick stage)
- [x] Fragility curves per type (concrete/steel/brick/wood × age); seeded damage state
      *(DamageRule: HAZUS-style per-type intensity thresholds shifted by age → logistic exceedance → 5-state distribution, RNG-sampled; DamageState on WorldState; DAMAGE events)*
- [ ] Injuries generated from damage × building population; emits `DAMAGE`, `INJURY` events
- [ ] Tests for known (intensity, type) → expected distribution

### 6. Road/bridge cascade (tick stage)
- [x] Collapsed building blocks adjacent edge → `ROAD_BLOCKED`
      *(CascadeRule: COLLAPSED building blocks edges within ~30 m; each edge once; deterministic cause)*
- [x] Bridge over threshold → `BRIDGE_FAILED`
      *(logistic failure prob in local intensity proxy, RNG-sampled; blocked edges tracked on WorldState for Task 7)*

### 7. Rescue routing (tick stage)
- [x] A*/Dijkstra over road graph, respecting blocked edges
      *(RouteGraph excludes blocked edges; Dijkstra, weight = lengthMeters/500 m·min⁻¹; nearest-node snapping)*
- [x] Dispatch ambulances to injured citizens → `DISPATCH`/`ARRIVAL`; reroute on new blocks
      *(DispatchRule: MAJOR/COLLAPSED buildings → nearest hospital by travel time; DISPATCH@0, ARRIVAL@etaTick, UNREACHABLE if cut; arrivals on WorldState for Task 8)*
- [ ] Delay worsens outcome → `OUTCOME` events

### 8. Hospital capacity (tick stage)
- [x] Beds/ICU capacity fills as citizens arrive
      *(WorldState tracks per-hospital occupancy vs Hospital.beds — occupancyOf/remainingBeds/admit/release, init 0; HospitalRule admits arriving patients → ADMITTED)*
- [x] Overflow → transfer to next-nearest → `TRANSFER`/`OVERFLOW`
      *(full hospital → HOSPITAL_FULL once/tick → TRANSFER to nearest hospital with capacity by travel time on the damaged graph (reuses arrival seam); DECEASED if none reachable or transfer cap (once) hit)*

### 9. Statistics (tick stage) + timeline scrubber (frontend)
- [ ] Per-tick stats event (casualties, blocked roads, hospital load)
      *(Task 10: counters derived client-side from the log at the cursor — server-side stats event deferred)*
- [x] Frontend: load log; play/pause/speed; scrub bar applies events `t <= cursor`
      *(Task 10: control panel (magnitude slider/depth/seed, click-map epicenter) POSTs /api/simulate; play/pause + 1×–8× speed + draggable scrub 0..horizon; pure `derive(events,cursor)` recomputes cumulative state so backward scrubbing is correct)*
- [x] Map visibly reacts over time: colors change, roads redden, vehicles move, hospitals fill
      *(Task 10: buildings recolor by worst DAMAGE (SAFE→COLLAPSED ramp), ROAD_BLOCKED/BRIDGE_FAILED edges go dashed red, ambulances interpolate hospital→building between dispatch tick & etaTick, hospitals show admitted/beds + flash on HOSPITAL_FULL; live event feed + casualties/blocked/admitted counters)*

### 10. Demo polish
- [ ] 2–3 preset scenarios (small/medium/large quake)
- [~] Styling pass so the "whoa" reads instantly *(Task 11d: dark ops basemap + 3D extruded, damage-colored buildings)*
- [ ] README GIF / walkthrough

## Phase 2 — Deepen into a believable product

- [ ] Scenario editor: magnitude, epicenter, + modifiers (night → occupancy, rain → speed/fire)
- [ ] Scenario save / replay / **compare / export** (falls out of event sourcing)
- [ ] New tick stages: **utility failures** (power/water) with interdependency; **fire spread**
  - [x] Fire spread (Task 12a): `FireRule` (sim-core, pure) appended after HospitalRule, spans
        ticks. `SimEventType.FIRE_STARTED/FIRE_EXTINGUISHED`; WorldState tracks igniteTick +
        `isBurning`/`hasIgnited`/`markExtinguished`, BURN_DURATION=20. MAJOR/COLLAPSED buildings
        self-ignite (p × per-type flammability WOOD>BRICK>CONCRETE>STEEL); burning buildings
        spread to neighbours ≤40 m (proximity × flammability); burn out after BURN_DURATION.
        Deterministic (id-sorted, seeded RNG only, ignite-once). App/frontend untouched (generic
        event serialization). No fire trucks / casualty / road effects yet.
  - [x] Fire visualization (Task 12b, frontend): `derive()` extended with a pure `burning` set
        (FIRE_STARTED≤cursor minus FIRE_EXTINGUISHED≤cursor); burning buildings tint red-hot
        (overriding damage color, reverting on burnout) + animated CSS fire-glow markers above
        them (lazy, toggled per cursor — performant with many fires); "Fires" counter + legend
        entry. Additive only; damage/road/ambulance/heatmap replay unchanged.
- [ ] Richer citizens: age groups, mobility, evacuation status
- [~] Analytics dashboard: casualties, response time, survival rate, hospital capacity
  - [x] Dashboard panels (Task 14, frontend): collapsible right rail with a damage-distribution
        donut, hospital status table (occupancy/beds + Normal/High/Full), a recharts casualty/
        capacity line graph (admitted/blocked/active-fires/deceased over ticks with a moving
        cursor reference line), and a live alerts feed (collapse/bridge/hospital-full/spread/
        casualty). All pure functions of the cursor (computeDashboard/computeSeries), same
        recompute pattern as the replay; added recharts dep. derive() contract unchanged.
- [ ] Aftershocks; richer HAZUS fragility set
- [x] Import a real small city from OpenStreetMap (buildings + road graph)
  - [x] OSM extraction (Task 11a): `scripts/osm/extract.mjs` (run-once, offline; built-in
        fetch, no deps) queries Overpass for central Monastir → `data/monastir.json` (routable
        road graph = largest connected component, building footprints + heights, hospitals).
        The app has no runtime Overpass dependency; a later Java importer consumes the file.
        (Task 11e widened it — bbox ±1.45 km, building radius 1400 m, cap 1200 — for a denser
        city: 102 buildings, 4540 nodes / 5202 edges (single component), 3 bridges. Building
        count is OSM-coverage-limited here, not cap-limited.)
        (Task 13a parameterized it — `node extract.mjs <name> <lat> <lon> <outFile>`, defaults
        to Monastir — and added `data/tunis.json` (center 36.8008,10.1817; same radius 1400 m /
        cap 1200): 901 buildings, 5552 nodes / 6254 edges (single component), 61 bridges,
        2 hospitals. Identical shape to monastir.json; importer wiring is the next task.)
        (Task 13b made the import city selectable: `seismotwin.city-name = tunis | monastir`
        (default tunis) picks `/osm/<name>.json`; pom bundles all `data/*.json`. Verified both
        seed cleanly — Tunis 901 buildings / 5552 nodes / 6254 edges (17 BRIDGE_FAILED in a
        M7.0 run), Monastir 102 / 4540 / 5202. Switching city needs a clean reseed.)
  - [x] Buildings as polygons + height (Task 11b): `Building` gains `footprint` (ring) +
        `heightMeters` (centroid kept as the engine anchor — positionOf/damage untouched);
        TownGenerator synthesizes a deterministic rectangle + floors×3 m. app: Flyway V4
        (Point `geom`→`centroid`, new Polygon `geom` + `height_meters`; reseed via
        `docker compose down -v`), BuildingEntity/TownSeeder/WorldAssembler carry footprint+
        height, `/api/city` buildings are Polygon features w/ heightMeters. Frontend: fill
        layer (was circles). (3D extrusion deferred to next task.)
  - [x] OSM import behind toggle (Task 11c): `seismotwin.city-source = osm|procedural`
        (default osm). `OsmCityImporter` reads `data/monastir.json` (bundled on the classpath
        at `/osm/monastir.json` via app/pom.xml) → sim-core World: real footprints/centroids/
        heights + road graph + hospital points, with structural attrs synthesized
        deterministically (per-id seeded RNG): type (weighted), yearBuilt, floors (from height
        or random, height↔floors kept consistent), population (floors×area), hospital beds.
        TownSeeder picks source per toggle; persist/`/api/city`/`/api/simulate`/engine/frontend
        unchanged. Switching source needs a clean reseed (`docker compose down -v`).
  - [x] 3D + dark ops basemap (Task 11d, frontend polish): CARTO dark-matter basemap, tilted
        3D camera (pitch 55 / bearing -20, fills the frame) with pitch-visualizing orbit
        control; buildings → `fill-extrusion` (height = heightMeters→floors×3→9, vertical
        gradient) colored by worst-damage-so-far at the cursor (neutral pre-quake → SAFE teal
        → COLLAPSED near-black + shrink to 30%); dark-restyled roads/blocked/hospitals/
        ambulances + popups + legend. derive()/replay contract untouched.
  - [x] Cinematic polish (Task 11f, frontend, additive): cursor-driven shockwave ring expanding
        + fading from the epicenter across the first ~5 ticks (re-triggers on scrub-to-t0);
        toggleable MMI heatmap (MapLibre heatmap layer under buildings/markers, weighted by
        per-building SHAKING intensity, blue→green→yellow→orange→deep-red, default ON post-sim);
        post-sim camera tightens onto epicenter + damaged buildings with a "Reset view" control
        back to whole-city. Legend gains heatmap toggle + epicenter entry. derive() untouched.

## Phase 3 — Broaden toward the vision (only if pursuing startup)

- [ ] Auth + Users + Organizations + RBAC  *(now — once there are real users)*
- [ ] Scale: many worlds/buildings; async runs; introduce broker/Redis IF a bottleneck proves it
  - [x] Frontend performance pass (Task 15a): per-tick snapshot cache (O(1) scrub) +
        feature-state map painting + data-driven fire layer + throttled dashboard, so the
        replay scales to ~10× buildings/events with identical look/semantics (see log)
- [ ] Per-citizen agent simulation (evacuation pathfinding)

## Phase 4 — AI layer (last — needs a good simulator to be useful)

- [ ] NL assistant over scenario data ("which district is worst?") — genuine LLM
- [ ] Resource-allocation optimizer (OR/optimization over the world state)
- [ ] Casualty-prediction model (needs real/synthetic training data)
- [ ] Monte Carlo: thousands of seeded runs → uncertainty bands

## Phase 5 — Stretch (someday / maybe)

- [ ] 3D terrain · tsunami/flood after-quake · plugin system for new disasters
- [ ] Mobile companion app · live/simulated IoT sensors

---

## Working log (append newest at top)

- _2026-07-13_ — Task 15a: frontend performance pass (frontend only, App.jsx + App.css; same
  look, same replay semantics — optimization only). Replaced the per-frame O(events)
  derive()/computeDashboard() rescans with a per-run replay cache: one forward pass builds
  per-tick snapshots (worst-damage Map, burning/blocked Sets, admitted, active dispatches,
  casualties, donut counts, cumulative-alerts index) with copy-on-write structural sharing, so
  scrubbing to any tick — forward or backward — is an O(1) lookup; ambulances still interpolate
  sub-tick between snapshot ticks. Map now paints replay state via promoteId + setFeatureState
  diffs (damage color / rubble height / fire tint on buildings, blocked roads, hospital-full)
  instead of rebuilding GeoJSON per frame; the N per-fire DOM markers became two data-driven
  circle layers (glow+core) toggled by a "burning" feature-state with one rAF flickering the
  radii (cost independent of fire count). Dashboard panels read snapshots and update on a 250 ms
  cadence during playback (immediate on pause/scrub, graph cursor line follows the same tick);
  donut/table/alerts/graph/legend memoized. Verified: lint + build clean, dev serves 200;
  old-vs-new equivalence checked on a synthetic all-event-type log at 242 forward/backward/
  fractional cursors — identical (worstDmg/blocked/admitted/flash/burning/casualties/ambulance
  positions/donut/hospital rows/alerts); per-frame derive on a ~13k-event log: 0.33 ms →
  0.003 ms (cache builds once in ~5 ms).
- _2026-07-11_ — Task 14: dashboard panels (frontend only, App.jsx + App.css; additive —
  simulation logic / derive() contract untouched). Added recharts dep. New collapsible right
  rail (map stays hero; nav control moved to bottom-right, existing small counters relocated
  into the rail) with 4 panels, all pure functions of the cursor via two module fns:
  `computeDashboard(events, floor(cursor), hospIds)` (one O(events) pass at integer-tick
  granularity → donut counts, hospital rows, alerts) and `computeSeries(events, horizon)`
  (per-run cumulative series). Panels: (1) SVG damage donut by worst-damage-so-far (damage
  palette, counts + %); (2) hospital status table occupancy/beds + Normal/High/Full badge by
  load ratio; (3) recharts line graph admitted/blocked/active-fires/deceased over ticks with a
  moving cursor ReferenceLine (memoized, animation off); (4) live alerts feed
  (collapse/bridge/hospital-full/fire-spread/casualty, newest first). Verified: lint + build
  clean, dev serves 200; computations validated on the cached Tunis M7.0 log — donut sums to
  901 buildings, hospitals h0 167/167(Full)/h1 60/278, admitted 227 monotonic, active fires
  peak 600→36. Everything else (map/extrusions/heatmap/epicenter/shockwave/fires/ambulances/
  scrubber/speed/counters) intact.
- _2026-07-11_ — Task 13b: selectable import city (app only; sim-core untouched). Added
  `seismotwin.city-name = tunis | monastir` (default tunis), used only when city-source=osm;
  `OsmCityImporter` now resolves `/osm/<city-name>.json` (constructor `@Value`), all
  mapping/synthesis logic unchanged. app/pom.xml bundles all `data/*.json` (was monastir.json
  only) so both extracts are on the classpath. TownSeeder logic unchanged (idempotent).
  `/api/city`, `/api/simulate`, engine, frontend untouched. Verified (clean reseed each, app
  on :8090): tunis → seeds 901 buildings (all Polygon w/ heightMeters), 5552 nodes / 6254 edges
  (single component), 2 hospitals; `/api/city` returns Tunis footprints; `/api/simulate` M7.0
  → 4359 events incl. 17 BRIDGE_FAILED (runId fc05e838-3b64-4ee3-945f-9e47935f78d2). monastir
  override → 102 / 4540 / 5202. Switching city requires `docker compose down -v`.
- _2026-07-11_ — Task 13a: OSM extraction for Tunis (second city). Parameterized
  `scripts/osm/extract.mjs` with CLI args `<name> <lat> <lon> <outFile>` (defaults to Monastir
  → `data/monastir.json`, so existing behavior is unchanged); same pipeline (drivable highway
  graph → largest connected component; footprint + centroid + height via height/levels×3/null;
  hospitals; nearest-N cap; radius 1400 m / cap 1200). Ran `node extract.mjs Tunis 36.8008
  10.1817 tunis.json` → `data/tunis.json` (cityName "Tunis"): 901 buildings (all polygons ≥4
  pts + closed, 190 real heights / 711 null), 5552 road nodes / 6254 edges (single connected
  component, 0 dangling), 61 bridges, 2 hospitals. Shape validated identical to monastir.json
  (top/building/node/edge/hospital keys match); monastir.json untouched (git clean). Importer/
  app not touched (next task); no reseed.
- _2026-07-11_ — Task 12b: fire visualization (frontend only, App.jsx + App.css; additive —
  simulation logic / derive() contract untouched). Extended `derive()` with a pure `burning`
  set following the same recompute-from-events pattern as damage: FIRE_STARTED adds, later
  FIRE_EXTINGUISHED removes (both gated by tick≤cursor), so scrubbing back/forward is correct
  (verified idempotent). Render: burning buildings' extrusion tints red-hot (#ff5a1f),
  overriding the damage color while active and reverting on burnout; animated CSS fire-glow
  markers (radial-gradient + flicker keyframes) sit above burning buildings, created lazily and
  toggled by display per cursor so many simultaneous fires stay performant (no rAF, GPU-
  composited). Added a "Fires" counter (currently-burning at cursor) to the stats panel and an
  "On fire" legend entry. Everything else (damage extrusions, MMI heatmap, epicenter/shockwave,
  ambulances, hospitals, scrubber, feed) intact and on-theme. Verified: `npm run lint` +
  `npm run build` clean, `npm run dev` serves 200; burning recompute validated (ignite→spread→
  extinguish wave, pure/backward-correct). Live browser not auto-driven (no browser tool; :8080
  holds a pre-Task-9 backend) — run current backend on :8080 (city-source=osm) + `npm run dev`.
- _2026-07-11_ — Task 12a: fire spread as a TickRule (sim-core, pure — fire only; casualties/
  routing/hospitals/roads untouched). `SimEventType.FIRE_STARTED/FIRE_EXTINGUISHED`. WorldState
  gains per-building fire state (igniteTick map + extinguished set): `ignite`/`hasIgnited`/
  `isBurning(id,tick)`/`markExtinguished`/`isExtinguished`, `BURN_DURATION=20`. `FireRule`
  (engine.rule) appended LAST in the fixed order (after HospitalRule; drawing rng after all
  other rules so existing draws/logs are unchanged), spans ticks: burn-out → spread → ignition.
  Ignition: MAJOR/COLLAPSED self-ignite each tick at P_IGNITE(0.55)×flammability (WOOD 1.0 /
  BRICK 0.5 / CONCRETE 0.2 / STEEL 0.15). Spread: burning buildings ignite non-burning
  neighbours within 40 m at P_SPREAD(0.6)×proximity-falloff×flammability. Burn-out at
  igniteTick+BURN_DURATION → FIRE_EXTINGUISHED. Deterministic (id-sorted iteration, sources
  snapshotted pre-ignition, seeded RNG only, ignite-once guard). 2 tests (determinism +
  spread/burnout: ≥1 fire, no double ignition, every in-horizon fire extinguishes exactly
  BURN_DURATION later); 15 total pass. Pure (0 Spring/JPA/JTS); app needs no changes.
- _2026-07-11_ — Task 11f: cinematic polish (frontend only, App.jsx + App.css; purely additive
  layers — simulation logic / event handling / derive(cursor) contract untouched). (1)
  Epicenter shockwave: a 0×0 MapLibre marker holds a `.shockwave` ring whose scale/opacity are
  driven from the cursor across the first SHOCK_TICKS(5) ticks, so it expands+fades on play
  from t0 and re-triggers on scrub-back; the pulsing epicenter marker sits at the last-simulate
  coord. (2) MMI heatmap: new `shaking` GeoJSON source + `heatmap` layer added under roads/
  buildings/markers, weighted by per-building SHAKING `intensity` at building centroids,
  colored blue→green→yellow→orange→deep-red; legend checkbox toggles visibility, default ON
  after a sim. (3) Tighter framing: `frameAffected` fitBounds to epicenter + damaged-building
  centroids (pitch 55) after simulate; `computeCityBounds` + a "Reset view" button return to
  the whole-city tilted view; pre-sim load framing unchanged. Verified: `npm run lint` +
  `npm run build` clean, `npm run dev` serves 200; SHAKING payload confirmed to carry
  `intensity` (heatmap weight source). Live browser render not auto-driven (no browser tool;
  :8080 still holds a pre-Task-9 backend) — run current backend on :8080 (city-source=osm) +
  `npm run dev` to view.
- _2026-07-11_ — Task 11e: denser OSM extraction. `scripts/osm/extract.mjs` limits raised —
  building radius 800→1400 m and cap 300→1200; also widened the query bbox 0.008°→0.013°
  (~±1.45 km) so the larger radius actually fetches (otherwise buildings beyond ~0.9 km were
  never returned). Height logic / road-graph largest-component / hospital handling / output
  shape all unchanged. Regenerated `data/monastir.json` (same exact shape, validated).
  Counts old→new: buildings 69→102 (all polygons ≥4 pts, closed), road nodes 1092→4540,
  edges 1260→5202 (single connected component, 0 dangling), bridges 0→3, hospitals 2→2.
  Cap (1200) not hit — 102 is all OSM has mapped within 1400 m of center (data-limited, not
  cap-limited), short of "several hundred". Importer/app/engine/frontend untouched; no reseed
  done (separate manual step: `docker compose down -v` then boot with city-source=osm).
- _2026-07-11_ — Task 11d: dark command-center basemap + 3D extruded, damage-colored buildings
  (frontend visual polish only; App.jsx + App.css; simulation logic / event handling /
  derive(cursor) replay contract untouched). Basemap → CARTO dark-matter (no key). Camera:
  fitBounds then pitch 55 / bearing -20 / maxZoom 16.8 so Monastir fills the frame in 3D;
  NavigationControl `visualizePitch` + drag/keyboard orbit. Buildings: flat fill →
  `fill-extrusion` (height = heightMeters → floors×3 → 9, base 0, vertical gradient), colored
  by worst-damage-so-far at the cursor — neutral slate pre-quake, SAFE teal → MINOR yellow →
  MODERATE orange → MAJOR red → COLLAPSED near-black (and height shrunk to 30% to read as
  rubble). Recolor stays data-driven via the existing per-cursor setData (color + height3d
  props). Roads dim on dark, blocked roads glow red; hospitals/ambulances glowing markers
  above the extrusions; dark popups + restyled legend (kept the Task-10 dark panels/scrubber/
  counters/feed). Verified: `npm run lint` + `npm run build` clean, `npm run dev` serves 200.
- _2026-07-11_ — Task 11c: OSM import of real Monastir behind a `seismotwin.city-source`
  toggle (`osm` default | `procedural`); all new code in app, sim-core untouched.
  `OsmCityImporter` reads `data/monastir.json` (bundled on the classpath at
  `/osm/monastir.json` via an app/pom.xml `<resource>` — robust under spring-boot:run and in
  the jar, no CWD dependency, no file duplication) and maps it to a sim-core `World`: real
  footprints/centroids/heights, road nodes/edges (lengths + bridge flags as given), hospital
  centroids. OSM-absent structural attrs synthesized deterministically from a per-id seeded
  RNG — BuildingType (weighted 45/30/15/10), yearBuilt 1950–2020, floors (from height else
  random, height↔floors consistent, null height → floors×3), population (floors×footprint
  area), hospital beds/icuBeds. `TownSeeder` chooses source per toggle then persists via the
  existing entity mapping (idempotent). `/api/city`, `/api/simulate`, engine, frontend
  unchanged. Verified (clean reseed, app on :8090): osm → seeded 69 buildings (real polygons,
  69/69 heightMeters), 1092 nodes / 1260 edges (matches file, single connected component), 2
  hospitals w/ synthesized beds; `/api/city` returns real footprints; `/api/simulate`
  (M6.8/seed42) → 251 events (69 SHAKING, 69 DAMAGE, 7 ROAD_BLOCKED, 20 DISPATCH/ARRIVAL/
  ADMITTED, 3 UNREACHABLE), runId 667c0855-2936-4aa5-894f-b4e2567528a5. procedural still seeds
  the 30-building TownGenerator city. Switching source requires `docker compose down -v`.
- _2026-07-11_ — Task 11b: buildings as footprint polygons + height (sim-core + app +
  frontend). sim-core stays pure: `Building` adds `footprint` (closed ring) + nullable
  `heightMeters`, KEEPS centroid `coord` as the engine anchor (positionOf/damage/routing
  untouched); a 6-arg back-compat constructor keeps all engine tests unchanged. TownGenerator
  synthesizes a deterministic rectangle (seeded RNG) + floors×3.0 m height. app: Flyway V4
  renames Point `geom`→`centroid`, adds Polygon `geom` + `height_meters` (nullable, no legacy
  row conversion — reseed via `docker compose down -v`); BuildingEntity/TownSeeder/
  WorldAssembler carry footprint+centroid+height; `/api/city` buildings are now Polygon
  features with heightMeters (roads/hospitals unchanged). Frontend: building circle layer →
  fill layer (still type-colored, click popup adds Height); polygon fitBounds + centroid
  anchor for ambulances. Verified: sim-core 13/13 tests pass (determinism intact, 0 Spring/
  JPA/JTS); `mvnw install` OK; clean reseed → Flyway V4 applies, 30 building Polygon features
  (5-pt closed rings) all with heightMeters via GET /api/city; frontend lint + build clean.
- _2026-07-11_ — Task 11a: OSM extraction (standalone data tooling; no app/sim-core/frontend
  changes). `scripts/osm/extract.mjs` (Node 18+, built-in fetch, zero deps) queries Overpass
  (overpass-api.de, retry once → kumi mirror; UA/Accept headers) for Monastir center
  ±0.008°: drivable `highway` ways → road graph (haversine edge lengths, bridge flag,
  deduped), keeps only the largest connected component; `building` ways → closed [lon,lat]
  footprint + shoelace centroid + height (OSM `height`, else `building:levels`×3.0, else
  null), within 800 m, nearest ≤300; `amenity=hospital` nodes/ways → centroids (synthesize
  up to 2 if OSM has <2). Writes committed `data/monastir.json` (exact importer shape).
  Verified: 69 buildings (all polygons ≥4 pts; 29 real heights / 40 null), road graph 1092
  nodes / 1260 edges = single connected component (1092/1092 reachable, 0 dangling), 0
  bridges (none in bbox), 2 hospitals (1 OSM + 1 synthesized).
- _2026-07-10_ — Task 10: earthquake trigger + timeline scrubber (frontend only). Rewrote
  `App.jsx`: control panel (magnitude 4–8 slider, depthKm/seed/horizon, click-map epicenter
  with a pulsing marker) POSTs `/api/simulate` and loads the event log. Timeline scrubber
  (play/pause, 1×–8× speed via rAF loop, draggable 0..horizon bar, tick readout). Replay is
  a pure `derive(events, cursor)` → worst-damage-so-far per building, blocked edges, admitted
  counts, casualties, en-route ambulances; recomputed from scratch each cursor so backward
  scrubbing is correct. Map: buildings recolor SAFE→COLLAPSED, blocked roads/bridges dashed
  red overlay, ambulance markers interpolate hospital→building between dispatch & etaTick,
  hospital admitted/beds markers flash on HOSPITAL_FULL; live event feed + counters panel.
  App.css panels/markers; neutralized the Vite template `#root`. Verified: `npm run lint`
  clean, `npm run build` OK; `derive()` validated on a real M6.8/seed42 log (118 events,
  horizon 40) — cumulative monotonic forward + backward-scrub==forward recompute both true,
  ambulances active mid-flight, 5 admitted. (Browser visual scrub not auto-driven; the
  running :8080 backend was a pre-Task-9 instance, so the endpoint + logic were verified
  against a fresh backend on :8090.)
- _2026-07-10_ — Task 9: simulate endpoint + run persistence (app module; sim-core untouched).
  `WorldAssembler` translates persisted JPA entities → pure sim-core `World` at the boundary
  (reverse of TownSeeder; engine never sees an entity). Flyway V3 adds `simulation_run` +
  `sim_event` (payload JSONB via Hibernate native `@JdbcTypeCode(SqlTypes.JSON)`, `ordinal`
  preserves order) with JPA entities + `SimulationRunRepository`. `SimulationService`
  (@Transactional): assemble world → `SimulationInput` → `SimulationEngine.run(input, seed)`
  → persist run + ordered log → DTOs. `POST /api/simulate` (validated: magnitude 4–8,
  depthKm>0, horizon default 120) returns `{runId, input echo, events[]}`; `GET
  /api/runs/{runId}` replays the same. Verified vs PostGIS: V3 applied; M6.8/10km/seed42
  → 108 events (30 SHAKING, 30 DAMAGE, 5 DISPATCH/ARRIVAL/ADMITTED); GET returns identical
  log. No sim-core/JPA types on the wire.
- _2026-07-10_ — Task 8: hospital capacity + overflow (final M1 engine rule).
  `SimEventType.ADMITTED/HOSPITAL_FULL/TRANSFER/DECEASED`. `WorldState` tracks per-hospital
  occupancy vs `Hospital.beds` (init 0): `occupancyOf/remainingBeds/admit/release` +
  transfer-loop guard (`markTransferred/wasTransferred`). `HospitalRule` (after DispatchRule,
  spans ticks): consumes arrivals via the `arrivals()` seam filtered by etaTick; free bed →
  ADMITTED, full → HOSPITAL_FULL (once/hospital/tick) → TRANSFER to nearest hospital WITH
  capacity by travel time on the damaged graph (reuses scheduleArrival, ETA ≥ tick+1), else
  DECEASED; transfer capped once per patient. Deterministic (buildingId-sorted, id-tiebreak,
  no RNG); occupancy gated so it never exceeds beds. 2 tests (determinism + overflow) pass;
  13 total. Pure (0 Spring/JPA/JTS).
- _2026-07-09_ — Task 7: routing + ambulance dispatch. `sim.engine.routing` (`RouteGraph`
  excluding blocked edges, Dijkstra, weight=length/500 m·min⁻¹, nearest-node snapping).
  `SimEventType.DISPATCH/ARRIVAL/UNREACHABLE`; `AmbulanceArrival` + WorldState seam
  (`arrivals()` for Task 8). `DispatchRule` (after CascadeRule, spans ticks): MAJOR/COLLAPSED
  buildings → nearest hospital by travel time on the damaged graph, DISPATCH@0 / ARRIVAL@etaTick
  / UNREACHABLE if severed. Verified DISPATCH@0 + ARRIVAL@eta; blocked edges never traversed.
  2 tests (determinism + routing-avoids-blocks) pass; 11 total. Pure (0 Spring/JPA/JTS).
- _2026-07-09_ — Task 6: structural cascade. `SimEventType.ROAD_BLOCKED`/`BRIDGE_FAILED`;
  `WorldState` tracks blocked-edge ids (`isEdgeBlocked`). `CascadeRule` (after DamageRule,
  tick 0): (1) COLLAPSED buildings block road edges within ~30 m (point-to-segment dist,
  each edge once) → ROAD_BLOCKED; (2) bridges fail via logistic prob in a local-intensity
  proxy, RNG-sampled → BRIDGE_FAILED. Events emitted in edgeId order. 2 tests (determinism +
  cascade sanity w/ isEdgeBlocked consistency) pass; 9 total. Pure (0 Spring/JPA/JTS).
- _2026-07-09_ — Task 5: fragility-based building damage. `DamageState` enum +
  `SimEventType.DAMAGE`. `DamageRule` (after ShakingRule) at tick 0: per-type median
  intensity thresholds (WOOD/BRICK fragile, STEEL/CONCRETE resilient) shifted down by age →
  logistic exceedance curves → 5-state distribution (sums to 1), sampled with the seeded
  RNG; `DamageState` stored on `WorldState` (damageStateOf) + one DAMAGE event/building.
  2 tests (RNG determinism + monotonic vulnerability on the distribution) pass. Pure.
- _2026-07-09_ — Task 4: ground motion as first TickRule. `SimulationInput` gains
  epicenter/magnitude/depthKm; `SimEventType.SHAKING` added. `ShakingRule` (engine.rule) —
  instantaneous tick-0 main shock: haversine epicentral dist → hypocentral R → MMI-like
  `I=1.5M−1.3ln(R)−1` clamped [0,12], stored per-building on `WorldState` for Task 5,
  emits one SHAKING event/building. Registered first in engine order. 2 new tests
  (attenuation monotonicity + determinism) pass; Task 3 tests updated. Pure (0 Spring/JPA/JTS).
- _2026-07-09_ — Task 3: sim-core engine skeleton — `event` (`SimEvent` record + `SimEventType`),
  `engine` (`TickRule`/`WorldState`/`EventCollector` extension points, `SimulationInput`,
  `SimulationEngine.run(input, seed)`). Fixed-order pipeline, one seeded `Random` threaded;
  emits STARTED→(rules→TICK_COMPLETED)×(horizon+1)→ENDED. No concrete rules yet. Pure Java
  (0 Spring/JPA/JTS). 2 tests (determinism + structure) pass.
- _2026-07-09_ — Task 2: MapLibre city render (frontend). On load fetches `/api/city`,
  adds roads/buildings/hospitals sources+layers over Monastir (z13, fitBounds). Bridges
  distinct color+width; buildings colored by type with a legend; hospitals visually
  distinct; click building/hospital → properties popup. Verified: frontend builds clean,
  `/api/city` via dev proxy returns 30 buildings (4 types), 17 roads (1 bridge), 2 hospitals.
- _2026-07-09_ — Task 1d: idempotent `TownSeeder` (CommandLineRunner) maps generated World
  → JPA entities on first boot (seed=42, Monastir); skips if a city exists. `GET /api/city`
  returns three GeoJSON FeatureCollections (buildings/roads/hospitals) via DTOs. Verified
  against PostGIS: Flyway V2 applied, seeded 30 buildings/12 nodes/17 edges (1 bridge)/2
  hospitals, restart = no duplicates. 0 compile errors.
- _2026-07-09_ — Task 1c: persistence in `app` — JPA entities (`City` owns
  `Building`/`RoadNode`/`RoadEdge`/`Hospital`) with JTS geometry (Point/LineString, SRID 4326)
  via hibernate-spatial + jts-core. Flyway V2 creates tables, GIST spatial indexes, FKs.
  `./mvnw -pl app compile` → 0 errors. sim-core untouched.
- _2026-07-09_ — Task 1b: `TownGenerator.generate(seed, center)` — Monastir, ~30 buildings,
  connected road graph (spanning tree + extra edges, haversine lengths, ≥1 bridge),
  2 hospitals. One seeded `Random`; connectivity enforced in code. Determinism test passes.
- _2026-07-09_ — Task 1a: `sim-core` `world` domain records — `Coord`, `BuildingType`,
  `Building`, `RoadNode`, `RoadEdge`, `Hospital`, `World`. Pure Java, no Spring/JPA/JTS.
  `./mvnw -pl sim-core compile` → 0 errors.
- _2026-07-09_ — Phase 0 done: two-module Maven build (`sim-core` pure Java + Spring Boot
  `app`), Flyway V1 no-op, docker-compose PostGIS, Vite+React+MapLibre with `/api` proxy.
  Verified end-to-end: `docker compose up` → app boots → Flyway migrates → `/api/health`
  returns `{"status":"ok"}` through the dev proxy. (Note: build uses JDK 25 targeting
  release 21; host had a native Postgres on :5432, so verification used a temporary
  alt port — committed compose stays on 5432 per spec.)
- _(date)_ — Revised architecture: pure `sim-core` module, tick loop, in-memory World
  State + checkpoints, citizens first-class, broker/Redis deferred. Next: Phase 0.
- _(date)_ — Plan created.
