package com.dhiamliki.seismotwin.simulation;

import java.util.ArrayList;
import java.util.List;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.springframework.stereotype.Component;

import com.dhiamliki.seismotwin.persistence.BuildingEntity;
import com.dhiamliki.seismotwin.persistence.CityEntity;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.Hospital;
import com.dhiamliki.seismotwin.sim.world.RoadEdge;
import com.dhiamliki.seismotwin.sim.world.RoadNode;
import com.dhiamliki.seismotwin.sim.world.World;

/**
 * Boundary translation: persisted JPA entities -> pure sim-core {@link World}. The engine
 * only ever sees plain domain objects (the same shape {@code TownGenerator} produces),
 * never a JPA entity. This is the reverse of {@code TownSeeder}'s domain -> entity mapping.
 *
 * <p>Callers must invoke this inside an open transaction: the city's collections are lazy.
 */
@Component
public class WorldAssembler {

    public World assemble(CityEntity city) {
        List<Building> buildings = city.getBuildings().stream()
                .map(WorldAssembler::toBuilding)
                .toList();
        List<RoadNode> nodes = city.getNodes().stream()
                .map(n -> new RoadNode(n.getExtId(), coord(n.getGeom())))
                .toList();
        List<RoadEdge> edges = city.getEdges().stream()
                .map(e -> new RoadEdge(e.getExtId(), e.getFromNodeId(), e.getToNodeId(),
                        e.getLengthMeters(), e.isBridge()))
                .toList();
        List<Hospital> hospitals = city.getHospitals().stream()
                .map(h -> new Hospital(h.getExtId(), coord(h.getGeom()), h.getBeds(), h.getIcuBeds()))
                .toList();
        return new World(city.getName(), buildings, nodes, edges, hospitals);
    }

    private static Building toBuilding(BuildingEntity b) {
        return new Building(b.getExtId(), coord(b.getCentroid()), b.getType(),
                b.getYearBuilt(), b.getFloors(), b.getPopulation(), ring(b.getGeom()), b.getHeightMeters());
    }

    /** Exterior ring of a footprint polygon as sim-core (lat, lon) coords; empty if none. */
    private static List<Coord> ring(Polygon p) {
        if (p == null) {
            return List.of();
        }
        Coordinate[] cs = p.getExteriorRing().getCoordinates();
        List<Coord> r = new ArrayList<>(cs.length);
        for (Coordinate c : cs) {
            r.add(new Coord(c.y, c.x));
        }
        return r;
    }

    /** PostGIS point stores x=lon, y=lat; sim-core {@link Coord} is (lat, lon). */
    private static Coord coord(Point p) {
        return new Coord(p.getY(), p.getX());
    }
}
