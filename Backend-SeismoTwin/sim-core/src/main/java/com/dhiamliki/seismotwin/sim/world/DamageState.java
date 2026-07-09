package com.dhiamliki.seismotwin.sim.world;

/** Discrete damage state of a building after shaking, ordered from intact to destroyed. */
public enum DamageState {
    SAFE, MINOR, MODERATE, MAJOR, COLLAPSED
}
