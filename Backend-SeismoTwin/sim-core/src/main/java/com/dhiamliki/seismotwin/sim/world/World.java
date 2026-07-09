package com.dhiamliki.seismotwin.sim.world;

import java.util.List;

public record World(String cityName, List<Building> buildings, List<RoadNode> nodes,
                    List<RoadEdge> edges, List<Hospital> hospitals) {
}
