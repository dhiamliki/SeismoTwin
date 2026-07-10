package com.dhiamliki.seismotwin.simulation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.dhiamliki.seismotwin.persistence.CityEntity;
import com.dhiamliki.seismotwin.persistence.CityRepository;
import com.dhiamliki.seismotwin.persistence.SimEventEntity;
import com.dhiamliki.seismotwin.persistence.SimulationRunEntity;
import com.dhiamliki.seismotwin.persistence.SimulationRunRepository;
import com.dhiamliki.seismotwin.sim.engine.SimulationEngine;
import com.dhiamliki.seismotwin.sim.engine.SimulationInput;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.world.Coord;
import com.dhiamliki.seismotwin.sim.world.World;
import com.dhiamliki.seismotwin.web.dto.RunResponse;
import com.dhiamliki.seismotwin.web.dto.SimEventDto;
import com.dhiamliki.seismotwin.web.dto.SimulateRequest;

/**
 * Wires the pure engine to persistence at the edge: assemble the seeded city into a
 * sim-core {@link World}, run the deterministic engine, persist the run + ordered event log,
 * and map everything back into transport DTOs (never exposing sim-core or JPA types).
 */
@Service
public class SimulationService {

    private final CityRepository cities;
    private final SimulationRunRepository runs;
    private final WorldAssembler assembler;
    private final SimulationEngine engine = new SimulationEngine();

    public SimulationService(CityRepository cities, SimulationRunRepository runs, WorldAssembler assembler) {
        this.cities = cities;
        this.runs = runs;
        this.assembler = assembler;
    }

    @Transactional
    public RunResponse simulate(SimulateRequest req) {
        CityEntity city = cities.findAll().stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "No seeded city to simulate"));

        int horizon = req.horizonMinutes() != null
                ? req.horizonMinutes() : SimulationInput.DEFAULT_HORIZON_MINUTES;
        World world = assembler.assemble(city);
        Coord epicenter = new Coord(req.epicenter().lat(), req.epicenter().lon());
        SimulationInput input = new SimulationInput(world, horizon, epicenter, req.magnitude(), req.depthKm());

        List<SimEvent> log = engine.run(input, req.seed());

        SimulationRunEntity run = new SimulationRunEntity(Instant.now(),
                req.epicenter().lon(), req.epicenter().lat(), req.magnitude(), req.depthKm(),
                req.seed(), horizon, city.getId());
        int ordinal = 0;
        for (SimEvent e : log) {
            run.getEvents().add(new SimEventEntity(run, ordinal++, e.tick(), e.type().name(), e.payload()));
        }
        runs.save(run);

        return toResponse(run);
    }

    @Transactional(readOnly = true)
    public RunResponse getRun(UUID runId) {
        SimulationRunEntity run = runs.findById(runId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Run not found: " + runId));
        return toResponse(run);
    }

    private static RunResponse toResponse(SimulationRunEntity run) {
        List<SimEventDto> events = run.getEvents().stream()
                .map(e -> new SimEventDto(e.getTick(), e.getType(), e.getPayload()))
                .toList();
        RunResponse.InputEcho echo = new RunResponse.InputEcho(
                new SimulateRequest.Epicenter(run.getEpicenterLon(), run.getEpicenterLat()),
                run.getMagnitude(), run.getDepthKm(), run.getSeed(), run.getHorizonMinutes());
        return new RunResponse(run.getId(), echo, events);
    }
}
