package com.dhiamliki.seismotwin.seed;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.BuildingType;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.Hospital;
import com.dhiamliki.seismotwin.sim.world.RoadEdge;
import com.dhiamliki.seismotwin.sim.world.RoadNode;
import com.dhiamliki.seismotwin.sim.world.World;

/**
 * Imports a committed OSM extract (bundled on the classpath at {@code /osm/<city-name>.json} —
 * see app/pom.xml, which bundles all {@code data/*.json}) into a pure sim-core {@link World},
 * identical in shape to what {@code TownGenerator} yields so the rest of the pipeline is
 * unchanged. Which file is loaded is chosen by {@code seismotwin.city-name} (tunis | monastir).
 *
 * <p>OSM gives real geometry (footprints, centroids, heights, road graph, hospital points) but
 * not structural attributes. Those are synthesized <b>deterministically</b>: each element seeds
 * its own {@link Random} from its id, so reruns produce an identical World.
 */
@Component
public class OsmCityImporter {

    private static final long SEED_BASE = 42L;
    private static final double FLOOR_HEIGHT_M = 3.0;

    private final ObjectMapper mapper = new ObjectMapper();
    private final String resource;

    public OsmCityImporter(@Value("${seismotwin.city-name:tunis}") String cityName) {
        this.resource = "/osm/" + cityName.trim().toLowerCase() + ".json";
    }

    public World importWorld() {
        JsonNode root;
        try (InputStream in = getClass().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource " + resource
                        + " (check seismotwin.city-name; regenerate with scripts/osm/extract.mjs and rebuild)");
            }
            root = mapper.readTree(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read " + resource, e);
        }

        String cityName = root.path("cityName").asText("Monastir");
        List<Building> buildings = importBuildings(root.path("buildings"));
        List<RoadNode> nodes = importNodes(root.path("roadNodes"));
        List<RoadEdge> edges = importEdges(root.path("roadEdges"));
        List<Hospital> hospitals = importHospitals(root.path("hospitals"));
        return new World(cityName, buildings, nodes, edges, hospitals);
    }

    private static List<Building> importBuildings(JsonNode arr) {
        List<Building> out = new ArrayList<>(arr.size());
        for (JsonNode b : arr) {
            String id = b.path("id").asText();
            Random rng = new Random(seedFor(id));

            List<Coord> footprint = ring(b.path("footprint"));
            Coord centroid = coord(b.path("centroid"));

            // Height/floors kept consistent: derive floors from a real height, else pick floors
            // and derive the height from them.
            Double height = b.hasNonNull("heightMeters") ? b.get("heightMeters").asDouble() : null;
            int floors;
            if (height != null) {
                floors = Math.max(1, (int) Math.round(height / FLOOR_HEIGHT_M));
            } else {
                floors = 1 + rng.nextInt(8); // 1..8
                height = floors * FLOOR_HEIGHT_M;
            }

            BuildingType type = weightedType(rng);
            int yearBuilt = 1950 + rng.nextInt(71); // 1950..2020
            double area = footprintAreaM2(footprint, centroid);
            int population = (int) Math.max(1,
                    Math.round(floors * area * 0.05 * (0.8 + rng.nextDouble() * 0.4)));

            out.add(new Building(id, centroid, type, yearBuilt, floors, population, footprint, height));
        }
        return out;
    }

    private static List<RoadNode> importNodes(JsonNode arr) {
        List<RoadNode> out = new ArrayList<>(arr.size());
        for (JsonNode n : arr) {
            out.add(new RoadNode(n.path("id").asText(),
                    new Coord(n.path("lat").asDouble(), n.path("lon").asDouble())));
        }
        return out;
    }

    private static List<RoadEdge> importEdges(JsonNode arr) {
        List<RoadEdge> out = new ArrayList<>(arr.size());
        for (JsonNode e : arr) {
            out.add(new RoadEdge(e.path("id").asText(), e.path("fromNodeId").asText(),
                    e.path("toNodeId").asText(), e.path("lengthMeters").asDouble(),
                    e.path("isBridge").asBoolean(false)));
        }
        return out;
    }

    private static List<Hospital> importHospitals(JsonNode arr) {
        List<Hospital> out = new ArrayList<>(arr.size());
        for (JsonNode h : arr) {
            String id = h.path("id").asText();
            Random rng = new Random(seedFor(id));
            int beds = 120 + rng.nextInt(281);   // 120..400
            int icuBeds = 10 + rng.nextInt(31);   // 10..40
            out.add(new Hospital(id, coord(h.path("centroid")), beds, icuBeds));
        }
        return out;
    }

    // ---- helpers ----

    private static long seedFor(String id) {
        return SEED_BASE * 1_000_003L + id.hashCode();
    }

    private static BuildingType weightedType(Random rng) {
        double u = rng.nextDouble();
        if (u < 0.45) return BuildingType.CONCRETE;
        if (u < 0.75) return BuildingType.BRICK;
        if (u < 0.90) return BuildingType.STEEL;
        return BuildingType.WOOD;
    }

    /** A [lon,lat] pair -> sim-core (lat, lon) {@link Coord}. */
    private static Coord coord(JsonNode pair) {
        return new Coord(pair.get(1).asDouble(), pair.get(0).asDouble());
    }

    /** Array of [lon,lat] pairs -> closed ring of {@link Coord}s. */
    private static List<Coord> ring(JsonNode arr) {
        List<Coord> out = new ArrayList<>(arr.size());
        for (JsonNode p : arr) {
            out.add(coord(p));
        }
        return out;
    }

    /** Planar footprint area (m^2) via equirectangular projection around the centroid + shoelace. */
    private static double footprintAreaM2(List<Coord> ring, Coord centroid) {
        if (ring.size() < 4) {
            return 0.0;
        }
        double r = 6_371_000.0;
        double cos = Math.cos(Math.toRadians(centroid.lat()));
        double a = 0.0;
        for (int i = 0; i < ring.size() - 1; i++) {
            Coord p = ring.get(i);
            Coord q = ring.get(i + 1);
            double x1 = Math.toRadians(p.lon()) * r * cos;
            double y1 = Math.toRadians(p.lat()) * r;
            double x2 = Math.toRadians(q.lon()) * r * cos;
            double y2 = Math.toRadians(q.lat()) * r;
            a += x1 * y2 - x2 * y1;
        }
        return Math.abs(a) / 2.0;
    }
}
