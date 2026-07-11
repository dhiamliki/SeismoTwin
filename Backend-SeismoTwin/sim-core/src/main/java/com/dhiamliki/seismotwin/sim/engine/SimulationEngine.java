package com.dhiamliki.seismotwin.sim.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;

import com.dhiamliki.seismotwin.sim.engine.rule.CascadeRule;
import com.dhiamliki.seismotwin.sim.engine.rule.DamageRule;
import com.dhiamliki.seismotwin.sim.engine.rule.DispatchRule;
import com.dhiamliki.seismotwin.sim.engine.rule.FireRule;
import com.dhiamliki.seismotwin.sim.engine.rule.HospitalRule;
import com.dhiamliki.seismotwin.sim.engine.rule.ShakingRule;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;

/**
 * Deterministic, event-sourced tick engine. Runs a fixed-order pipeline of {@link TickRule}s
 * over a {@link WorldState} and returns the ordered event log.
 *
 * <p>Determinism contract: same {@code (input, seed)} produces an identical event log.
 * One seeded {@link Random} is created per run and threaded through every rule; rule order
 * is the registration order and never changes within a run.
 */
public final class SimulationEngine {

    private final List<TickRule> rules;

    /** Engine with the standard tick pipeline in fixed order (ground motion first). */
    public SimulationEngine() {
        this(List.of(new ShakingRule(), new DamageRule(), new CascadeRule(), new DispatchRule(),
                new HospitalRule(), new FireRule()));
    }

    /** Engine running {@code rules} in the given fixed order every tick. */
    public SimulationEngine(List<TickRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public List<SimEvent> run(SimulationInput input, long seed) {
        Random rng = new Random(seed);
        WorldState state = new WorldState(input.world(), input.epicenter(), input.magnitude(), input.depthKm());
        List<SimEvent> log = new ArrayList<>();
        EventCollector collector = log::add;

        log.add(SimEvent.of(0, SimEventType.SIMULATION_STARTED,
                Map.of("horizonMinutes", input.horizonMinutes())));

        for (long tick = 0; tick <= input.horizonMinutes(); tick++) {
            for (TickRule rule : rules) {
                rule.apply(state, tick, rng, collector);
            }
            log.add(SimEvent.of(tick, SimEventType.TICK_COMPLETED));
        }

        log.add(SimEvent.of(input.horizonMinutes(), SimEventType.SIMULATION_ENDED));
        return List.copyOf(log);
    }
}
