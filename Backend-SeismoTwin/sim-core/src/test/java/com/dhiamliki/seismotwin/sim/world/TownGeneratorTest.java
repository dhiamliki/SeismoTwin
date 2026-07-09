package com.dhiamliki.seismotwin.sim.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TownGeneratorTest {

    @Test
    void determinismTest() {
        Coord center = new Coord(35.7643, 10.8113); // Monastir
        World a = TownGenerator.generate(42, center);
        World b = TownGenerator.generate(42, center);
        assertEquals(a, b);
    }
}
