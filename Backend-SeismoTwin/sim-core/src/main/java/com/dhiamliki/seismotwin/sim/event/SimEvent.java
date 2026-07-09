package com.dhiamliki.seismotwin.sim.event;

import java.util.Map;

/**
 * An immutable simulation event: when ({@code tick}, a 0-based simulated minute), what
 * ({@code type}), and a free-form {@code payload}. The payload map keeps the type
 * extensible — new event kinds carry new keys without changing this class.
 */
public record SimEvent(long tick, SimEventType type, Map<String, Object> payload) {

    public SimEvent {
        payload = Map.copyOf(payload); // defensive, immutable copy
    }

    public static SimEvent of(long tick, SimEventType type) {
        return new SimEvent(tick, type, Map.of());
    }

    public static SimEvent of(long tick, SimEventType type, Map<String, Object> payload) {
        return new SimEvent(tick, type, payload);
    }
}
