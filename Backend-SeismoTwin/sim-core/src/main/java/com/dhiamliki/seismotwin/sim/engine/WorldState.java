package com.dhiamliki.seismotwin.sim.engine;

import java.util.List;

import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.World;

/**
 * Mutable world the engine ticks over. It derives from the immutable seed {@link World}
 * and is what rules read/mutate — the seed World itself is never modified.
 *
 * <p>Object positions are read through {@link #positionOf(Building)} only, never by
 * touching {@code Coord} fields directly, so buildings can become polygons later without
 * disturbing the engine or any rule.
 */
public final class WorldState {

    private final World world;

    public WorldState(World world) {
        this.world = world;
    }

    public World world() {
        return world;
    }

    public List<Building> buildings() {
        return world.buildings();
    }

    /** Representative point of a building (its centroid, once buildings are polygons). */
    public Coord positionOf(Building building) {
        return building.coord();
    }
}
