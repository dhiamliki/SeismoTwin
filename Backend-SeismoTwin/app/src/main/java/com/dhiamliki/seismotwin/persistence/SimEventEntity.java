package com.dhiamliki.seismotwin.persistence;

import java.util.Map;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/** One entry of a run's event log; {@code ordinal} preserves emission order. Payload is JSONB. */
@Entity
@Table(name = "sim_event")
public class SimEventEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "run_id", nullable = false)
    private SimulationRunEntity run;

    @Column(name = "ordinal", nullable = false)
    private int ordinal;

    @Column(name = "tick", nullable = false)
    private long tick;

    @Column(name = "type", nullable = false)
    private String type;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", columnDefinition = "jsonb", nullable = false)
    private Map<String, Object> payload;

    protected SimEventEntity() {
    }

    public SimEventEntity(SimulationRunEntity run, int ordinal, long tick, String type, Map<String, Object> payload) {
        this.run = run;
        this.ordinal = ordinal;
        this.tick = tick;
        this.type = type;
        this.payload = payload;
    }

    public Long getId() {
        return id;
    }

    public int getOrdinal() {
        return ordinal;
    }

    public long getTick() {
        return tick;
    }

    public String getType() {
        return type;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }
}
