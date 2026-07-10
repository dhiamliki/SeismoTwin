package com.dhiamliki.seismotwin.sim.engine.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.dhiamliki.seismotwin.sim.engine.SimulationEngine;
import com.dhiamliki.seismotwin.sim.engine.SimulationInput;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.BuildingType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.Hospital;
import com.dhiamliki.seismotwin.sim.world.RoadEdge;
import com.dhiamliki.seismotwin.sim.world.RoadNode;
import com.dhiamliki.seismotwin.sim.world.World;

class HospitalRuleTest {

    private static final Coord EPICENTER = new Coord(35.7600, 10.8100);

    /**
     * Overflow town: six fragile buildings clustered at n0 next to a one-bed hospital h0,
     * with a roomy hospital h1 two hops down the road. A strong shallow quake at the cluster
     * collapses the buildings, so demand at the nearest hospital (h0) far exceeds its beds.
     */
    private static World overflowTown() {
        RoadNode n0 = new RoadNode("n0", new Coord(35.7600, 10.8100));
        RoadNode n1 = new RoadNode("n1", new Coord(35.7650, 10.8150));
        RoadNode n2 = new RoadNode("n2", new Coord(35.7700, 10.8200));
        RoadEdge e0 = new RoadEdge("e0", "n0", "n1", 500, false);
        RoadEdge e1 = new RoadEdge("e1", "n1", "n2", 500, false);
        List<Building> buildings = List.of(
                new Building("b0", n0.coord(), BuildingType.WOOD, 1955, 3, 60),
                new Building("b1", n0.coord(), BuildingType.WOOD, 1955, 3, 60),
                new Building("b2", n0.coord(), BuildingType.WOOD, 1955, 3, 60),
                new Building("b3", n0.coord(), BuildingType.WOOD, 1955, 3, 60),
                new Building("b4", n0.coord(), BuildingType.WOOD, 1955, 3, 60),
                new Building("b5", n0.coord(), BuildingType.WOOD, 1955, 3, 60));
        List<Hospital> hospitals = List.of(
                new Hospital("h0", n0.coord(), 1, 0),    // tiny hospital right at the cluster
                new Hospital("h1", n2.coord(), 10, 2));  // roomy hospital down the road
        return new World("Overflow", buildings, List.of(n0, n1, n2), List.of(e0, e1), hospitals);
    }

    @Test
    void determinism() {
        SimulationInput input = new SimulationInput(overflowTown(), 30, EPICENTER, 8.0, 3.0);
        SimulationEngine engine = new SimulationEngine();

        List<SimEvent> first = engine.run(input, 42);
        List<SimEvent> second = engine.run(input, 42);

        assertEquals(first, second);
    }

    @Test
    void overflowTransfersOrDeceasedAndNeverExceedsCapacity() {
        SimulationInput input = new SimulationInput(overflowTown(), 30, EPICENTER, 8.0, 3.0);
        List<SimEvent> log = new SimulationEngine().run(input, 42);

        long overflowOutcomes = log.stream()
                .filter(e -> e.type() == SimEventType.TRANSFER || e.type() == SimEventType.DECEASED)
                .count();
        assertTrue(overflowOutcomes >= 1,
                "demand exceeding the nearest hospital's beds must cause a TRANSFER or DECEASED");

        // Any TRANSFER must go to a hospital that had capacity (h1), never back to full h0.
        log.stream().filter(e -> e.type() == SimEventType.TRANSFER).forEach(e ->
                assertTrue("h1".equals(e.payload().get("toHospitalId")),
                        "transfers must target the hospital with capacity"));

        // Replay ADMITTED and assert occupancy never exceeds capacity at any hospital.
        Map<String, Integer> capacity = Map.of("h0", 1, "h1", 10);
        Map<String, Integer> occupancy = new HashMap<>();
        for (SimEvent e : log) {
            if (e.type() == SimEventType.ADMITTED) {
                String hid = (String) e.payload().get("hospitalId");
                int next = occupancy.merge(hid, 1, Integer::sum);
                assertTrue(next <= capacity.get(hid),
                        "occupancy at " + hid + " (" + next + ") exceeded capacity " + capacity.get(hid));
            }
        }
    }
}
