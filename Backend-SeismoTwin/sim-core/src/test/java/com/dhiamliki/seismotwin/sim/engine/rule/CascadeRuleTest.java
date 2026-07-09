package com.dhiamliki.seismotwin.sim.engine.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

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

class CascadeRuleTest {

    private static final Coord EPICENTER = new Coord(35.7643, 10.8113);

    /** A small town: 4 nodes, 3 edges (one a bridge), fragile old buildings sitting on edges. */
    private static World town() {
        RoadNode n0 = new RoadNode("n0", new Coord(35.7643, 10.8113));
        RoadNode n1 = new RoadNode("n1", new Coord(35.7653, 10.8123));
        RoadNode n2 = new RoadNode("n2", new Coord(35.7633, 10.8103));
        RoadNode n3 = new RoadNode("n3", new Coord(35.7663, 10.8133));

        RoadEdge e0 = edge("e0", n0, n1, false);
        RoadEdge e1 = edge("e1", n0, n2, false);
        RoadEdge e2 = edge("e2", n1, n3, true); // bridge

        List<Building> buildings = List.of(
                onMidpoint("b0", n0, n1, 1960),
                onMidpoint("b1", n0, n2, 1962),
                onMidpoint("b2", n1, n3, 1958));

        return new World("Test", buildings, List.of(n0, n1, n2, n3), List.of(e0, e1, e2), List.of());
    }

    private static RoadEdge edge(String id, RoadNode a, RoadNode b, boolean bridge) {
        return new RoadEdge(id, a.id(), b.id(), 0, bridge);
    }

    private static Building onMidpoint(String id, RoadNode a, RoadNode b, int yearBuilt) {
        Coord mid = new Coord((a.coord().lat() + b.coord().lat()) / 2, (a.coord().lon() + b.coord().lon()) / 2);
        return new Building(id, mid, BuildingType.WOOD, yearBuilt, 4, 80);
    }

    @Test
    void determinism() {
        SimulationInput input = new SimulationInput(town(), 15, EPICENTER, 8.0, 3.0);
        SimulationEngine engine = new SimulationEngine();

        List<SimEvent> first = engine.run(input, 42);
        List<SimEvent> second = engine.run(input, 42);

        assertEquals(first, second);
    }

    @Test
    void cascadeSanity() {
        WorldState state = new WorldState(town(), EPICENTER, 8.0, 3.0);
        Random rng = new Random(42);
        List<SimEvent> events = new ArrayList<>();

        new ShakingRule().apply(state, 0, rng, events::add);
        new DamageRule().apply(state, 0, rng, events::add);
        new CascadeRule().apply(state, 0, rng, events::add);

        long roadBlocked = events.stream().filter(e -> e.type() == SimEventType.ROAD_BLOCKED).count();
        assertTrue(roadBlocked >= 1, "strong quake should block at least one road");

        // Every ROAD_BLOCKED / BRIDGE_FAILED event's edge is queryable as blocked on WorldState.
        events.stream()
                .filter(e -> e.type() == SimEventType.ROAD_BLOCKED || e.type() == SimEventType.BRIDGE_FAILED)
                .forEach(e -> assertTrue(state.isEdgeBlocked((String) e.payload().get("edgeId"))));
    }
}
