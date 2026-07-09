package com.dhiamliki.seismotwin.sim.engine;

import com.dhiamliki.seismotwin.sim.event.SimEvent;

/** Sink a {@link TickRule} emits events into during a tick. */
@FunctionalInterface
public interface EventCollector {
    void emit(SimEvent event);
}
