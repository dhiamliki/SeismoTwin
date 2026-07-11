-- V4: buildings become footprint polygons + height.
-- The old Point `geom` is kept, renamed to `centroid` (the engine's position anchor, stored
-- for convenience); `geom` is now the Polygon footprint. `height_meters` is nullable.
--
-- Columns are added nullable so this migration never fails on a populated legacy table.
-- We do NOT convert old point rows: the seed city was built by the old schema, so regenerate
-- it with a clean reseed -- `docker compose down -v && docker compose up -d` -- which drops the
-- volume and lets TownSeeder repopulate polygons on a fresh DB.

ALTER TABLE building RENAME COLUMN geom TO centroid;
ALTER TABLE building ADD COLUMN geom geometry(Polygon, 4326);
ALTER TABLE building ADD COLUMN height_meters DOUBLE PRECISION;

CREATE INDEX idx_building_footprint ON building USING GIST (geom);
