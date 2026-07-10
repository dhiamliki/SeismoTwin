package com.dhiamliki.seismotwin.sim.engine.rule;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

import com.dhiamliki.seismotwin.sim.engine.AmbulanceArrival;
import com.dhiamliki.seismotwin.sim.engine.EventCollector;
import com.dhiamliki.seismotwin.sim.engine.TickRule;
import com.dhiamliki.seismotwin.sim.engine.WorldState;
import com.dhiamliki.seismotwin.sim.engine.routing.RouteGraph;
import com.dhiamliki.seismotwin.sim.engine.routing.RouteResult;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.Hospital;

/**
 * Hospital-capacity (fifth, final M1) tick stage — runs after {@link DispatchRule}. It
 * consumes ambulance arrivals as they land over ticks (the {@link WorldState} arrivals seam)
 * and admits each patient to its destination hospital, spilling over when beds run out.
 *
 * <p>Per arriving patient (destination = the hospital the ambulance was routed to):
 * <ul>
 *   <li><b>Free bed:</b> admit → {@code occupancy++} → emit {@code ADMITTED}.</li>
 *   <li><b>Full:</b> emit {@code HOSPITAL_FULL} once per (hospital, tick). Then, if the
 *       patient has not been transferred before, find the nearest hospital <i>with</i>
 *       capacity by travel time on the damaged graph and emit {@code TRANSFER}, scheduling
 *       the onward arrival at that ETA (reusing the arrival seam). If none is reachable/has
 *       capacity, or the patient was already transferred once, emit {@code DECEASED}.</li>
 * </ul>
 *
 * <p>Deterministic by construction: arrivals are processed in ascending buildingId order,
 * hospital ties broken by lower hospitalId, no RNG used. Occupancy can never exceed capacity
 * because admission is gated on {@link WorldState#remainingBeds(String)}.
 */
public final class HospitalRule implements TickRule {

    /** A found transfer target: which hospital, and how long the onward trip takes. */
    private record Transfer(String hospitalId, double travelMinutes) {
    }

    @Override
    public void apply(WorldState state, long tick, Random rng, EventCollector collector) {
        List<AmbulanceArrival> due = state.arrivals().stream()
                .filter(a -> a.etaTick() == tick)
                .sorted(Comparator.comparing(AmbulanceArrival::buildingId))
                .toList();
        if (due.isEmpty()) {
            return;
        }

        Set<String> fullReported = new HashSet<>(); // HOSPITAL_FULL once per hospital this tick
        RouteGraph graph = null;                    // built lazily, only if a transfer is needed

        for (AmbulanceArrival a : due) {
            String dest = a.hospitalId();

            if (state.remainingBeds(dest) > 0) {
                state.admit(dest);
                collector.emit(SimEvent.of(tick, SimEventType.ADMITTED, Map.of(
                        "buildingId", a.buildingId(),
                        "hospitalId", dest)));
                continue;
            }

            if (fullReported.add(dest)) {
                collector.emit(SimEvent.of(tick, SimEventType.HOSPITAL_FULL, Map.of(
                        "hospitalId", dest)));
            }

            if (state.wasTransferred(a.buildingId())) { // transfer cap (once) reached
                collector.emit(SimEvent.of(tick, SimEventType.DECEASED, Map.of(
                        "buildingId", a.buildingId(),
                        "reason", "transfer cap reached; no bed available")));
                continue;
            }

            if (graph == null) {
                graph = RouteGraph.build(state.world(), state::isEdgeBlocked);
            }
            Optional<Transfer> target = nearestWithCapacity(state, graph, dest);
            if (target.isEmpty()) {
                collector.emit(SimEvent.of(tick, SimEventType.DECEASED, Map.of(
                        "buildingId", a.buildingId(),
                        "reason", "no hospital with capacity reachable")));
                continue;
            }

            Transfer t = target.get();
            long etaTick = tick + Math.max(1L, (long) Math.ceil(t.travelMinutes())); // always a future tick
            state.markTransferred(a.buildingId());
            state.scheduleArrival(new AmbulanceArrival(a.buildingId(), t.hospitalId(), t.travelMinutes(), etaTick));
            collector.emit(SimEvent.of(tick, SimEventType.TRANSFER, Map.of(
                    "buildingId", a.buildingId(),
                    "fromHospitalId", dest,
                    "toHospitalId", t.hospitalId(),
                    "travelMinutes", t.travelMinutes())));
        }
    }

    /** Nearest hospital (by travel time on the damaged graph) that still has a free bed. */
    private static Optional<Transfer> nearestWithCapacity(WorldState state, RouteGraph graph, String fromHospitalId) {
        Coord fromCoord = hospitalCoord(state, fromHospitalId);
        String sourceNode = graph.nearestNode(fromCoord);
        List<Hospital> candidates = state.world().hospitals().stream()
                .filter(h -> !h.id().equals(fromHospitalId))
                .filter(h -> state.remainingBeds(h.id()) > 0)
                .sorted(Comparator.comparing(Hospital::id)) // id-sorted -> ties favour lower id
                .toList();

        Hospital best = null;
        double bestMinutes = Double.MAX_VALUE;
        for (Hospital h : candidates) {
            Optional<RouteResult> route = graph.shortestPath(sourceNode, graph.nearestNode(h.coord()));
            if (route.isPresent() && route.get().travelMinutes() < bestMinutes) {
                best = h;
                bestMinutes = route.get().travelMinutes();
            }
        }
        return best == null ? Optional.empty() : Optional.of(new Transfer(best.id(), bestMinutes));
    }

    private static Coord hospitalCoord(WorldState state, String hospitalId) {
        return state.world().hospitals().stream()
                .filter(h -> h.id().equals(hospitalId))
                .findFirst()
                .orElseThrow()
                .coord();
    }
}
