package com.dhiamliki.seismotwin.sim.event;

/**
 * Kinds of simulation event. Lifecycle kinds exist today; later tick stages add more
 * (SHAKING, DAMAGE, ROAD_BLOCKED, ...) without touching {@link SimEvent}.
 */
public enum SimEventType {
    SIMULATION_STARTED,
    SHAKING,
    DAMAGE,
    ROAD_BLOCKED,
    BRIDGE_FAILED,
    DISPATCH,
    ARRIVAL,
    UNREACHABLE,
    ADMITTED,
    HOSPITAL_FULL,
    TRANSFER,
    DECEASED,
    TICK_COMPLETED,
    SIMULATION_ENDED
}
