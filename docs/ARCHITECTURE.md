# SeismoTwin — Conventions

## Stack
- Modular monolith (not microservices). Maven, **Java 21**, **Spring Boot 3.x** (current stable).
- Frontend: React + Vite + MapLibre GL. Postgres + PostGIS via Docker Compose.
- REST under `/api`; config in YAML; DTOs separate from entities; **Flyway** migrations.

## Backend layout — two-module Maven build (`Backend-SeismoTwin/`)
- **`sim-core`** — PURE Java library. **Zero Spring/JPA/HTTP imports.** Domain + engine only.
  Subpackages: `world`, `quake`, `damage`, `cascade`, `routing`, `hospital`, `event`.
- **`app`** — Spring Boot, depends on `sim-core`, owns web + persistence. Wires the engine
  to controllers/DB at the edges. The engine never sees a Controller.

## Naming
- Group `com.dhiamliki`; base package `com.dhiamliki.seismotwin`.
- `sim-core` code lives under `com.dhiamliki.seismotwin.sim`.

## Engine principles (see SEISMOTWIN_PLAN.md for the full plan)
- Tick-based, in-memory World State; never queries the DB mid-tick.
- Deterministic + event-sourced: `run(input, seed) -> ordered List<SimEvent>`.
  One seeded RNG threaded through; never ad-hoc `Math.random()`.
- Persistence stores `scenario input + seed + event log`. Frontend replays the log.
- Spatial data in PostGIS; roads as a graph; routing via A*/Dijkstra.

## Deferred on purpose (do NOT add early)
- No message broker, no Redis, no per-citizen agents (M1), no auth/RBAC.

## Local dev
- `docker compose up -d` — starts Postgres + PostGIS on :5432.
- Backend: from `Backend-SeismoTwin/`, `./mvnw spring-boot:run -pl app` — app on :8080.
- Frontend: from `Frontend-SeismoTwin/`, `npm run dev` — dev proxy sends `/api` → :8080.
