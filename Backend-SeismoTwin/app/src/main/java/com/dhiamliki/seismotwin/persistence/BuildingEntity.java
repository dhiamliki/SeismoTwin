package com.dhiamliki.seismotwin.persistence;

import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;

import com.dhiamliki.seismotwin.sim.world.BuildingType;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "building")
public class BuildingEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "city_id", nullable = false)
    private CityEntity city;

    @Column(name = "ext_id", nullable = false)
    private String extId;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false)
    private BuildingType type;

    @Column(name = "year_built", nullable = false)
    private int yearBuilt;

    @Column(name = "floors", nullable = false)
    private int floors;

    @Column(name = "population", nullable = false)
    private int population;

    @Column(name = "geom", columnDefinition = "geometry(Polygon,4326)")
    private Polygon geom;

    @Column(name = "centroid", columnDefinition = "geometry(Point,4326)", nullable = false)
    private Point centroid;

    @Column(name = "height_meters")
    private Double heightMeters;

    protected BuildingEntity() {
    }

    public BuildingEntity(CityEntity city, String extId, BuildingType type, int yearBuilt,
                          int floors, int population, Polygon geom, Point centroid, Double heightMeters) {
        this.city = city;
        this.extId = extId;
        this.type = type;
        this.yearBuilt = yearBuilt;
        this.floors = floors;
        this.population = population;
        this.geom = geom;
        this.centroid = centroid;
        this.heightMeters = heightMeters;
    }

    public Long getId() {
        return id;
    }

    public CityEntity getCity() {
        return city;
    }

    public String getExtId() {
        return extId;
    }

    public BuildingType getType() {
        return type;
    }

    public int getYearBuilt() {
        return yearBuilt;
    }

    public int getFloors() {
        return floors;
    }

    public int getPopulation() {
        return population;
    }

    public Polygon getGeom() {
        return geom;
    }

    public Point getCentroid() {
        return centroid;
    }

    public Double getHeightMeters() {
        return heightMeters;
    }
}
