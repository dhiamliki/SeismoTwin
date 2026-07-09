package com.dhiamliki.seismotwin.sim.engine.rule;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import com.dhiamliki.seismotwin.sim.engine.AmbulanceArrival;
import com.dhiamliki.seismotwin.sim.engine.EventCollector;
import com.dhiamliki.seismotwin.sim.engine.TickRule;
import com.dhiamliki.seismotwin.sim.engine.WorldState;
import com.dhiamliki.seismotwin.sim.engine.routing.RouteGraph;
import com.dhiamliki.seismotwin.sim.engine.routing.RouteResult;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.DamageState;
import com.dhiamliki.seismotwin.sim.world.Hospital;

/**
 * Emergency-routing (fourth) tick stage — runs after {@link CascadeRule}. Unlike the
 * earlier rules this one spans ticks: it dispatches at tick 0 and realises arrivals later.
 *
 * <ul>
 *   <li><b>Demand:</b> buildings whose damage is {@code MAJOR} or {@code COLLAPSED} each
 *       need one ambulance.</li>
 *   <li><b>Tick 0:</b> build the routable graph over the <i>damaged</i> network (blocked
 *       edges excluded), snap the building and each hospital to their nearest road node,
 *       and assign the hospital with the least travel time. Emit {@code DISPATCH}
 *       (buildingId, hospitalId, etaTick, travelMinutes) and schedule the arrival for
 *       {@code etaTick = ceil(travelMinutes)}. If no hospital is reachable, emit
 *       {@code UNREACHABLE} (buildingId, hospitalId = nearest by straight-line) and schedule
 *       nothing.</li>
 *   <li><b>Every tick:</b> realise arrivals whose {@code etaTick} equals the current tick,
 *       emitting {@code ARRIVAL} (buildingId, hospitalId, travelMinutes) and recording them
 *       on {@link WorldState} for Task 8.</li>
 * </ul>
 *
 * <p>Deterministic: demand buildings and hospitals are processed in id order, path-cost ties
 * are broken by ascending hospitalId, arrivals are emitted in buildingId order. No RNG.
 */
public final class DispatchRule implements TickRule {

    @Override
    public void apply(WorldState state, long tick, Random rng, EventCollector collector) {
        if (tick == 0) {
            dispatch(state, collector);
        }
        for (AmbulanceArrival a : state.collectArrivalsDue(tick)) {
            collector.emit(SimEvent.of(tick, SimEventType.ARRIVAL, Map.of(
                    "buildingId", a.buildingId(),
                    "hospitalId", a.hospitalId(),
                    "travelMinutes", a.travelMinutes())));
        }
    }

    private void dispatch(WorldState state, EventCollector collector) {
        RouteGraph graph = RouteGraph.build(state.world(), state::isEdgeBlocked);
        List<Hospital> hospitals = state.world().hospitals().stream()
                .sorted(Comparator.comparing(Hospital::id))
                .toList();
        List<Building> demand = state.buildings().stream()
                .filter(b -> {
                    DamageState ds = state.damageStateOf(b.id()).orElse(DamageState.SAFE);
                    return ds == DamageState.MAJOR || ds == DamageState.COLLAPSED;
                })
                .sorted(Comparator.comparing(Building::id))
                .toList();

        for (Building building : demand) {
            if (hospitals.isEmpty()) {
                continue;
            }
            String sourceNode = graph.nearestNode(state.positionOf(building));
            Hospital best = null;
            RouteResult bestRoute = null;
            for (Hospital hospital : hospitals) { // already id-sorted -> ties favour lower id
                String targetNode = graph.nearestNode(hospital.coord());
                Optional<RouteResult> route = graph.shortestPath(sourceNode, targetNode);
                if (route.isPresent() && (bestRoute == null || route.get().travelMinutes() < bestRoute.travelMinutes())) {
                    best = hospital;
                    bestRoute = route.get();
                }
            }

            if (best == null) {
                Hospital attempted = nearestByStraightLine(hospitals, state.positionOf(building));
                collector.emit(SimEvent.of(0, SimEventType.UNREACHABLE, Map.of(
                        "buildingId", building.id(),
                        "hospitalId", attempted.id())));
                continue;
            }

            long etaTick = (long) Math.ceil(bestRoute.travelMinutes());
            state.scheduleArrival(new AmbulanceArrival(building.id(), best.id(), bestRoute.travelMinutes(), etaTick));
            collector.emit(SimEvent.of(0, SimEventType.DISPATCH, Map.of(
                    "buildingId", building.id(),
                    "hospitalId", best.id(),
                    "etaTick", etaTick,
                    "travelMinutes", bestRoute.travelMinutes())));
        }
    }

    private static Hospital nearestByStraightLine(List<Hospital> hospitals, Coord from) {
        Hospital nearest = null;
        double nearestDist = Double.MAX_VALUE;
        for (Hospital h : hospitals) {
            double d = haversine(from, h.coord());
            if (d < nearestDist) {
                nearestDist = d;
                nearest = h;
            }
        }
        return nearest;
    }

    private static double haversine(Coord a, Coord b) {
        double r = 6_371_000.0;
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLon = Math.toRadians(b.lon() - a.lon());
        double lat1 = Math.toRadians(a.lat());
        double lat2 = Math.toRadians(b.lat());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.sin(dLon / 2) * Math.sin(dLon / 2) * Math.cos(lat1) * Math.cos(lat2);
        return 2 * r * Math.asin(Math.min(1.0, Math.sqrt(h)));
    }
}
