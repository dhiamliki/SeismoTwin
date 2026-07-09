package com.dhiamliki.seismotwin.sim.engine.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.dhiamliki.seismotwin.sim.engine.SimulationEngine;
import com.dhiamliki.seismotwin.sim.engine.SimulationInput;
import com.dhiamliki.seismotwin.sim.engine.routing.RouteGraph;
import com.dhiamliki.seismotwin.sim.engine.routing.RouteResult;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.BuildingType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.Hospital;
import com.dhiamliki.seismotwin.sim.world.RoadEdge;
import com.dhiamliki.seismotwin.sim.world.RoadNode;
import com.dhiamliki.seismotwin.sim.world.World;

class DispatchRuleTest {

    private static final Coord EPICENTER = new Coord(35.7643, 10.8113);

    /** Full town: nodes on/near edges, fragile buildings, one hospital — for the engine run. */
    private static World town() {
        RoadNode n0 = new RoadNode("n0", new Coord(35.7643, 10.8113));
        RoadNode n1 = new RoadNode("n1", new Coord(35.7653, 10.8123));
        RoadNode n2 = new RoadNode("n2", new Coord(35.7663, 10.8133));
        RoadEdge e0 = new RoadEdge("e0", "n0", "n1", 500, false);
        RoadEdge e1 = new RoadEdge("e1", "n1", "n2", 500, false);
        List<Building> buildings = List.of(
                new Building("b0", n0.coord(), BuildingType.WOOD, 1960, 4, 80),
                new Building("b1", n1.coord(), BuildingType.WOOD, 1962, 4, 80));
        List<Hospital> hospitals = List.of(new Hospital("h0", n2.coord(), 200, 20));
        return new World("Test", buildings, List.of(n0, n1, n2), List.of(e0, e1), hospitals);
    }

    @Test
    void determinism() {
        SimulationInput input = new SimulationInput(town(), 30, EPICENTER, 8.0, 3.0);
        SimulationEngine engine = new SimulationEngine();

        List<SimEvent> first = engine.run(input, 42);
        List<SimEvent> second = engine.run(input, 42);

        assertEquals(first, second);
    }

    @Test
    void routingAvoidsBlocks() {
        // Diamond: n0 -> n1 -> n3 (short) OR n0 -> n2 -> n3 (long). Block the short leg's
        // edge and the route must take the strictly longer detour.
        RoadNode n0 = new RoadNode("n0", new Coord(35.760, 10.810));
        RoadNode n1 = new RoadNode("n1", new Coord(35.761, 10.810));
        RoadNode n2 = new RoadNode("n2", new Coord(35.760, 10.820));
        RoadNode n3 = new RoadNode("n3", new Coord(35.761, 10.820));
        RoadEdge shortA = new RoadEdge("short_a", "n0", "n1", 100, false);
        RoadEdge shortB = new RoadEdge("short_b", "n1", "n3", 100, false);
        RoadEdge longA = new RoadEdge("long_a", "n0", "n2", 900, false);
        RoadEdge longB = new RoadEdge("long_b", "n2", "n3", 900, false);
        World world = new World("Test",
                List.of(), List.of(n0, n1, n2, n3), List.of(shortA, shortB, longA, longB), List.of());

        RouteGraph open = RouteGraph.build(world, id -> false);
        RouteGraph blocked = RouteGraph.build(world, "short_b"::equals);

        double openTime = open.shortestPath("n0", "n3").orElseThrow().travelMinutes();
        RouteResult detour = blocked.shortestPath("n0", "n3").orElseThrow();

        assertTrue(detour.travelMinutes() > openTime, "blocked route must be strictly longer");
        assertTrue(!detour.path().contains("n1"), "detour must not traverse the blocked short leg");

        // Fully cutting n3 off makes it unreachable.
        RouteGraph cut = RouteGraph.build(world, id -> id.equals("short_b") || id.equals("long_b"));
        Optional<RouteResult> none = cut.shortestPath("n0", "n3");
        assertTrue(none.isEmpty(), "with both inbound edges blocked, target is unreachable");
    }
}
