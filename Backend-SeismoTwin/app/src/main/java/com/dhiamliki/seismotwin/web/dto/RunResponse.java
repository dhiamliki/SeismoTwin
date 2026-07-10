package com.dhiamliki.seismotwin.web.dto;

import java.util.List;
import java.util.UUID;

/** Response for a simulation run: its id, an echo of the scenario input, and the ordered log. */
public record RunResponse(UUID runId, InputEcho input, List<SimEventDto> events) {

    /** Echo of the scenario that produced this run. */
    public record InputEcho(SimulateRequest.Epicenter epicenter, double magnitude, double depthKm,
                            long seed, int horizonMinutes) {
    }
}
