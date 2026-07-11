package com.dhiamliki.seismotwin.web;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.dhiamliki.seismotwin.persistence.BuildingEntity;
import com.dhiamliki.seismotwin.persistence.BuildingRepository;
import com.dhiamliki.seismotwin.persistence.HospitalEntity;
import com.dhiamliki.seismotwin.persistence.HospitalRepository;
import com.dhiamliki.seismotwin.persistence.RoadEdgeEntity;
import com.dhiamliki.seismotwin.persistence.RoadEdgeRepository;
import com.dhiamliki.seismotwin.web.geojson.CityGeoJson;
import com.dhiamliki.seismotwin.web.geojson.GeoJsonFeature;
import com.dhiamliki.seismotwin.web.geojson.GeoJsonFeatureCollection;
import com.dhiamliki.seismotwin.web.geojson.GeoJsonGeometry;

@RestController
@RequestMapping("/api")
public class CityController {

    private final BuildingRepository buildings;
    private final RoadEdgeRepository edges;
    private final HospitalRepository hospitals;

    public CityController(BuildingRepository buildings, RoadEdgeRepository edges, HospitalRepository hospitals) {
        this.buildings = buildings;
        this.edges = edges;
        this.hospitals = hospitals;
    }

    @GetMapping("/city")
    public CityGeoJson city() {
        return new CityGeoJson(buildingsFc(), roadsFc(), hospitalsFc());
    }

    private GeoJsonFeatureCollection buildingsFc() {
        List<GeoJsonFeature> features = buildings.findAll().stream().map(this::buildingFeature).toList();
        return GeoJsonFeatureCollection.of(features);
    }

    private GeoJsonFeature buildingFeature(BuildingEntity b) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("id", b.getExtId());
        props.put("type", b.getType().name());
        props.put("yearBuilt", b.getYearBuilt());
        props.put("floors", b.getFloors());
        props.put("population", b.getPopulation());
        props.put("heightMeters", b.getHeightMeters());
        return GeoJsonFeature.of(polygonGeom(b.getGeom()), props);
    }

    private static GeoJsonGeometry polygonGeom(Polygon p) {
        Coordinate[] cs = p.getExteriorRing().getCoordinates();
        double[][] ring = new double[cs.length][];
        for (int i = 0; i < cs.length; i++) {
            ring[i] = new double[]{cs[i].x, cs[i].y};
        }
        return GeoJsonGeometry.polygon(ring);
    }

    private GeoJsonFeatureCollection roadsFc() {
        List<GeoJsonFeature> features = edges.findAll().stream().map(this::edgeFeature).toList();
        return GeoJsonFeatureCollection.of(features);
    }

    private GeoJsonFeature edgeFeature(RoadEdgeEntity e) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("id", e.getExtId());
        props.put("fromNodeId", e.getFromNodeId());
        props.put("toNodeId", e.getToNodeId());
        props.put("lengthMeters", e.getLengthMeters());
        props.put("isBridge", e.isBridge());
        Coordinate[] cs = e.getGeom().getCoordinates();
        double[][] coords = new double[cs.length][];
        for (int i = 0; i < cs.length; i++) {
            coords[i] = new double[]{cs[i].x, cs[i].y};
        }
        return GeoJsonFeature.of(GeoJsonGeometry.lineString(coords), props);
    }

    private GeoJsonFeatureCollection hospitalsFc() {
        List<GeoJsonFeature> features = hospitals.findAll().stream().map(this::hospitalFeature).toList();
        return GeoJsonFeatureCollection.of(features);
    }

    private GeoJsonFeature hospitalFeature(HospitalEntity h) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("id", h.getExtId());
        props.put("beds", h.getBeds());
        props.put("icuBeds", h.getIcuBeds());
        return GeoJsonFeature.of(pointGeom(h.getGeom()), props);
    }

    private static GeoJsonGeometry pointGeom(Point p) {
        return GeoJsonGeometry.point(p.getX(), p.getY());
    }
}
