package com.dhiamliki.seismotwin.sim.engine.routing;

import java.util.List;

/** A shortest path: the ordered node ids and the total travel time in minutes. */
public record RouteResult(List<String> path, double travelMinutes) {
}
