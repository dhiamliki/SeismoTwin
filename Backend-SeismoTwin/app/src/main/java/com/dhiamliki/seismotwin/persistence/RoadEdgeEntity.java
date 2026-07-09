package com.dhiamliki.seismotwin.persistence;

import org.locationtech.jts.geom.LineString;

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
@Table(name = "road_edge")
public class RoadEdgeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "city_id", nullable = false)
    private CityEntity city;

    @Column(name = "ext_id", nullable = false)
    private String extId;

    @Column(name = "from_node_id", nullable = false)
    private String fromNodeId;

    @Column(name = "to_node_id", nullable = false)
    private String toNodeId;

    @Column(name = "length_meters", nullable = false)
    private double lengthMeters;

    @Column(name = "is_bridge", nullable = false)
    private boolean bridge;

    @Column(name = "geom", columnDefinition = "geometry(LineString,4326)", nullable = false)
    private LineString geom;

    protected RoadEdgeEntity() {
    }

    public RoadEdgeEntity(CityEntity city, String extId, String fromNodeId, String toNodeId,
                          double lengthMeters, boolean bridge, LineString geom) {
        this.city = city;
        this.extId = extId;
        this.fromNodeId = fromNodeId;
        this.toNodeId = toNodeId;
        this.lengthMeters = lengthMeters;
        this.bridge = bridge;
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

    public String getFromNodeId() {
        return fromNodeId;
    }

    public String getToNodeId() {
        return toNodeId;
    }

    public double getLengthMeters() {
        return lengthMeters;
    }

    public boolean isBridge() {
        return bridge;
    }

    public LineString getGeom() {
        return geom;
    }
}
