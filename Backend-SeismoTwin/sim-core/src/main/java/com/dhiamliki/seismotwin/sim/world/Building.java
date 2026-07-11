package com.dhiamliki.seismotwin.sim.world;

import java.util.List;

/**
 * A building. {@code coord} is the centroid — the engine's position anchor for all
 * shaking/damage/routing distance logic (see {@code WorldState.positionOf}). The
 * {@code footprint} is a closed polygon ring ([first]==[last]) for rendering; it does not
 * affect engine logic. {@code heightMeters} is nullable (unknown height).
 */
public record Building(String id, Coord coord, BuildingType type, int yearBuilt, int floors,
                       int population, List<Coord> footprint, Double heightMeters) {

    public Building {
        footprint = footprint == null ? List.of() : List.copyOf(footprint);
    }

    /** Point-only building (empty footprint, unknown height) — kept for tests and simple callers. */
    public Building(String id, Coord coord, BuildingType type, int yearBuilt, int floors, int population) {
        this(id, coord, type, yearBuilt, floors, population, List.of(), null);
    }
}
