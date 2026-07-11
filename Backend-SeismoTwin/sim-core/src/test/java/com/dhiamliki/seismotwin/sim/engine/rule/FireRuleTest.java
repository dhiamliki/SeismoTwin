package com.dhiamliki.seismotwin.sim.engine.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.dhiamliki.seismotwin.sim.engine.SimulationEngine;
import com.dhiamliki.seismotwin.sim.engine.SimulationInput;
import com.dhiamliki.seismotwin.sim.engine.WorldState;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.BuildingType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.RoadEdge;
import com.dhiamliki.seismotwin.sim.world.RoadNode;
import com.dhiamliki.seismotwin.sim.world.World;

class FireRuleTest {

    private static final Coord EPICENTER = new Coord(35.7643, 10.8113);
    private static final int HORIZON = 60; // >> BURN_DURATION so early fires all burn out in-run

    /** A tight cluster of old WOOD buildings (all within fire-spread reach) at the epicenter. */
    private static World town() {
        RoadNode n0 = new RoadNode("n0", new Coord(35.7643, 10.8113));
        RoadNode n1 = new RoadNode("n1", new Coord(35.7653, 10.8123));
        RoadEdge e0 = new RoadEdge("e0", "n0", "n1", 500, false);
        List<Building> buildings = List.of(
                new Building("b0", new Coord(35.76430, 10.81130), BuildingType.WOOD, 1955, 3, 60),
                new Building("b1", new Coord(35.76432, 10.81132), BuildingType.WOOD, 1955, 3, 60),
                new Building("b2", new Coord(35.76428, 10.81128), BuildingType.WOOD, 1955, 3, 60),
                new Building("b3", new Coord(35.76434, 10.81127), BuildingType.WOOD, 1955, 3, 60),
                new Building("b4", new Coord(35.76427, 10.81133), BuildingType.WOOD, 1955, 3, 60));
        return new World("Fire", buildings, List.of(n0, n1), List.of(e0), List.of());
    }

    @Test
    void determinism() {
        SimulationInput input = new SimulationInput(town(), HORIZON, EPICENTER, 8.0, 3.0);
        SimulationEngine engine = new SimulationEngine();

        List<SimEvent> first = engine.run(input, 42);
        List<SimEvent> second = engine.run(input, 42);

        assertEquals(first, second);
    }

    @Test
    void spreadAndBurnoutSanity() {
        SimulationInput input = new SimulationInput(town(), HORIZON, EPICENTER, 8.0, 3.0);
        List<SimEvent> log = new SimulationEngine().run(input, 42);

        List<SimEvent> starts = log.stream()
                .filter(e -> e.type() == SimEventType.FIRE_STARTED)
                .toList();
        assertTrue(starts.size() >= 1, "a strong quake should start at least one fire");

        // No building ignites twice.
        Set<String> ignited = new HashSet<>();
        for (SimEvent s : starts) {
            String id = (String) s.payload().get("buildingId");
            assertTrue(ignited.add(id), "building " + id + " ignited more than once");
        }

        // Every fire with time to run its course emits FIRE_EXTINGUISHED exactly BURN_DURATION
        // ticks after it ignited.
        for (SimEvent s : starts) {
            String id = (String) s.payload().get("buildingId");
            long igniteTick = s.tick();
            long outTick = igniteTick + WorldState.BURN_DURATION;
            if (outTick > HORIZON) {
                continue; // ignited too late to burn out within the run
            }
            boolean extinguished = log.stream().anyMatch(e ->
                    e.type() == SimEventType.FIRE_EXTINGUISHED
                            && id.equals(e.payload().get("buildingId"))
                            && e.tick() == outTick);
            assertTrue(extinguished,
                    "building " + id + " ignited at t" + igniteTick + " should extinguish at t" + outTick);
        }
    }
}
