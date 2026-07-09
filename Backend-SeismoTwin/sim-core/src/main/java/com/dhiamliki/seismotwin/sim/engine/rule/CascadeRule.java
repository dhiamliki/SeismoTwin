package com.dhiamliki.seismotwin.sim.engine.rule;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.dhiamliki.seismotwin.sim.engine.EventCollector;
import com.dhiamliki.seismotwin.sim.engine.TickRule;
import com.dhiamliki.seismotwin.sim.engine.WorldState;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.DamageState;
import com.dhiamliki.seismotwin.sim.world.RoadEdge;
import com.dhiamliki.seismotwin.sim.world.RoadNode;

/**
 * Structural cascade (third) tick stage — runs after {@link DamageRule}. Two tick-0
 * mechanisms; later ticks are no-ops (delayed secondary collapses are a future task).
 *
 * <ol>
 *   <li><b>Collapse blocks adjacent roads.</b> Every building in {@code COLLAPSED} state
 *       blocks road edges whose nearest point lies within {@link #COLLAPSE_BLOCK_RADIUS_M}
 *       (~30&nbsp;m of debris reach) of the building. Each edge blocks at most once; the
 *       first collapsed building (in world order) that reaches it is recorded as the cause.
 *       Emits {@code ROAD_BLOCKED} (edgeId, causeBuildingId, distanceMeters).</li>
 *   <li><b>Bridge failure.</b> Each {@code isBridge} edge fails with a logistic probability
 *       in its local shaking intensity (proxy: the max building intensity within
 *       {@link #BRIDGE_CONTEXT_RADIUS_M} of the bridge midpoint, else the nearest building's
 *       intensity). Failure is sampled with the passed-in seeded RNG; higher intensity →
 *       higher probability (monotonic). A failed bridge is blocked and emits
 *       {@code BRIDGE_FAILED} (edgeId, intensity, probability).</li>
 * </ol>
 *
 * <p>Events are emitted in ascending {@code edgeId} order (ROAD_BLOCKED first, then
 * BRIDGE_FAILED) and one RNG draw is taken per bridge in that fixed order, so logs are
 * reproducible.
 */
public final class CascadeRule implements TickRule {

    /** Debris reach: a collapsed building blocks edges within this distance. */
    private static final double COLLAPSE_BLOCK_RADIUS_M = 30.0;
    /** Radius around a bridge midpoint used to gather its intensity proxy. */
    private static final double BRIDGE_CONTEXT_RADIUS_M = 300.0;
    private static final double BRIDGE_I50 = 8.0;        // intensity at 50% failure
    private static final double BRIDGE_STEEPNESS = 1.0;  // logistic slope
    private static final double METERS_PER_DEGREE = 111_320.0;
    private static final double EARTH_RADIUS_M = 6_371_000.0;

    @Override
    public void apply(WorldState state, long tick, Random rng, EventCollector collector) {
        if (tick != 0) {
            return;
        }
        Map<String, Coord> nodeCoords = new HashMap<>();
        for (RoadNode n : state.world().nodes()) {
            nodeCoords.put(n.id(), n.coord());
        }
        List<RoadEdge> edges = state.world().edges();

        blockAdjacentToCollapses(state, edges, nodeCoords, collector);
        failBridges(state, edges, nodeCoords, rng, collector);
    }

    // --- Mechanism 1: collapse debris blocks nearby edges -------------------------------

    private void blockAdjacentToCollapses(WorldState state, List<RoadEdge> edges,
                                          Map<String, Coord> nodeCoords, EventCollector collector) {
        // edgeId -> [causeBuildingId, distanceMeters], claimed by first collapsed building.
        Map<String, Object[]> claims = new LinkedHashMap<>();
        for (Building building : state.buildings()) {
            if (state.damageStateOf(building.id()).orElse(DamageState.SAFE) != DamageState.COLLAPSED) {
                continue;
            }
            Coord pos = state.positionOf(building);
            for (RoadEdge edge : edges) {
                if (claims.containsKey(edge.id())) {
                    continue; // already claimed; each edge blocks at most once
                }
                Coord a = nodeCoords.get(edge.fromNodeId());
                Coord b = nodeCoords.get(edge.toNodeId());
                if (a == null || b == null) {
                    continue;
                }
                double dist = distancePointToSegmentMeters(pos, a, b);
                if (dist <= COLLAPSE_BLOCK_RADIUS_M) {
                    claims.put(edge.id(), new Object[]{building.id(), dist});
                }
            }
        }
        claims.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> {
                    state.blockEdge(e.getKey());
                    collector.emit(SimEvent.of(0, SimEventType.ROAD_BLOCKED, Map.of(
                            "edgeId", e.getKey(),
                            "causeBuildingId", e.getValue()[0],
                            "distanceMeters", e.getValue()[1])));
                });
    }

    // --- Mechanism 2: bridge failure ----------------------------------------------------

    private void failBridges(WorldState state, List<RoadEdge> edges, Map<String, Coord> nodeCoords,
                             Random rng, EventCollector collector) {
        edges.stream()
                .filter(RoadEdge::isBridge)
                .sorted((x, y) -> x.id().compareTo(y.id()))
                .forEach(bridge -> {
                    Coord a = nodeCoords.get(bridge.fromNodeId());
                    Coord b = nodeCoords.get(bridge.toNodeId());
                    Coord mid = (a == null || b == null) ? null
                            : new Coord((a.lat() + b.lat()) / 2, (a.lon() + b.lon()) / 2);
                    double intensity = bridgeIntensity(state, mid);
                    double probability = failureProbability(intensity);
                    double u = rng.nextDouble(); // always draw to keep the RNG sequence stable
                    if (u < probability && !state.isEdgeBlocked(bridge.id())) {
                        state.blockEdge(bridge.id());
                        collector.emit(SimEvent.of(0, SimEventType.BRIDGE_FAILED, Map.of(
                                "edgeId", bridge.id(),
                                "intensity", intensity,
                                "probability", probability)));
                    }
                });
    }

    /** Max building intensity within the context radius of the midpoint, else the nearest. */
    private double bridgeIntensity(WorldState state, Coord midpoint) {
        if (midpoint == null) {
            return 0.0;
        }
        double maxWithinRadius = -1.0;
        double nearestIntensity = 0.0;
        double nearestDist = Double.MAX_VALUE;
        for (Building building : state.buildings()) {
            double intensity = state.intensityOf(building.id()).orElse(0.0);
            double dist = haversine(midpoint, state.positionOf(building));
            if (dist <= BRIDGE_CONTEXT_RADIUS_M) {
                maxWithinRadius = Math.max(maxWithinRadius, intensity);
            }
            if (dist < nearestDist) {
                nearestDist = dist;
                nearestIntensity = intensity;
            }
        }
        return maxWithinRadius >= 0.0 ? maxWithinRadius : nearestIntensity;
    }

    private static double failureProbability(double intensity) {
        return 1.0 / (1.0 + Math.exp(-BRIDGE_STEEPNESS * (intensity - BRIDGE_I50)));
    }

    // --- Geometry (local equirectangular projection in meters; town-scale accuracy) -----

    private static double distancePointToSegmentMeters(Coord p, Coord a, Coord b) {
        double mPerLon = METERS_PER_DEGREE * Math.cos(Math.toRadians(p.lat()));
        // Point p as the origin; A and B relative to it, in meters.
        double ax = (a.lon() - p.lon()) * mPerLon, ay = (a.lat() - p.lat()) * METERS_PER_DEGREE;
        double bx = (b.lon() - p.lon()) * mPerLon, by = (b.lat() - p.lat()) * METERS_PER_DEGREE;
        double dx = bx - ax, dy = by - ay;
        double len2 = dx * dx + dy * dy;
        double t = len2 == 0 ? 0 : -(ax * dx + ay * dy) / len2;
        t = Math.max(0, Math.min(1, t));
        double cx = ax + t * dx, cy = ay + t * dy;
        return Math.hypot(cx, cy);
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
