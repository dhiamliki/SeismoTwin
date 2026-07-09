package com.dhiamliki.seismotwin.sim.engine;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.DamageState;
import com.dhiamliki.seismotwin.sim.world.World;

/**
 * Mutable world the engine ticks over. It derives from the immutable seed {@link World}
 * and the scenario quake, and is what rules read/mutate — the seed World itself is never
 * modified.
 *
 * <p>Object positions are read through {@link #positionOf(Building)} only, never by
 * touching {@code Coord} fields directly, so buildings can become polygons later without
 * disturbing the engine or any rule.
 */
public final class WorldState {

    private final World world;
    private final Coord epicenter;
    private final double magnitude;
    private final double depthKm;

    /** Per-building shaking intensity, written by the ground-motion rule at tick 0. */
    private final Map<String, Double> intensities = new HashMap<>();

    /** Per-building damage state, written by the damage rule at tick 0. */
    private final Map<String, DamageState> damageStates = new HashMap<>();

    /** Ids of road edges that are impassable (collapse debris or bridge failure). */
    private final Set<String> blockedEdges = new HashSet<>();

    public WorldState(World world, Coord epicenter, double magnitude, double depthKm) {
        this.world = world;
        this.epicenter = epicenter;
        this.magnitude = magnitude;
        this.depthKm = depthKm;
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

    public Coord epicenter() {
        return epicenter;
    }

    public double magnitude() {
        return magnitude;
    }

    public double depthKm() {
        return depthKm;
    }

    public void setIntensity(String buildingId, double intensity) {
        intensities.put(buildingId, intensity);
    }

    /** Shaking intensity for a building, if the ground-motion rule has run. */
    public OptionalDouble intensityOf(String buildingId) {
        Double v = intensities.get(buildingId);
        return v == null ? OptionalDouble.empty() : OptionalDouble.of(v);
    }

    public Map<String, Double> intensities() {
        return Collections.unmodifiableMap(intensities);
    }

    public void setDamageState(String buildingId, DamageState damageState) {
        damageStates.put(buildingId, damageState);
    }

    /** Damage state for a building, if the damage rule has run. */
    public Optional<DamageState> damageStateOf(String buildingId) {
        return Optional.ofNullable(damageStates.get(buildingId));
    }

    public Map<String, DamageState> damageStates() {
        return Collections.unmodifiableMap(damageStates);
    }

    public void blockEdge(String edgeId) {
        blockedEdges.add(edgeId);
    }

    public boolean isEdgeBlocked(String edgeId) {
        return blockedEdges.contains(edgeId);
    }

    public Set<String> blockedEdges() {
        return Collections.unmodifiableSet(blockedEdges);
    }
}
