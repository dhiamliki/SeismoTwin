package com.dhiamliki.seismotwin.sim.engine.rule;

import java.util.Map;
import java.util.Random;

import com.dhiamliki.seismotwin.sim.engine.EventCollector;
import com.dhiamliki.seismotwin.sim.engine.TickRule;
import com.dhiamliki.seismotwin.sim.engine.WorldState;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.Coord;

/**
 * Ground-motion (first) tick stage. The main shock is instantaneous: at tick 0 it assigns
 * each building a shaking intensity and emits one {@code SHAKING} event; later ticks are
 * no-ops (aftershocks are a future task). Fully deterministic — no RNG.
 *
 * <p>Attenuation model (Modified-Mercalli-like, closed form):
 * <pre>
 *   epicentralDistanceKm = haversine(epicenter, buildingPosition) / 1000
 *   R                    = sqrt(epicentralDistanceKm^2 + depthKm^2)   // hypocentral distance
 *   I                    = C1*magnitude - C2*ln(R) - C3               // clamped to [0, 12]
 * </pre>
 * Monotonic by construction: higher magnitude raises I; larger distance raises R and lowers I.
 * Constants are illustrative, not calibrated to a specific region.
 */
public final class ShakingRule implements TickRule {

    private static final double C1 = 1.5;   // magnitude weight
    private static final double C2 = 1.3;   // distance (log) attenuation
    private static final double C3 = 1.0;   // baseline offset
    private static final double MIN_INTENSITY = 0.0;
    private static final double MAX_INTENSITY = 12.0;
    private static final double EARTH_RADIUS_M = 6_371_000.0;

    @Override
    public void apply(WorldState state, long tick, Random rng, EventCollector collector) {
        if (tick != 0) {
            return; // main shock is instantaneous; no aftershocks yet
        }
        Coord epicenter = state.epicenter();
        for (Building building : state.buildings()) {
            double distanceMeters = haversine(epicenter, state.positionOf(building));
            double intensity = intensity(distanceMeters, state.magnitude(), state.depthKm());
            state.setIntensity(building.id(), intensity);
            collector.emit(SimEvent.of(0, SimEventType.SHAKING, Map.of(
                    "buildingId", building.id(),
                    "intensity", intensity,
                    "distanceMeters", distanceMeters)));
        }
    }

    private static double intensity(double epicentralDistanceMeters, double magnitude, double depthKm) {
        double epicentralKm = epicentralDistanceMeters / 1000.0;
        double r = Math.sqrt(epicentralKm * epicentralKm + depthKm * depthKm);
        double i = C1 * magnitude - C2 * Math.log(r) - C3;
        return Math.max(MIN_INTENSITY, Math.min(MAX_INTENSITY, i));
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
