package com.ashkanrafiee.balance;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** Independent 17-week scenarios against the archived model, including abstentions. */
public final class Evaluate {
    private static final int RUNS = 3000;

    public static void main(String[] args) {
        for (String scenario : new String[]{"routine", "alternating", "four-week bill", "rising",
                "irregular", "missing weeks", "level shift", "surprise transfer"}) {
            Random random = new Random(131781L + scenario.hashCode());
            int shown = 0, severe = 0;
            double actual = 0, loss = 0, baseline = 0;
            for (int n = 0; n < RUNS; n++) {
                BigInteger[] series = new BigInteger[17];
                int phase = random.nextInt(4);
                for (int i = 0; i < series.length; i++) {
                    double weekly = 100000 * Math.exp(.10 * random.nextGaussian());
                    switch (scenario) {
                        case "alternating": if ((i + phase) % 2 == 0) weekly *= 2; break;
                        case "four-week bill": if ((i + phase) % 4 == 0) weekly += 180000; break;
                        case "rising": weekly *= Math.pow(1.055, i); break;
                        case "irregular": weekly *= Math.exp(.75 * random.nextGaussian()); break;
                        case "missing weeks": if (random.nextDouble() < .25) weekly = 0; break;
                        case "level shift": if (i >= 15) weekly *= 3; break;
                        case "surprise transfer": if (i == 16) weekly *= 5; break;
                    }
                    series[i] = BigInteger.valueOf(Math.round(weekly));
                }
                BigInteger[] prediction = WeeklyModel.predict(Arrays.copyOf(series, 16));
                if (prediction == null) continue;
                shown++;
                BigInteger[] past = Arrays.copyOfRange(series, 6, 16);
                Arrays.sort(past);
                BigInteger median = past[4].add(past[5]).shiftRight(1);
                double error = series[16].subtract(prediction[0]).abs().doubleValue();
                if (error > series[16].doubleValue() * .5) severe++;
                actual += series[16].doubleValue();
                loss += error;
                baseline += series[16].subtract(median).abs().doubleValue();
            }
            System.out.printf(Locale.ROOT, "%-18s shown %4d/%d", scenario, shown, RUNS);
            if (shown > 0) System.out.printf(Locale.ROOT, " WAPE %.1f%% median %.1f%% severe %.1f%%",
                100 * loss / actual, 100 * baseline / actual, 100. * severe / shown);
            System.out.println();
            if (scenario.equals("level shift") && shown > RUNS/100) throw new AssertionError();
            if (scenario.equals("alternating") && (shown < RUNS/2 || loss >= baseline)) throw new AssertionError();
        }
    }
}
