
package com.mostakim.gamebot;

/** Adaptive Flappy-style controller */
public class SkyCtl {

    static final int N = 8;

    final double[] ts = new double[N];
    final double[] ys = new double[N];

    int cnt = 0;
    int pos = 0;

    public double lat = 0.18;
    public double cool = 0.24;
    public double biasK = 0;

    public double vy = 0;
    public double hEst = 110;
    public double gEst = 2505;

    public double debugY = 0;
    public double debugVy = 0;
    public double debugYP = 0;
    public double debugTHR = 0;
    public double debugH = 0;
    public double debugG = 0;

    public String debugReason = "WAIT";

    double lastTap = -10;

    public int flaps = 0;

    public void reset() {
        cnt = 0;
        pos = 0;
        lastTap = -10;
        vy = 0;
        flaps = 0;
        debugReason = "RESET";
    }

    void pushSample(double t, double y) {

        ts[pos] = t;
        ys[pos] = y;

        pos = (pos + 1) % N;

        if (cnt < N) cnt++;

        double sumT = 0;
        double sumY = 0;
        double sumTT = 0;
        double sumTY = 0;

        int n = 0;

        for (int k = 0; k < cnt; k++) {

            int i = (pos - 1 - k + N * 2) % N;

            if (t - ts[i] > 0.18) break;

            double dt = ts[i] - t;

            sumT += dt;
            sumY += ys[i];
            sumTT += dt * dt;
            sumTY += dt * ys[i];

            n++;
        }

        if (n >= 3) {

            double den = n * sumTT - sumT * sumT;

            if (Math.abs(den) > 1e-9) {

                vy = (n * sumTY - sumT * sumY) / den;
            }
        }
    }

    /** Returns true when a tap should be sent. */
    public boolean update(double t, double y, double target) {

        pushSample(t, y);

        debugY = y;
        debugVy = vy;
        debugH = hEst;
        debugG = gEst;

        if (target <= 0) {
            debugReason = "NO TARGET";
            return false;
        }

        // Predict position after vision and tap latency.
        double predictionTime = Math.max(0.04,
                Math.min(0.30, lat));

        double yp = y
                + vy * predictionTime
                + 0.5 * gEst * predictionTime * predictionTime;

        double threshold = target + biasK + 45;

        debugYP = yp;
        debugTHR = threshold;

        double elapsed = t - lastTap;

        // Cart is dangerously below the gap.
        boolean emergency =
                y > target + biasK + 220
                && vy > 100;

        // Normal control: flap when falling toward the lower boundary.
        boolean normal =
                yp > threshold
                && vy > -80;

        // Emergency taps can bypass the normal cooldown,
        // but still have a minimum safety interval.
        if (emergency) {

            if (elapsed >= 0.12) {

                lastTap = t;
                flaps++;
                debugReason = "EMERGENCY FLAP";

                return true;
            }

            debugReason = "EMERGENCY WAIT";
            return false;
        }

        // Normal cooldown.
        if (normal) {

            if (elapsed >= cool) {

                lastTap = t;
                flaps++;
                debugReason = "NORMAL FLAP";

                return true;
            }

            debugReason = "COOLDOWN";
            return false;
        }

        if (vy < -80) {
            debugReason = "RISING";
        } else {
            debugReason = "HOLD";
        }

        return false;
    }

    public String debugText() {

        return "Y=" + (int) debugY
                + " VY=" + (int) debugVy
                + "\nYP=" + (int) debugYP
                + " THR=" + (int) debugTHR
                + "\nH=" + (int) debugH
                + " G=" + (int) debugG
                + "\nLAT=" + (int) (lat * 1000)
                + "ms COOL=" + (int) (cool * 1000)
                + "ms\nBIAS=" + (int) biasK
                + " " + debugReason;
    }
}
