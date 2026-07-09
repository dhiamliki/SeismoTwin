package com.dhiamliki.seismotwin.sim.world;

public record Building(String id, Coord coord, BuildingType type, int yearBuilt, int floors, int population) {
}
