package com.dhiamliki.seismotwin.sim.engine;

import java.util.Random;

/**
 * One stage of the tick pipeline. Future stages (ground motion, damage, cascade, routing,
 * hospital) each implement this and are registered with the engine in a fixed order.
 *
 * <p>All randomness must come from the supplied {@code rng} to preserve determinism.
 */
@FunctionalInterface
public interface TickRule {

    /**
     * Apply this rule for one tick.
     *
     * @param state     the mutable world state
     * @param tick      current tick (0-based simulated minute)
     * @param rng       the single seeded RNG threaded through the whole run
     * @param collector sink for events this rule emits
     */
    void apply(WorldState state, long tick, Random rng, EventCollector collector);
}
