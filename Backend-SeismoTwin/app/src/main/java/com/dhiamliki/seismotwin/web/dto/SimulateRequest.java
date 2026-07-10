package com.dhiamliki.seismotwin.web.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * Request body for {@code POST /api/simulate}. {@code horizonMinutes} is optional (defaults
 * to the engine's 120). Magnitude is constrained to the Richter 4–8 band, depth must be > 0.
 */
public record SimulateRequest(
        @NotNull @Valid Epicenter epicenter,
        @DecimalMin("4.0") @DecimalMax("8.0") double magnitude,
        @Positive double depthKm,
        long seed,
        @Positive Integer horizonMinutes) {

    /** Longitude/latitude in GeoJSON order (x=lon, y=lat). */
    public record Epicenter(@NotNull Double lon, @NotNull Double lat) {
    }
}
