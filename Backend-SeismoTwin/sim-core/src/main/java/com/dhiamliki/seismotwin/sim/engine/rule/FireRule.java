package com.dhiamliki.seismotwin.sim.engine.rule;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.dhiamliki.seismotwin.sim.engine.EventCollector;
import com.dhiamliki.seismotwin.sim.engine.TickRule;
import com.dhiamliki.seismotwin.sim.engine.WorldState;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.BuildingType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.DamageState;

/**
 * Fire spread (final) tick stage — appended after {@link HospitalRule}; fire does not yet feed
 * any other rule. Unlike the tick-0 structural rules this one spans the whole run:
 *
 * <ol>
 *   <li><b>Burn-out:</b> a building whose fire has burned for {@link WorldState#BURN_DURATION}
 *       ticks stops burning and emits {@code FIRE_EXTINGUISHED} (once).</li>
 *   <li><b>Spread:</b> each currently-burning building may ignite non-burning buildings within
 *       {@link #SPREAD_RADIUS_M}; probability scales with proximity (closer = higher) and the
 *       neighbour's {@link #flammability(BuildingType) flammability}. Emits {@code FIRE_STARTED}
 *       (cause {@code SPREAD}, with {@code sourceBuildingId}).</li>
 *   <li><b>Ignition:</b> from tick 0 onward, a not-yet-ignited {@code MAJOR}/{@code COLLAPSED}
 *       building self-ignites with {@link #P_IGNITE} × flammability. Emits {@code FIRE_STARTED}
 *       (cause {@code IGNITION}).</li>
 * </ol>
 *
 * <p>Deterministic: buildings are processed in ascending id order every tick, spread sources are
 * snapshotted before any new ignition, and only the passed-in seeded RNG is used — one draw per
 * eligible (source,neighbour) spread attempt then one per ignition candidate, in that fixed
 * order. A building ignites at most once and never re-ignites after burning out.
 */
public final class FireRule implements TickRule {

    /** Per-tick base ignition probability for a heavily-damaged building (× flammability). */
    private static final double P_IGNITE = 0.55;
    /** Base spread probability at zero distance (× proximity falloff × flammability). */
    private static final double P_SPREAD = 0.60;
    /** Fire jumps to neighbours whose centroid is within this reach. */
    private static final double SPREAD_RADIUS_M = 40.0;
    private static final double EARTH_RADIUS_M = 6_371_000.0;

    /** Relative ease of catching fire by construction type. WOOD highest, STEEL lowest. */
    private static double flammability(BuildingType type) {
        return switch (type) {
            case WOOD -> 1.0;
            case BRICK -> 0.5;
            case CONCRETE -> 0.2;
            case STEEL -> 0.15;
        };
    }

    @Override
    public void apply(WorldState state, long tick, Random rng, EventCollector collector) {
        List<Building> buildings = state.buildings().stream()
                .sorted(Comparator.comparing(Building::id))
                .toList();

        // 1. Burn-out (before spread so a just-expired fire cannot spread this tick).
        for (Building b : buildings) {
            if (state.hasIgnited(b.id()) && !state.isExtinguished(b.id()) && !state.isBurning(b.id(), tick)) {
                state.markExtinguished(b.id());
                collector.emit(SimEvent.of(tick, SimEventType.FIRE_EXTINGUISHED, Map.of(
                        "buildingId", b.id(),
                        "tick", tick)));
            }
        }

        // Snapshot the buildings burning at the start of this tick — the spread sources.
        List<Building> burning = buildings.stream()
                .filter(b -> state.isBurning(b.id(), tick))
                .toList();

        // 2. Spread from each burning source to nearby not-yet-ignited buildings.
        for (Building src : burning) {
            Coord from = state.positionOf(src);
            for (Building nb : buildings) {
                if (nb.id().equals(src.id()) || state.hasIgnited(nb.id())) {
                    continue;
                }
                double dist = haversine(from, state.positionOf(nb));
                if (dist > SPREAD_RADIUS_M) {
                    continue;
                }
                double p = P_SPREAD * (1.0 - dist / SPREAD_RADIUS_M) * flammability(nb.type());
                if (rng.nextDouble() < p) {
                    state.ignite(nb.id(), tick);
                    collector.emit(SimEvent.of(tick, SimEventType.FIRE_STARTED, Map.of(
                            "buildingId", nb.id(),
                            "tick", tick,
                            "cause", "SPREAD",
                            "sourceBuildingId", src.id())));
                }
            }
        }

        // 3. Primary ignition: heavily-damaged buildings self-ignite (once).
        for (Building b : buildings) {
            if (state.hasIgnited(b.id())) {
                continue;
            }
            DamageState ds = state.damageStateOf(b.id()).orElse(DamageState.SAFE);
            if (ds != DamageState.MAJOR && ds != DamageState.COLLAPSED) {
                continue;
            }
            double p = P_IGNITE * flammability(b.type());
            if (rng.nextDouble() < p) {
                state.ignite(b.id(), tick);
                collector.emit(SimEvent.of(tick, SimEventType.FIRE_STARTED, Map.of(
                        "buildingId", b.id(),
                        "tick", tick,
                        "cause", "IGNITION")));
            }
        }
    }

    private static double haversine(Coord a, Coord b) {
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLon = Math.toRadians(b.lon() - a.lon());
        double lat1 = Math.toRadians(a.lat());
        double lat2 = Math.toRadians(b.lat());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.sin(dLon / 2) * Math.sin(dLon / 2) * Math.cos(lat1) * Math.cos(lat2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1.0, Math.sqrt(h)));
    }
}
