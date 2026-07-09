package com.dhiamliki.seismotwin.persistence;

import org.locationtech.jts.geom.Point;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "hospital")
public class HospitalEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "city_id", nullable = false)
    private CityEntity city;

    @Column(name = "ext_id", nullable = false)
    private String extId;

    @Column(name = "beds", nullable = false)
    private int beds;

    @Column(name = "icu_beds", nullable = false)
    private int icuBeds;

    @Column(name = "geom", columnDefinition = "geometry(Point,4326)", nullable = false)
    private Point geom;

    protected HospitalEntity() {
    }

    public HospitalEntity(CityEntity city, String extId, int beds, int icuBeds, Point geom) {
        this.city = city;
        this.extId = extId;
        this.beds = beds;
        this.icuBeds = icuBeds;
        this.geom = geom;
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

    public int getBeds() {
        return beds;
    }

    public int getIcuBeds() {
        return icuBeds;
    }

    public Point getGeom() {
        return geom;
    }
}
