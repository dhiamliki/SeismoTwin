package com.dhiamliki.seismotwin.sim.engine.routing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.Predicate;

import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.RoadEdge;
import com.dhiamliki.seismotwin.sim.world.RoadNode;
import com.dhiamliki.seismotwin.sim.world.World;

/**
 * Immutable routable road graph. Built from {@link RoadNode}s and {@link RoadEdge}s,
 * excluding any edge the supplied predicate reports as blocked (collapse debris / failed
 * bridge). Edges are undirected; edge weight is travel time in minutes =
 * {@code lengthMeters / AMBULANCE_SPEED_M_PER_MIN}.
 *
 * <p>Shortest paths use Dijkstra (non-negative weights). The priority queue orders by
 * (distance, nodeId) and relaxations update only on strictly-smaller cost, so the settled
 * distances and reconstructed path are fully deterministic — no RNG.
 */
public final class RouteGraph {

    /** Assumed ambulance speed: ~30 km/h urban emergency response. */
    public static final double AMBULANCE_SPEED_M_PER_MIN = 500.0;

    private static final double EARTH_RADIUS_M = 6_371_000.0;

    private record Arc(String to, double minutes) {
    }

    private final Map<String, Coord> nodeCoords;
    private final Map<String, List<Arc>> adjacency;

    private RouteGraph(Map<String, Coord> nodeCoords, Map<String, List<Arc>> adjacency) {
        this.nodeCoords = nodeCoords;
        this.adjacency = adjacency;
    }

    public static RouteGraph build(World world, Predicate<String> edgeBlocked) {
        Map<String, Coord> coords = new HashMap<>();
        Map<String, List<Arc>> adj = new HashMap<>();
        for (RoadNode n : world.nodes()) {
            coords.put(n.id(), n.coord());
            adj.put(n.id(), new ArrayList<>());
        }
        for (RoadEdge e : world.edges()) {
            if (edgeBlocked.test(e.id())) {
                continue; // impassable this run
            }
            if (!adj.containsKey(e.fromNodeId()) || !adj.containsKey(e.toNodeId())) {
                continue;
            }
            double minutes = e.lengthMeters() / AMBULANCE_SPEED_M_PER_MIN;
            adj.get(e.fromNodeId()).add(new Arc(e.toNodeId(), minutes));
            adj.get(e.toNodeId()).add(new Arc(e.fromNodeId(), minutes));
        }
        return new RouteGraph(coords, adj);
    }

    /** Nearest node to a position (great-circle), ties broken by ascending node id. */
    public String nearestNode(Coord c) {
        String best = null;
        double bestDist = Double.MAX_VALUE;
        for (Map.Entry<String, Coord> e : nodeCoords.entrySet()) {
            double d = haversine(c, e.getValue());
            if (d < bestDist || (d == bestDist && (best == null || e.getKey().compareTo(best) < 0))) {
                bestDist = d;
                best = e.getKey();
            }
        }
        return best;
    }

    public Optional<RouteResult> shortestPath(String source, String target) {
        if (!adjacency.containsKey(source) || !adjacency.containsKey(target)) {
            return Optional.empty();
        }
        Map<String, Double> dist = new HashMap<>();
        Map<String, String> prev = new HashMap<>();
        Set<String> settled = new HashSet<>();
        PriorityQueue<String> pq = new PriorityQueue<>((x, y) -> {
            int c = Double.compare(dist.getOrDefault(x, Double.MAX_VALUE), dist.getOrDefault(y, Double.MAX_VALUE));
            return c != 0 ? c : x.compareTo(y);
        });
        dist.put(source, 0.0);
        pq.add(source);

        while (!pq.isEmpty()) {
            String u = pq.poll();
            if (!settled.add(u)) {
                continue;
            }
            if (u.equals(target)) {
                break;
            }
            for (Arc arc : adjacency.get(u)) {
                double nd = dist.get(u) + arc.minutes();
                if (nd < dist.getOrDefault(arc.to(), Double.MAX_VALUE)) {
                    dist.put(arc.to(), nd);
                    prev.put(arc.to(), u);
                    pq.add(arc.to());
                }
            }
        }

        if (!settled.contains(target)) {
            return Optional.empty();
        }
        List<String> path = new ArrayList<>();
        for (String at = target; at != null; at = prev.get(at)) {
            path.add(at);
        }
        Collections.reverse(path);
        return Optional.of(new RouteResult(path, dist.get(target)));
    }

    private static double haversine(Coord a, Coord b) {
        double dLat = Math.toRadians(b.lat() - a.lat());
        double dLon = Math.toRadians(b.lon() - a.lon());
        double lat1 = Math.toRadians(a.lat());
        double lat2 = Math.toRadians(b.lat());
        double h = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.sin(dLon / 2) * Math.sin(dLon / 2) * Math.cos(lat1) * Math.cos(lat2);
        return 2 * EARTH_RADIUS_M * Math.asin(Math.min(1.0, Math.sqrt(h)));
    }
}
