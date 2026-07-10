package com.dhiamliki.seismotwin.web;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.dhiamliki.seismotwin.simulation.SimulationService;
import com.dhiamliki.seismotwin.web.dto.RunResponse;
import com.dhiamliki.seismotwin.web.dto.SimulateRequest;

import jakarta.validation.Valid;

/** Runs quakes on the seeded city and serves persisted runs for replay. */
@RestController
@RequestMapping("/api")
public class SimulationController {

    private final SimulationService simulation;

    public SimulationController(SimulationService simulation) {
        this.simulation = simulation;
    }

    /** Run a quake on the seeded city, persist it, and return the runId + full event log. */
    @PostMapping("/simulate")
    public RunResponse simulate(@Valid @RequestBody SimulateRequest request) {
        return simulation.simulate(request);
    }

    /** Fetch a persisted run and its ordered event log for replay. */
    @GetMapping("/runs/{runId}")
    public RunResponse run(@PathVariable UUID runId) {
        return simulation.getRun(runId);
    }
}
