package com.dhiamliki.seismotwin.sim.engine;

/**
 * A scheduled/completed ambulance arrival: an ambulance dispatched to {@code buildingId}
 * heads to {@code hospitalId}, taking {@code travelMinutes}, arriving at {@code etaTick}.
 * Task 8 (hospital capacity) consumes the completed arrivals.
 */
public record AmbulanceArrival(String buildingId, String hospitalId, double travelMinutes, long etaTick) {
}
