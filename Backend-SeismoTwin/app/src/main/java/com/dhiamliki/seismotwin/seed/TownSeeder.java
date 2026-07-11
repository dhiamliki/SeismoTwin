package com.dhiamliki.seismotwin.seed;

import java.util.HashMap;
import java.util.Map;

import java.util.List;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.PrecisionModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.dhiamliki.seismotwin.persistence.BuildingEntity;
import com.dhiamliki.seismotwin.persistence.CityEntity;
import com.dhiamliki.seismotwin.persistence.CityRepository;
import com.dhiamliki.seismotwin.persistence.HospitalEntity;
import com.dhiamliki.seismotwin.persistence.RoadEdgeEntity;
import com.dhiamliki.seismotwin.persistence.RoadNodeEntity;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.Hospital;
import com.dhiamliki.seismotwin.sim.world.RoadEdge;
import com.dhiamliki.seismotwin.sim.world.RoadNode;
import com.dhiamliki.seismotwin.sim.world.TownGenerator;
import com.dhiamliki.seismotwin.sim.world.World;

/**
 * Seeds one city on first boot. Idempotent: does nothing if a city exists. The source is
 * chosen by {@code seismotwin.city-source} ({@code osm} = real Monastir import, {@code
 * procedural} = TownGenerator); switching sources requires a clean reseed (docker compose
 * down -v). Either way it produces a sim-core {@link World} persisted via one entity mapping.
 */
@Component
public class TownSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(TownSeeder.class);
    private static final long FIXED_SEED = 42L;
    private static final Coord MONASTIR = new Coord(35.7643, 10.8113);

    private final CityRepository cities;
    private final OsmCityImporter osmImporter;
    private final String citySource;
    private final GeometryFactory gf = new GeometryFactory(new PrecisionModel(), 4326);

    public TownSeeder(CityRepository cities, OsmCityImporter osmImporter,
                      @Value("${seismotwin.city-source:osm}") String citySource) {
        this.cities = cities;
        this.osmImporter = osmImporter;
        this.citySource = citySource;
    }

    @Override
    @Transactional
    public void run(String... args) {
        if (cities.count() > 0) {
            log.info("City already present; skipping seed.");
            return;
        }

        boolean procedural = "procedural".equalsIgnoreCase(citySource);
        World world = procedural ? TownGenerator.generate(FIXED_SEED, MONASTIR) : osmImporter.importWorld();
        log.info("Seeding from city-source='{}' ({})", citySource, procedural ? "TownGenerator" : "OSM import");
        CityEntity city = new CityEntity(world.cityName());

        Map<String, Coord> nodeCoords = new HashMap<>();
        for (RoadNode n : world.nodes()) {
            nodeCoords.put(n.id(), n.coord());
            city.getNodes().add(new RoadNodeEntity(city, n.id(), point(n.coord())));
        }
        for (Building b : world.buildings()) {
            city.getBuildings().add(new BuildingEntity(
                    city, b.id(), b.type(), b.yearBuilt(), b.floors(), b.population(),
                    polygon(b.footprint()), point(b.coord()), b.heightMeters()));
        }
        for (RoadEdge e : world.edges()) {
            LineString line = gf.createLineString(new Coordinate[]{
                    coordinate(nodeCoords.get(e.fromNodeId())),
                    coordinate(nodeCoords.get(e.toNodeId()))
            });
            city.getEdges().add(new RoadEdgeEntity(
                    city, e.id(), e.fromNodeId(), e.toNodeId(), e.lengthMeters(), e.isBridge(), line));
        }
        for (Hospital h : world.hospitals()) {
            city.getHospitals().add(new HospitalEntity(city, h.id(), h.beds(), h.icuBeds(), point(h.coord())));
        }

        cities.save(city);
        log.info("Seeded city '{}': {} buildings, {} nodes, {} edges, {} hospitals",
                city.getName(), world.buildings().size(), world.nodes().size(),
                world.edges().size(), world.hospitals().size());
    }

    private Point point(Coord c) {
        return gf.createPoint(coordinate(c));
    }

    /** Build a Polygon from a closed footprint ring (first==last); null if empty. */
    private Polygon polygon(List<Coord> ring) {
        if (ring == null || ring.size() < 4) {
            return null;
        }
        Coordinate[] cs = new Coordinate[ring.size()];
        for (int i = 0; i < ring.size(); i++) {
            cs[i] = coordinate(ring.get(i));
        }
        return gf.createPolygon(cs);
    }

    private static Coordinate coordinate(Coord c) {
        return new Coordinate(c.lon(), c.lat()); // GeoJSON/PostGIS order: x=lon, y=lat
    }
}
