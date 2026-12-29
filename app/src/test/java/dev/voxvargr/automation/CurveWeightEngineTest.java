package dev.voxvargr.automation;

import java.util.Random;

import dev.voxvargr.automation.CurveWeightEngine.Curve;
import dev.voxvargr.automation.CurveWeightEngine.Result;

/**
 * Plain-JVM contract tests. Run main directly; Java's optional -ea flag and
 * external test libraries are not required. These tests establish mathematical
 * and ownership properties, not native Android acceptance or device behavior.
 */
public final class CurveWeightEngineTest {
    private static int groups;
    private static long checks;

    public CurveWeightEngineTest() {
    }

    @org.junit.Test public void starterContract() { main(new String[0]); }

    public static void main(String[] args) {
        run("known gentle weights", CurveWeightEngineTest::knownGentleWeights);
        run("endpoints and minimum clipping", CurveWeightEngineTest::endpointsAndClipping);
        run("neutral is bit-exact and ignores floor", CurveWeightEngineTest::neutralIsExact);
        run("defensive copies", CurveWeightEngineTest::defensiveCopies);
        run("derive repeatedly from original baseline", CurveWeightEngineTest::baselineDerivation);
        run("missing minimum and dimming constraints", CurveWeightEngineTest::dimmingConstraints);
        run("positive weights and native floor", CurveWeightEngineTest::positiveFloor);
        run("invalid baseline data", CurveWeightEngineTest::invalidCurves);
        run("invalid weight and baseline reference", CurveWeightEngineTest::invalidArguments);
        run("invalid minimum samples", CurveWeightEngineTest::invalidMinimum);
        run("overflow rejected without mutating baseline", CurveWeightEngineTest::overflow);
        run("flat and zero knots", CurveWeightEngineTest::flatAndZeroKnots);
        run("single knot contract", CurveWeightEngineTest::singleKnot);
        run("deterministic monotonicity properties", CurveWeightEngineTest::randomProperties);
        System.out.println("PASS: " + groups + " test groups; " + checks + " checks.");
    }

    private static Curve fixture() {
        return new Curve(new float[] {0, 10, 100, 1000}, new float[] {2, 10, 80, 400});
    }

    private static float[] fixtureMinimum() {
        return new float[] {1.5f, 8, 30, 200};
    }

    private static void knownGentleWeights() {
        Result brighter = CurveWeightEngine.transform(fixture(), 10, fixtureMinimum());
        close(brighter.getGain(), 1.0717734625362931, 1e-12, "+10 gain");
        arrayClose(brighter.getCurve().getNits(),
                new double[] {2.1435469251, 10.7177346254, 85.7418770029, 428.7093850145});
        equal(brighter.getFloorClippedCount(), 0, "+10 unclipped");

        Result dimmer = CurveWeightEngine.transform(fixture(), -10, fixtureMinimum());
        close(dimmer.getGain(), 0.9330329915368074, 1e-12, "-10 gain");
        arrayClose(dimmer.getCurve().getNits(),
                new double[] {1.8660659831, 9.3303299154, 74.6426393229, 373.2131966147});
        equal(dimmer.getFloorClippedCount(), 0, "-10 unclipped");
    }

    private static void endpointsAndClipping() {
        Result dimmer = CurveWeightEngine.transform(fixture(), -100, fixtureMinimum());
        close(dimmer.getGain(), 0.5, 0, "minimum gain");
        arrayBits(dimmer.getCurve().getNits(), new float[] {1.5f, 8, 40, 200});
        equal(dimmer.getFloorClippedCount(), 2, "two nodes constrained by minimum");

        Result brighter = CurveWeightEngine.transform(fixture(), 100, null);
        close(brighter.getGain(), 2.0, 0, "maximum gain");
        arrayBits(brighter.getCurve().getNits(), new float[] {4, 20, 160, 800});
        equal(brighter.getFloorClippedCount(), 0, "unknown minimum is not fabricated");
        check(brighter.getCurve().getNits()[3] > 400,
                "baseline maximum must not be mistaken for hardware maximum");
    }

    private static void neutralIsExact() {
        float[] lux = new float[] {-0.0f, 10, 100};
        float[] nits = new float[] {-0.0f, Float.MIN_VALUE, Float.MAX_VALUE};
        Curve baseline = new Curve(lux, nits);
        float[][] ignoredMinimums = new float[][] {
            null, new float[] {Float.NaN}, new float[] {-1, -2, -3},
            new float[] {Float.POSITIVE_INFINITY, 0, 0},
            new float[] {1, 2, Float.MAX_VALUE}
        };
        for (float[] minimum : ignoredMinimums) {
            Result neutral = CurveWeightEngine.transform(baseline, 0, minimum);
            check(neutral.getCurve() != baseline, "neutral returns a distinct curve");
            arrayBits(neutral.getCurve().getLux(), lux);
            arrayBits(neutral.getCurve().getNits(), nits);
            close(neutral.getGain(), 1.0, 0, "neutral gain");
            equal(neutral.getFloorClippedCount(), 0, "neutral never clips");
        }
    }

    private static void defensiveCopies() {
        float[] lux = new float[] {0, 10, 100};
        float[] nits = new float[] {2, 10, 80};
        Curve baseline = new Curve(lux, nits);
        lux[0] = 999;
        nits[0] = 999;
        arrayBits(baseline.getLux(), new float[] {0, 10, 100});
        arrayBits(baseline.getNits(), new float[] {2, 10, 80});

        float[] exposedLux = baseline.getLux();
        float[] exposedNits = baseline.getNits();
        exposedLux[1] = 999;
        exposedNits[1] = 999;
        arrayBits(baseline.getLux(), new float[] {0, 10, 100});
        arrayBits(baseline.getNits(), new float[] {2, 10, 80});

        float[] minimum = new float[] {1.5f, 8, 30};
        Result result = CurveWeightEngine.transform(baseline, -100, minimum);
        arrayBits(minimum, new float[] {1.5f, 8, 30});
        minimum[0] = 999;
        float[] resultNits = result.getCurve().getNits();
        resultNits[0] = 999;
        arrayBits(result.getCurve().getNits(), new float[] {1.5f, 8, 40});
        arrayBits(baseline.getNits(), new float[] {2, 10, 80});
    }

    private static void baselineDerivation() {
        Curve baseline = fixture();
        float[] originalLux = baseline.getLux();
        float[] originalNits = baseline.getNits();
        float[] minimum = fixtureMinimum();
        Result first = CurveWeightEngine.transform(baseline, 40, minimum);
        Result second = CurveWeightEngine.transform(baseline, 40, minimum);
        arrayBits(first.getCurve().getNits(), second.getCurve().getNits());

        int[] sequence = new int[] {0, 40, -40, 100, -100, 10, -10, 0};
        Result latest = null;
        for (int weight : sequence) {
            latest = CurveWeightEngine.transform(baseline, weight, minimum);
            arrayBits(baseline.getLux(), originalLux);
            arrayBits(baseline.getNits(), originalNits);
        }
        arrayBits(latest.getCurve().getLux(), originalLux);
        arrayBits(latest.getCurve().getNits(), originalNits);
        arrayBits(minimum, fixtureMinimum());
    }

    private static void dimmingConstraints() {
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), -1, null));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), -100, null));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), -10,
                new float[] {3, 8, 30, 200}));

        Curve baseline = fixture();
        Result fullyLimited = CurveWeightEngine.transform(baseline, -100, baseline.getNits());
        arrayBits(fullyLimited.getCurve().getNits(), baseline.getNits());
        equal(fullyLimited.getFloorClippedCount(), 4, "floor can prevent all requested dimming");
    }

    private static void positiveFloor() {
        Result result = CurveWeightEngine.transform(fixture(), 10,
                new float[] {3, 8, 30, 200});
        close(result.getCurve().getNits()[0], 3, 0, "positive weights also respect supplied floor");
        equal(result.getFloorClippedCount(), 1, "positive clipping count");
        Result unknownFloor = CurveWeightEngine.transform(fixture(), 10, null);
        check(unknownFloor.getCurve().getNits()[0] < 3,
                "engine must not invent an unknown native minimum");
    }

    private static void invalidCurves() {
        expectInvalid(() -> new Curve(null, new float[] {1}));
        expectInvalid(() -> new Curve(new float[] {0}, null));
        expectInvalid(() -> new Curve(new float[0], new float[0]));
        expectInvalid(() -> new Curve(new float[] {0, 1}, new float[] {1}));
        expectInvalid(() -> new Curve(new float[] {1, 2}, new float[] {1, 2}));
        expectInvalid(() -> new Curve(new float[] {-1, 2}, new float[] {1, 2}));
        expectInvalid(() -> new Curve(new float[] {0, -1}, new float[] {1, 2}));
        expectInvalid(() -> new Curve(new float[] {0, 0}, new float[] {1, 2}));
        expectInvalid(() -> new Curve(new float[] {0, 2, 1}, new float[] {1, 2, 3}));
        expectInvalid(() -> new Curve(new float[] {0, Float.NaN}, new float[] {1, 2}));
        expectInvalid(() -> new Curve(new float[] {0, Float.POSITIVE_INFINITY}, new float[] {1, 2}));
        expectInvalid(() -> new Curve(new float[] {0, Float.NEGATIVE_INFINITY}, new float[] {1, 2}));
        expectInvalid(() -> new Curve(new float[] {0, 1}, new float[] {-1, 2}));
        expectInvalid(() -> new Curve(new float[] {0, 1}, new float[] {2, 1}));
        expectInvalid(() -> new Curve(new float[] {0, 1}, new float[] {1, Float.NaN}));
        expectInvalid(() -> new Curve(new float[] {0, 1}, new float[] {1, Float.POSITIVE_INFINITY}));
        expectInvalid(() -> new Curve(new float[] {0, 1}, new float[] {1, Float.NEGATIVE_INFINITY}));
    }

    private static void invalidArguments() {
        expectInvalid(() -> CurveWeightEngine.transform(null, 0, null));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), -101, fixtureMinimum()));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), 101, fixtureMinimum()));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), Integer.MAX_VALUE, null));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), Integer.MIN_VALUE, null));
    }

    private static void invalidMinimum() {
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), 10, new float[0]));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), 10, new float[] {1}));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), 10, new float[] {-1, 8, 30, 200}));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), 10, new float[] {1, 8, 7, 200}));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), 10,
                new float[] {1, Float.NaN, 30, 200}));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), 10,
                new float[] {1, 8, 30, Float.POSITIVE_INFINITY}));
        expectInvalid(() -> CurveWeightEngine.transform(fixture(), -10,
                new float[] {1, 8, 30, Float.NEGATIVE_INFINITY}));
    }

    private static void overflow() {
        Curve baseline = new Curve(new float[] {0, 1}, new float[] {1, Float.MAX_VALUE});
        float[] original = baseline.getNits();
        expectInvalid(() -> CurveWeightEngine.transform(baseline, 100, null));
        arrayBits(baseline.getNits(), original);
        Result reduced = CurveWeightEngine.transform(baseline, -100, new float[] {0, 0});
        check(!Float.isInfinite(reduced.getCurve().getNits()[1]), "finite large dimmed value");
        check(reduced.getCurve().getNits()[1] > 0, "large values are not replaced with guessed caps");
        arrayBits(CurveWeightEngine.transform(baseline, 0, null).getCurve().getNits(), original);
    }

    private static void flatAndZeroKnots() {
        Curve baseline = new Curve(new float[] {0, 1, 10, 100}, new float[] {0, 0, 2, 2});
        float[] minimum = new float[] {0, 0, 1, 1};
        Result low = CurveWeightEngine.transform(baseline, -100, minimum);
        arrayBits(low.getCurve().getNits(), new float[] {0, 0, 1, 1});
        equal(low.getFloorClippedCount(), 0, "meeting floor exactly is not clipping");
        arrayBits(CurveWeightEngine.transform(baseline, 100, minimum).getCurve().getNits(),
                new float[] {0, 0, 4, 4});
    }

    private static void singleKnot() {
        Curve baseline = new Curve(new float[] {0}, new float[] {1});
        equal(baseline.size(), 1, "single knot accepted by structural contract");
        arrayBits(CurveWeightEngine.transform(baseline, 100, null).getCurve().getNits(),
                new float[] {2});
        arrayBits(CurveWeightEngine.transform(baseline, -100, new float[] {0.5f})
                .getCurve().getNits(), new float[] {0.5f});
    }

    private static void randomProperties() {
        Random random = new Random(0x564f58L);
        for (int sample = 0; sample < 40; sample++) {
            int length = 2 + random.nextInt(24);
            float[] lux = new float[length];
            float[] nits = new float[length];
            float[] minimum = new float[length];
            nits[0] = sample % 4 == 0 ? 0 : random.nextFloat() * 3;
            minimum[0] = nits[0] * random.nextFloat();
            for (int i = 1; i < length; i++) {
                lux[i] = lux[i - 1] + 1 + random.nextInt(1000);
                nits[i] = nits[i - 1] + (random.nextBoolean() ? 0 : random.nextFloat() * 100);
                minimum[i] = minimum[i - 1]
                        + (nits[i] - minimum[i - 1]) * random.nextFloat();
            }
            Curve baseline = new Curve(lux, nits);
            float[] previousWeight = null;
            for (int weight = -100; weight <= 100; weight++) {
                Result result = CurveWeightEngine.transform(baseline, weight, minimum);
                float[] output = result.getCurve().getNits();
                arrayBits(result.getCurve().getLux(), lux);
                check(result.getGain() >= 0.5 && result.getGain() <= 2,
                        "gain stays within declared range");
                for (int i = 0; i < length; i++) {
                    check(!Float.isNaN(output[i]) && !Float.isInfinite(output[i]) && output[i] >= 0,
                            "finite nonnegative output");
                    check(output[i] >= minimum[i], "node meets native minimum sample");
                    if (i > 0) {
                        check(output[i] >= output[i - 1], "curve monotonicity");
                    }
                    if (previousWeight != null) {
                        check(output[i] >= previousWeight[i], "preference monotonicity");
                    }
                    if (weight <= 0) {
                        check(output[i] <= nits[i], "dimming cannot brighten baseline");
                    }
                    if (weight >= 0) {
                        check(output[i] >= nits[i], "brightening cannot dim baseline");
                    }
                }
                if (weight == 0) {
                    arrayBits(output, nits);
                }
                previousWeight = output;
            }
            arrayBits(baseline.getLux(), lux);
            arrayBits(baseline.getNits(), nits);
        }
    }

    private static void run(String name, Runnable test) {
        try {
            test.run();
            groups++;
        } catch (RuntimeException | AssertionError error) {
            throw new AssertionError("Test group failed: " + name, error);
        }
    }

    private static void expectInvalid(Runnable operation) {
        checks++;
        try {
            operation.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void equal(int actual, int expected, String message) {
        check(actual == expected, message + ": expected " + expected + ", got " + actual);
    }

    private static void close(double actual, double expected, double tolerance, String message) {
        check(!Double.isNaN(actual) && !Double.isInfinite(actual)
                        && Math.abs(actual - expected) <= tolerance,
                message + ": expected " + expected + ", got " + actual);
    }

    private static void arrayClose(float[] actual, double[] expected) {
        equal(actual.length, expected.length, "array length");
        for (int i = 0; i < actual.length; i++) {
            close(actual[i], expected[i], Math.max(1e-7, Math.abs(expected[i]) * 1e-6),
                    "node " + i);
        }
    }

    private static void arrayBits(float[] actual, float[] expected) {
        equal(actual.length, expected.length, "array length");
        for (int i = 0; i < actual.length; i++) {
            check(Float.floatToRawIntBits(actual[i]) == Float.floatToRawIntBits(expected[i]),
                    "bit-exact node " + i + ": expected " + expected[i] + ", got " + actual[i]);
        }
    }
}
