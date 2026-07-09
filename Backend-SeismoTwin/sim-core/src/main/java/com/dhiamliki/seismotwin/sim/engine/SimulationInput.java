package com.dhiamliki.seismotwin.sim.engine;

import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.World;

/**
 * Scenario parameters the engine needs to start a run: the world, the run horizon, and the
 * main-shock quake ({@code epicenter}, {@code magnitude} on the Richter scale ~4.0–8.0,
 * {@code depthKm} > 0).
 */
public record SimulationInput(World world, int horizonMinutes,
                              Coord epicenter, double magnitude, double depthKm) {

    public static final int DEFAULT_HORIZON_MINUTES = 120;

    public SimulationInput {
        if (depthKm <= 0) {
            throw new IllegalArgumentException("depthKm must be > 0");
        }
    }

    /** Convenience factory using the default horizon. */
    public static SimulationInput of(World world, Coord epicenter, double magnitude, double depthKm) {
        return new SimulationInput(world, DEFAULT_HORIZON_MINUTES, epicenter, magnitude, depthKm);
    }
}
