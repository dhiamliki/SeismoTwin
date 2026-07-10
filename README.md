# SeismoTwin

Earthquake digital-twin platform. See [SEISMOTWIN_PLAN.md](SEISMOTWIN_PLAN.md) for the
full vision and roadmap, and [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for architecture & conventions.

## Layout
- `Backend-SeismoTwin/` — two-module Maven build: `sim-core` (pure Java engine) + `app` (Spring Boot).
- `Frontend-SeismoTwin/` — React + Vite + MapLibre GL.
- `docker-compose.yml` — Postgres + PostGIS.

## Quick start
```bash
docker compose up -d                       # Postgres + PostGIS on :5432
cd Backend-SeismoTwin && ./mvnw spring-boot:run -pl app   # API on :8080
cd Frontend-SeismoTwin && npm install && npm run dev      # UI, /api proxied to :8080
```
