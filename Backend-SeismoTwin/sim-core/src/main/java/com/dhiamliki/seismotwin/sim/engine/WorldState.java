package com.dhiamliki.seismotwin.sim.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.DamageState;
import com.dhiamliki.seismotwin.sim.world.Hospital;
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

    /** Ambulances en route, keyed by arrival tick; realised as ARRIVAL events on that tick. */
    private final List<AmbulanceArrival> pendingArrivals = new ArrayList<>();
    /** Ambulances that have arrived (the seam Task 8 reads for hospital capacity). */
    private final List<AmbulanceArrival> arrivals = new ArrayList<>();

    /** Total bed capacity per hospital (from the seed world; never mutated). */
    private final Map<String, Integer> bedCapacity = new HashMap<>();
    /** Current patient count per hospital; starts at 0, mutated by admit/release. */
    private final Map<String, Integer> occupancy = new HashMap<>();
    /** Patients already transferred once (transfer-loop guard for the hospital rule). */
    private final Set<String> transferred = new HashSet<>();

    /** How many ticks a building fire burns before extinguishing. */
    public static final long BURN_DURATION = 20L;
    /** Tick each building ignited (present == has ever caught fire); a building ignites once. */
    private final Map<String, Long> igniteTick = new HashMap<>();
    /** Buildings whose fire has burned out (guard against re-emitting / re-igniting). */
    private final Set<String> extinguished = new HashSet<>();

    public WorldState(World world, Coord epicenter, double magnitude, double depthKm) {
        this.world = world;
        this.epicenter = epicenter;
        this.magnitude = magnitude;
        this.depthKm = depthKm;
        for (Hospital h : world.hospitals()) { // occupancy initialised to 0 at simulation start
            bedCapacity.put(h.id(), h.beds());
            occupancy.put(h.id(), 0);
        }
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

    public void scheduleArrival(AmbulanceArrival arrival) {
        pendingArrivals.add(arrival);
    }

    /**
     * Remove and return the ambulances due to arrive at {@code tick}, recording them as
     * completed arrivals. Returned in ascending {@code buildingId} order for deterministic
     * event emission.
     */
    public List<AmbulanceArrival> collectArrivalsDue(long tick) {
        List<AmbulanceArrival> due = new ArrayList<>();
        Iterator<AmbulanceArrival> it = pendingArrivals.iterator();
        while (it.hasNext()) {
            AmbulanceArrival a = it.next();
            if (a.etaTick() == tick) {
                due.add(a);
                it.remove();
            }
        }
        due.sort(Comparator.comparing(AmbulanceArrival::buildingId));
        arrivals.addAll(due);
        return due;
    }

    /** Completed ambulance arrivals so far — the seam for Task 8 (hospital capacity). */
    public List<AmbulanceArrival> arrivals() {
        return Collections.unmodifiableList(arrivals);
    }

    /** Current patient count at a hospital (0 if unknown). */
    public int occupancyOf(String hospitalId) {
        return occupancy.getOrDefault(hospitalId, 0);
    }

    /** Free beds at a hospital = capacity − occupancy (0 if unknown). */
    public int remainingBeds(String hospitalId) {
        return bedCapacity.getOrDefault(hospitalId, 0) - occupancyOf(hospitalId);
    }

    /** Admit one patient; occupancy never exceeds capacity (callers check remainingBeds). */
    public void admit(String hospitalId) {
        occupancy.merge(hospitalId, 1, Integer::sum);
    }

    /** Release one patient (floored at 0). */
    public void release(String hospitalId) {
        occupancy.computeIfPresent(hospitalId, (k, v) -> Math.max(0, v - 1));
    }

    /** Mark a patient as having been transferred once (transfer-loop guard). */
    public void markTransferred(String buildingId) {
        transferred.add(buildingId);
    }

    public boolean wasTransferred(String buildingId) {
        return transferred.contains(buildingId);
    }

    // --- Fire (Task 12a). A building ignites at most once; fires last BURN_DURATION ticks. ---

    /** Ignite a building at {@code tick}; no-op if it has ever ignited before. */
    public void ignite(String buildingId, long tick) {
        igniteTick.putIfAbsent(buildingId, tick);
    }

    /** True once a building has ever caught fire (still burning or already burned out). */
    public boolean hasIgnited(String buildingId) {
        return igniteTick.containsKey(buildingId);
    }

    /** True while a building is actively on fire: ignited and within BURN_DURATION of ignition. */
    public boolean isBurning(String buildingId, long tick) {
        Long t = igniteTick.get(buildingId);
        return t != null && tick >= t && tick - t < BURN_DURATION;
    }

    public void markExtinguished(String buildingId) {
        extinguished.add(buildingId);
    }

    public boolean isExtinguished(String buildingId) {
        return extinguished.contains(buildingId);
    }
}
