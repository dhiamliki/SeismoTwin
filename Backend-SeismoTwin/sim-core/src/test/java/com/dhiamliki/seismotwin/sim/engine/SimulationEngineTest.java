package com.dhiamliki.seismotwin.sim.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.World;

class SimulationEngineTest {

    private static final Coord EPICENTER = new Coord(35.7643, 10.8113);

    private static World emptyWorld() {
        return new World("Test", List.of(), List.of(), List.of(), List.of());
    }

    @Test
    void determinism() {
        SimulationInput input = new SimulationInput(emptyWorld(), 30, EPICENTER, 6.0, 10.0);
        SimulationEngine engine = new SimulationEngine();

        List<SimEvent> a = engine.run(input, 42);
        List<SimEvent> b = engine.run(input, 42);

        assertEquals(a.size(), b.size());
        assertEquals(a, b);
    }

    @Test
    void structure() {
        int horizon = 10;
        SimulationInput input = new SimulationInput(emptyWorld(), horizon, EPICENTER, 6.0, 10.0);

        List<SimEvent> log = new SimulationEngine().run(input, 42);

        SimEvent first = log.get(0);
        assertEquals(SimEventType.SIMULATION_STARTED, first.type());
        assertEquals(0L, first.tick());

        assertEquals(SimEventType.SIMULATION_ENDED, log.get(log.size() - 1).type());

        List<SimEvent> ticks = log.stream().filter(e -> e.type() == SimEventType.TICK_COMPLETED).toList();
        assertEquals(horizon + 1, ticks.size());
        for (int i = 0; i < ticks.size(); i++) {
            assertEquals((long) i, ticks.get(i).tick());
        }
        assertTrue(ticks.get(0).tick() < ticks.get(ticks.size() - 1).tick());
    }
}
