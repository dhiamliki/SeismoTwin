package com.dhiamliki.seismotwin.sim.engine.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.dhiamliki.seismotwin.sim.engine.SimulationEngine;
import com.dhiamliki.seismotwin.sim.engine.SimulationInput;
import com.dhiamliki.seismotwin.sim.engine.WorldState;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.BuildingType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.World;

class ShakingRuleTest {

    private static final Coord EPICENTER = new Coord(35.7643, 10.8113);

    private static Building building(String id, Coord coord) {
        return new Building(id, coord, BuildingType.CONCRETE, 2000, 5, 100);
    }

    private static World worldWith(Building... buildings) {
        return new World("Test", List.of(buildings), List.of(), List.of(), List.of());
    }

    @Test
    void attenuation() {
        Building near = building("near", EPICENTER);
        Building far = building("far", new Coord(EPICENTER.lat() + 0.5, EPICENTER.lon() + 0.5));

        // Same quake: nearer building shakes strictly harder than the far one.
        WorldState state = new WorldState(worldWith(near, far), EPICENTER, 6.0, 10.0);
        new ShakingRule().apply(state, 0, new Random(0), e -> { });
        double nearI = state.intensityOf("near").orElseThrow();
        double farI = state.intensityOf("far").orElseThrow();
        assertTrue(nearI > farI, "near intensity " + nearI + " should exceed far " + farI);

        // Fixed building: raising magnitude raises intensity.
        WorldState weak = new WorldState(worldWith(near), EPICENTER, 5.0, 10.0);
        WorldState strong = new WorldState(worldWith(near), EPICENTER, 7.0, 10.0);
        new ShakingRule().apply(weak, 0, new Random(0), e -> { });
        new ShakingRule().apply(strong, 0, new Random(0), e -> { });
        assertTrue(strong.intensityOf("near").orElseThrow() > weak.intensityOf("near").orElseThrow());
    }

    @Test
    void determinism() {
        SimulationInput input = new SimulationInput(
                worldWith(building("a", EPICENTER),
                          building("b", new Coord(EPICENTER.lat() + 0.1, EPICENTER.lon()))),
                20, EPICENTER, 6.5, 8.0);
        SimulationEngine engine = new SimulationEngine();

        List<SimEvent> a = engine.run(input, 42);
        List<SimEvent> b = engine.run(input, 42);

        assertEquals(a, b);
    }
}
