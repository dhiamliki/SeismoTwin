package com.dhiamliki.seismotwin.sim.world;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Procedural town generator. Pure, deterministic: {@code generate(seed, center)}
 * with the same arguments produces an equal {@link World} every time. A single
 * seeded {@link Random} is the only source of randomness.
 */
public final class TownGenerator {

    private static final double EARTH_RADIUS_M = 6_371_000.0;
    private static final int BUILDING_COUNT = 30;
    private static final int NODE_COUNT = 12;
    private static final double SPREAD_M = 1_200.0;

    private TownGenerator() {
    }

    public static World generate(long seed, Coord center) {
        Random rng = new Random(seed);

        List<Building> buildings = new ArrayList<>(BUILDING_COUNT);
        BuildingType[] types = BuildingType.values();
        for (int i = 0; i < BUILDING_COUNT; i++) {
            Coord coord = scatter(center, SPREAD_M, rng);
            BuildingType type = types[rng.nextInt(types.length)];
            int yearBuilt = 1960 + rng.nextInt(65);           // 1960..2024
            int floors = 1 + rng.nextInt(12);                 // 1..12
            int population = floors * (8 + rng.nextInt(23));   // scaled by floors
            double halfW = 4.0 + rng.nextDouble() * 6.0;       // 4..10 m half-width
            double halfH = 4.0 + rng.nextDouble() * 6.0;       // 4..10 m half-depth
            List<Coord> footprint = rectangle(coord, halfW, halfH);
            double heightMeters = floors * 3.0;
            buildings.add(new Building("b" + i, coord, type, yearBuilt, floors, population, footprint, heightMeters));
        }

        List<RoadNode> nodes = new ArrayList<>(NODE_COUNT);
        for (int i = 0; i < NODE_COUNT; i++) {
            nodes.add(new RoadNode("n" + i, scatter(center, SPREAD_M, rng)));
        }

        List<RoadEdge> edges = new ArrayList<>();
        Set<String> pairs = new HashSet<>();
        int edgeId = 0;
        // Spanning tree: connect each node to a random earlier one -> guaranteed connected.
        for (int i = 1; i < NODE_COUNT; i++) {
            int j = rng.nextInt(i);
            edges.add(edge(edgeId++, nodes.get(i), nodes.get(j), false));
            pairs.add(pairKey(i, j));
        }
        // A few extra edges for realism (redundant loops).
        int extra = NODE_COUNT / 2;
        for (int k = 0; k < extra; k++) {
            int a = rng.nextInt(NODE_COUNT);
            int b = rng.nextInt(NODE_COUNT);
            if (a == b || !pairs.add(pairKey(a, b))) {
                continue;
            }
            edges.add(edge(edgeId++, nodes.get(a), nodes.get(b), false));
        }
        // Mark one edge as a bridge.
        RoadEdge b0 = edges.get(rng.nextInt(edges.size()));
        // rebuild that edge as a bridge in place, preserving order
        int bridgeIdx = edges.indexOf(b0);
        edges.set(bridgeIdx, new RoadEdge(b0.id(), b0.fromNodeId(), b0.toNodeId(), b0.lengthMeters(), true));

        if (!isConnected(nodes, edges)) {
            throw new IllegalStateException("Generated road graph is not connected");
        }

        List<Hospital> hospitals = new ArrayList<>(2);
        for (int i = 0; i < 2; i++) {
            Coord coord = scatter(center, SPREAD_M, rng);
            int beds = 120 + rng.nextInt(281);   // 120..400
            int icuBeds = 10 + rng.nextInt(31);   // 10..40
            hospitals.add(new Hospital("h" + i, coord, beds, icuBeds));
        }

        return new World("Monastir", buildings, nodes, edges, hospitals);
    }

    private static RoadEdge edge(int id, RoadNode from, RoadNode to, boolean bridge) {
        double length = haversine(from.coord(), to.coord());
        return new RoadEdge("e" + id, from.id(), to.id(), length, bridge);
    }

    /** Small axis-aligned rectangular footprint around {@code c}, as a closed ring (first==last). */
    private static List<Coord> rectangle(Coord c, double halfWmeters, double halfHmeters) {
        double dLat = Math.toDegrees(halfHmeters / EARTH_RADIUS_M);
        double dLon = Math.toDegrees(halfWmeters / (EARTH_RADIUS_M * Math.cos(Math.toRadians(c.lat()))));
        double s = c.lat() - dLat, n = c.lat() + dLat, w = c.lon() - dLon, e = c.lon() + dLon;
        return List.of(
                new Coord(s, w), new Coord(s, e), new Coord(n, e), new Coord(n, w), new Coord(s, w));
    }

    /** Random point within {@code radiusM} of {@code center}, uniform over the disk. */
    private static Coord scatter(Coord center, double radiusM, Random rng) {
        double angle = rng.nextDouble() * 2.0 * Math.PI;
        double dist = radiusM * Math.sqrt(rng.nextDouble());
        double dLat = (dist * Math.cos(angle)) / EARTH_RADIUS_M;
        double dLon = (dist * Math.sin(angle)) / (EARTH_RADIUS_M * Math.cos(Math.toRadians(center.lat())));
        return new Coord(center.lat() + Math.toDegrees(dLat), center.lon() + Math.toDegrees(dLon));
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

    private static String pairKey(int a, int b) {
        return Math.min(a, b) + "-" + Math.max(a, b);
    }

    private static boolean isConnected(List<RoadNode> nodes, List<RoadEdge> edges) {
        if (nodes.isEmpty()) {
            return true;
        }
        Map<String, List<String>> adj = new HashMap<>();
        for (RoadNode n : nodes) {
            adj.put(n.id(), new ArrayList<>());
        }
        for (RoadEdge e : edges) {
            adj.get(e.fromNodeId()).add(e.toNodeId());
            adj.get(e.toNodeId()).add(e.fromNodeId());
        }
        Set<String> seen = new HashSet<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        String start = nodes.get(0).id();
        queue.add(start);
        seen.add(start);
        while (!queue.isEmpty()) {
            for (String next : adj.get(queue.poll())) {
                if (seen.add(next)) {
                    queue.add(next);
                }
            }
        }
        return seen.size() == nodes.size();
    }
}
