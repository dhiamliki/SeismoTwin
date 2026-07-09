package com.dhiamliki.seismotwin.sim.engine.rule;

import java.util.EnumMap;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Random;

import com.dhiamliki.seismotwin.sim.engine.EventCollector;
import com.dhiamliki.seismotwin.sim.engine.TickRule;
import com.dhiamliki.seismotwin.sim.engine.WorldState;
import com.dhiamliki.seismotwin.sim.event.SimEvent;
import com.dhiamliki.seismotwin.sim.event.SimEventType;
import com.dhiamliki.seismotwin.sim.world.Building;
import com.dhiamliki.seismotwin.sim.world.BuildingType;
import com.dhiamliki.seismotwin.sim.world.DamageState;

/**
 * Building-damage (second) tick stage — runs after {@link ShakingRule}. HAZUS-style
 * fragility: from a building's shaking intensity and its vulnerability we build a
 * probability distribution over the five {@link DamageState}s, then sample one with the
 * engine's seeded RNG. Damage is set by the main shock, so tick 0 only; later ticks no-op.
 *
 * <h4>Fragility model (assumptions — tune the table below)</h4>
 * <ul>
 *   <li>Each {@link BuildingType} has a <b>median intensity threshold</b> for exceeding
 *       each damage state (MINOR, MODERATE, MAJOR, COLLAPSED) on the ~MMI [0,12] scale.
 *       WOOD/BRICK are more fragile (lower thresholds); STEEL/CONCRETE more resilient.</li>
 *   <li>Age shifts every threshold down: older buildings exceed each state more easily.
 *       Shift = min((REFERENCE_YEAR − yearBuilt) · PER_YEAR, MAX_AGE_SHIFT).</li>
 *   <li>Exceedance probability P(DS ≥ s | I) is a logistic fragility curve in
 *       (I − effectiveThreshold_s). Because thresholds strictly increase across states,
 *       the exceedance probabilities are non-increasing, so differencing them yields a
 *       valid non-negative distribution that sums to 1. Higher intensity and higher
 *       vulnerability push probability mass toward COLLAPSED.</li>
 * </ul>
 */
public final class DamageRule implements TickRule {

    // --- Fragility table: median intensity to EXCEED {MINOR, MODERATE, MAJOR, COLLAPSED} ---
    private static final Map<BuildingType, double[]> THRESHOLDS = new EnumMap<>(BuildingType.class);
    static {
        THRESHOLDS.put(BuildingType.WOOD,     new double[]{4.0, 5.5, 7.0, 8.5});   // most fragile
        THRESHOLDS.put(BuildingType.BRICK,    new double[]{4.5, 6.0, 7.5, 9.0});
        THRESHOLDS.put(BuildingType.CONCRETE, new double[]{5.5, 7.0, 8.5, 10.0});
        THRESHOLDS.put(BuildingType.STEEL,    new double[]{6.0, 7.5, 9.0, 10.5});  // most resilient
    }

    private static final int REFERENCE_YEAR = 2025;
    private static final double PER_YEAR = 0.02;     // threshold drop per year of age
    private static final double MAX_AGE_SHIFT = 2.0; // cap so ancient buildings stay bounded
    private static final double CURVE_STEEPNESS = 1.2;

    @Override
    public void apply(WorldState state, long tick, Random rng, EventCollector collector) {
        if (tick != 0) {
            return; // damage is set by the instantaneous main shock
        }
        for (Building building : state.buildings()) {
            OptionalDouble oi = state.intensityOf(building.id());
            double intensity = oi.orElse(0.0);
            double[] dist = damageDistribution(building, intensity);
            DamageState damageState = sample(dist, rng);
            state.setDamageState(building.id(), damageState);
            collector.emit(SimEvent.of(0, SimEventType.DAMAGE, Map.of(
                    "buildingId", building.id(),
                    "damageState", damageState.name(),
                    "intensity", intensity)));
        }
    }

    /**
     * Probability distribution over the five damage states for {@code building} at the
     * given shaking {@code intensity}. Indexed by {@link DamageState#ordinal()}; sums to 1.
     */
    public double[] damageDistribution(Building building, double intensity) {
        double shift = ageShift(building.yearBuilt());
        double[] thr = THRESHOLDS.get(building.type());

        double pMinor = exceedance(intensity, thr[0] - shift);
        double pModerate = exceedance(intensity, thr[1] - shift);
        double pMajor = exceedance(intensity, thr[2] - shift);
        double pCollapsed = exceedance(intensity, thr[3] - shift);

        double[] d = new double[DamageState.values().length];
        d[DamageState.SAFE.ordinal()] = 1.0 - pMinor;
        d[DamageState.MINOR.ordinal()] = pMinor - pModerate;
        d[DamageState.MODERATE.ordinal()] = pModerate - pMajor;
        d[DamageState.MAJOR.ordinal()] = pMajor - pCollapsed;
        d[DamageState.COLLAPSED.ordinal()] = pCollapsed;
        return d;
    }

    private static double ageShift(int yearBuilt) {
        double years = Math.max(0, REFERENCE_YEAR - yearBuilt);
        return Math.min(years * PER_YEAR, MAX_AGE_SHIFT);
    }

    /** Logistic exceedance probability P(DS ≥ state | intensity), monotonic in intensity. */
    private static double exceedance(double intensity, double threshold) {
        return 1.0 / (1.0 + Math.exp(-CURVE_STEEPNESS * (intensity - threshold)));
    }

    private static DamageState sample(double[] dist, Random rng) {
        double u = rng.nextDouble();
        double cumulative = 0.0;
        DamageState[] states = DamageState.values();
        for (int i = 0; i < states.length; i++) {
            cumulative += dist[i];
            if (u < cumulative) {
                return states[i];
            }
        }
        return DamageState.COLLAPSED; // guard against floating-point shortfall
    }
}
