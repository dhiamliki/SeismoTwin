package com.dhiamliki.seismotwin.sim.world;

public record RoadEdge(String id, String fromNodeId, String toNodeId, double lengthMeters, boolean isBridge) {
}
