package com.dhiamliki.seismotwin.sim.engine.rule;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.dhiamliki.seismotwin.sim.engine.SimulationEngine;
import com.dhiamliki.seismotwin.sim.engine.SimulationInput;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.BuildingType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.DamageState;
import com.dhiamliki.seismotwin.sim.world.World;

class DamageRuleTest {

    private static final Coord EPICENTER = new Coord(35.7643, 10.8113);

    private static Building building(String id, BuildingType type, int yearBuilt, double latOffset) {
        return new Building(id, new Coord(EPICENTER.lat() + latOffset, EPICENTER.lon()), type, yearBuilt, 5, 100);
    }

    @Test
    void determinism() {
        World world = new World("Test", List.of(
                building("a", BuildingType.WOOD, 1965, 0.0),
                building("b", BuildingType.STEEL, 2018, 0.02),
                building("c", BuildingType.BRICK, 1980, 0.05),
                building("d", BuildingType.CONCRETE, 2005, 0.08)),
                List.of(), List.of(), List.of());
        SimulationInput input = new SimulationInput(world, 20, EPICENTER, 6.5, 8.0);
        SimulationEngine engine = new SimulationEngine();

        List<SimEvent> first = engine.run(input, 42);
        List<SimEvent> second = engine.run(input, 42);

        assertEquals(first, second);
    }

    @Test
    void monotonicVulnerability() {
        double intensity = 10.0;
        Building oldWood = building("wood", BuildingType.WOOD, 1960, 0.0);
        Building newSteel = building("steel", BuildingType.STEEL, 2020, 0.0);

        DamageRule rule = new DamageRule();
        double woodCollapse = rule.damageDistribution(oldWood, intensity)[DamageState.COLLAPSED.ordinal()];
        double steelCollapse = rule.damageDistribution(newSteel, intensity)[DamageState.COLLAPSED.ordinal()];

        assertTrue(woodCollapse >= steelCollapse,
                "old WOOD collapse mass " + woodCollapse + " should be >= new STEEL " + steelCollapse);
    }
}
