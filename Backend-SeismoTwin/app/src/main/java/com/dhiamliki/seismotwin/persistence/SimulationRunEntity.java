package com.dhiamliki.seismotwin.persistence;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;

/** A persisted simulation run: the scenario input + seed, owning its ordered event log. */
@Entity
@Table(name = "simulation_run")
public class SimulationRunEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "epicenter_lon", nullable = false)
    private double epicenterLon;

    @Column(name = "epicenter_lat", nullable = false)
    private double epicenterLat;

    @Column(name = "magnitude", nullable = false)
    private double magnitude;

    @Column(name = "depth_km", nullable = false)
    private double depthKm;

    @Column(name = "seed", nullable = false)
    private long seed;

    @Column(name = "horizon_minutes", nullable = false)
    private int horizonMinutes;

    @Column(name = "city_id", nullable = false)
    private Long cityId;

    @OneToMany(mappedBy = "run", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("ordinal ASC")
    private List<SimEventEntity> events = new ArrayList<>();

    protected SimulationRunEntity() {
    }

    public SimulationRunEntity(Instant createdAt, double epicenterLon, double epicenterLat,
                               double magnitude, double depthKm, long seed, int horizonMinutes, Long cityId) {
        this.createdAt = createdAt;
        this.epicenterLon = epicenterLon;
        this.epicenterLat = epicenterLat;
        this.magnitude = magnitude;
        this.depthKm = depthKm;
        this.seed = seed;
        this.horizonMinutes = horizonMinutes;
        this.cityId = cityId;
    }

    public UUID getId() {
        return id;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public double getEpicenterLon() {
        return epicenterLon;
    }

    public double getEpicenterLat() {
        return epicenterLat;
    }

    public double getMagnitude() {
        return magnitude;
    }

    public double getDepthKm() {
        return depthKm;
    }

    public long getSeed() {
        return seed;
    }

    public int getHorizonMinutes() {
        return horizonMinutes;
    }

    public Long getCityId() {
        return cityId;
    }

    public List<SimEventEntity> getEvents() {
        return events;
    }
}
