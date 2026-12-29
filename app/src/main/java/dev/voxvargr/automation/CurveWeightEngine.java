package dev.voxvargr.automation;

/**
 * Pure Java 8 math for a dimmer/brighter preference applied to an immutable
 * native auto-brightness curve. This class has no Android or storage dependency
 * and can be called from Kotlin.
 *
 * <p>The preference is a weight, not a slider percentage or a promise about
 * measured panel output. Weight {@code w} selects a nit multiplier of
 * {@code 2^(w / 100.0)}: -100 means 0.5, zero means 1, and +100 means 2.
 * Android still performs interpolation, learning, mapping, and brightness
 * limiting. Structural validity here does not establish framework acceptance.
 *
 * <p>The caller must retain the original baseline and derive every requested
 * weight from it. Passing an already transformed curve as a new baseline will
 * compound adjustments. This class never refreshes or persists a baseline.
 */
public final class CurveWeightEngine {
    private CurveWeightEngine() {
    }

    /**
     * An immutable set of lux/nit control points with defensive array copies.
     * Lux begins at zero and increases strictly; nits never decrease.
     *
     * <p>A single point is structurally permitted here. The Android adapter must
     * also enforce requirements of the particular native interpolation path.
     */
    public static final class Curve {
        private final float[] lux;
        private final float[] nits;

        /**
         * Creates a curve without retaining caller-owned arrays.
         *
         * @throws IllegalArgumentException for null, empty, mismatched,
         *         non-finite, negative, or incorrectly ordered data
         */
        public Curve(float[] lux, float[] nits) {
            if (lux == null || nits == null) {
                throw new IllegalArgumentException("Lux and nits are required");
            }
            if (lux.length == 0 || lux.length != nits.length) {
                throw new IllegalArgumentException(
                        "Lux and nits must have the same nonzero length");
            }
            this.lux = lux.clone();
            this.nits = nits.clone();
            validateCurve(this.lux, this.nits);
        }

        public int size() {
            return lux.length;
        }

        /** Returns a new copy; modifying it cannot modify this curve. */
        public float[] getLux() {
            return lux.clone();
        }

        /** Returns a new copy; modifying it cannot modify this curve. */
        public float[] getNits() {
            return nits.clone();
        }
    }

    /** Immutable result describing submitted control points, not panel output. */
    public static final class Result {
        private final Curve curve;
        private final double gain;
        private final int floorClippedCount;

        private Result(Curve curve, double gain, int floorClippedCount) {
            this.curve = curve;
            this.gain = gain;
            this.floorClippedCount = floorClippedCount;
        }

        /** The curve itself is immutable; its array getters return copies. */
        public Curve getCurve() {
            return curve;
        }

        /** Requested nit multiplier before any native minimum limitation. */
        public double getGain() {
            return gain;
        }

        /**
         * Number of nodes whose requested double-precision nit value was below
         * the supplied minimum. This is not an "effective weight" for the curve.
         */
        public int getFloorClippedCount() {
            return floorClippedCount;
        }
    }

    /**
     * Derives a weighted curve from the original baseline.
     *
     * <p>For a nonzero weight, any supplied minimum array must contain the native
     * minimum evaluated at each baseline lux coordinate, in the same order. The
     * Android adapter must evaluate it using the applicable native spline; a
     * linear approximation is not generally equivalent. Samples must be finite,
     * nonnegative, and nondecreasing. The input arrays are never changed.
     *
     * <p>Negative weights require known minimum samples. They are rejected if
     * any sample is above its baseline node, so a request to dim cannot raise a
     * node above that baseline. Positive weights can be computed without a
     * minimum array, but the Android adapter must still obtain native acceptance
     * and read back the resulting configuration. A supplied minimum is applied
     * to positive weights too.
     *
     * <p>Weight zero returns an exact copied baseline with gain 1 and no clipped
     * points. It deliberately ignores the minimum argument, even if that argument
     * is malformed. The adapter implements real restoration, including original
     * configuration metadata and explicit-override versus default semantics;
     * this function cannot perform or guarantee that restoration.
     *
     * <p>Clipping guarantees the supplied lower bound at the submitted nodes.
     * It does not prove that independently interpolated curves never cross
     * between nodes. There is no guessed panel maximum: finite numerical values
     * above the baseline maximum are permitted, and Android retains its limits.
     *
     * @param baseline original, immutable curve, not a previous result
     * @param weight preference in the inclusive range [-100, 100]
     * @param minimumNitsAtBaselineLux native minimum at each baseline lux node;
     *        may be null for zero or positive weights
     * @return immutable transformed control points and limitation information
     * @throws IllegalArgumentException for invalid arguments or a transformed
     *         value that cannot be represented as a finite float
     */
    public static Result transform(Curve baseline, int weight,
            float[] minimumNitsAtBaselineLux) {
        if (baseline == null) {
            throw new IllegalArgumentException("Baseline is required");
        }
        if (weight < -100 || weight > 100) {
            throw new IllegalArgumentException("Weight must be in [-100, 100]");
        }
        if (weight == 0) {
            return new Result(new Curve(baseline.lux, baseline.nits), 1.0, 0);
        }
        if (weight < 0 && minimumNitsAtBaselineLux == null) {
            throw new IllegalArgumentException(
                    "A negative weight requires native minimum samples");
        }

        final float[] minimum = minimumNitsAtBaselineLux == null
                ? null : copyAndValidateMinimum(minimumNitsAtBaselineLux, baseline.size());
        if (weight < 0) {
            for (int i = 0; i < baseline.size(); i++) {
                if (minimum[i] > baseline.nits[i]) {
                    throw new IllegalArgumentException(
                            "Native minimum exceeds baseline at node " + i);
                }
            }
        }

        final double gain = StrictMath.pow(2.0, weight / 100.0);
        final float[] weighted = new float[baseline.size()];
        int floorClippedCount = 0;
        for (int i = 0; i < weighted.length; i++) {
            final double requested = baseline.nits[i] * gain;
            double selected = requested;
            if (minimum != null && selected < (double) minimum[i]) {
                selected = minimum[i];
                floorClippedCount++;
            }
            if (Double.isNaN(selected) || Double.isInfinite(selected)
                    || selected > (double) Float.MAX_VALUE) {
                throw new IllegalArgumentException(
                        "Transformed nits exceed finite float range at node " + i);
            }
            weighted[i] = (float) selected;
            if (Float.isNaN(weighted[i]) || Float.isInfinite(weighted[i])) {
                throw new IllegalArgumentException(
                        "Transformed nits are not finite at node " + i);
            }
        }
        return new Result(new Curve(baseline.lux, weighted), gain, floorClippedCount);
    }

    private static void validateCurve(float[] lux, float[] nits) {
        if (lux[0] != 0.0f) {
            throw new IllegalArgumentException("The first lux coordinate must be zero");
        }
        for (int i = 0; i < lux.length; i++) {
            requireFiniteNonnegative(lux[i], "Lux", i);
            requireFiniteNonnegative(nits[i], "Nits", i);
            if (i > 0 && lux[i] <= lux[i - 1]) {
                throw new IllegalArgumentException("Lux must increase strictly at node " + i);
            }
            if (i > 0 && nits[i] < nits[i - 1]) {
                throw new IllegalArgumentException("Nits must not decrease at node " + i);
            }
        }
    }

    private static float[] copyAndValidateMinimum(float[] minimum, int expectedLength) {
        if (minimum.length != expectedLength) {
            throw new IllegalArgumentException("Minimum samples must match baseline length");
        }
        final float[] copy = minimum.clone();
        for (int i = 0; i < copy.length; i++) {
            requireFiniteNonnegative(copy[i], "Minimum nits", i);
            if (i > 0 && copy[i] < copy[i - 1]) {
                throw new IllegalArgumentException(
                        "Minimum samples must not decrease at node " + i);
            }
        }
        return copy;
    }

    private static void requireFiniteNonnegative(float value, String name, int index) {
        if (Float.isNaN(value) || Float.isInfinite(value) || value < 0.0f) {
            throw new IllegalArgumentException(
                    name + " must be finite and nonnegative at node " + index);
        }
    }
}
