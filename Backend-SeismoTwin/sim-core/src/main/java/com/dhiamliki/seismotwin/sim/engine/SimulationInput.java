package com.dhiamliki.seismotwin.sim.engine;

import com.dhiamliki.seismotwin.sim.world.World;

/**
 * Scenario parameters the engine needs to start a run. Quake parameters (epicenter,
 * magnitude, depth) arrive in a later task; they are intentionally absent here.
 */
public record SimulationInput(World world, int horizonMinutes) {

    public static final int DEFAULT_HORIZON_MINUTES = 120;

    public static SimulationInput of(World world) {
        return new SimulationInput(world, DEFAULT_HORIZON_MINUTES);
    }
}
