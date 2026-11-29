
package com.mostakim.gamebot;

/** Sky Cart Controller with live debugging. */
public class SkyCtl {

    static final int N = 8;

    final double[] ts = new double[N];
    final double[] ys = new double[N];

    int cnt = 0;
    int pos = 0;

    public double lat = 0.18;
    public double cool = 0.20;

    public double hEst = 110;
    public double biasK = 0;

    public double vy = 0;
    public double gEst = 2500;

    double prevVy = 0;
    double prevVyT = -1;

    double lastTap = -10;
    double tapY = 0;
    double apexY = 0;

    boolean tracking = false;

    public int flaps = 0;

    // Debug values
    public double debugYP = 0;
    public double debugTHR = 0;
    public double debugTarget = 0;
    public double debugY = 0;
    public double debugG = 0;
    public double debugH = 0;
    public double debugVy = 0;

    public String debugReason = "WAIT";

    public void reset() {

        cnt = 0;
        pos = 0;

        lastTap = -10;
        tracking = false;

        vy = 0;
        flaps = 0;

        prevVyT = -1;
        prevVy = 0;

        debugYP = 0;
        debugTHR = 0;
        debugTarget = 0;
        debugY = 0;
        debugG = gEst;
        debugH = hEst;
        debugVy = 0;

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

            if (t - ts[i] > 0.14) break;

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

        if (prevVyT > 0
                && t - prevVyT >= 0.12
                && t - lastTap > lat + 0.30
                && vy > 60
                && prevVy > 20) {

            double g = (vy - prevVy) / (t - prevVyT);

            if (g > 600 && g < 9000) {

                gEst = 0.9 * gEst + 0.1 * g;
            }

            prevVy = vy;
            prevVyT = t;

        } else if (prevVyT < 0 || t - prevVyT > 0.30) {

            prevVy = vy;
            prevVyT = t;
        }
    }

    /** Main controller */
    public boolean update(double t, double y, double target) {

        pushSample(t, y);

        if (tracking) {

            if (y < apexY) {
                apexY = y;
            }

            if (vy > 40 && t - lastTap > 0.08) {

                double rise = tapY - apexY;

                if (rise > 15 && rise < 600) {

                    hEst = 0.7 * hEst + 0.3 * rise;
                }

                tracking = false;
            }

            if (t - lastTap > 1.2) {
                tracking = false;
            }
        }

        double yp =
                y + vy * lat + 0.5 * gEst * lat * lat;

        double thr =
                target + hEst * 0.5 + biasK;

        // Save debug values
        debugYP = yp;
        debugTHR = thr;
        debugTarget = target;
        debugY = y;
        debugG = gEst;
        debugH = hEst;
        debugVy = vy;

        boolean shouldFlap =
                yp > thr && t - lastTap >= cool;

        if (shouldFlap) {

            debugReason = "FLAP";

            lastTap = t;
            tapY = y;
            apexY = y;

            tracking = true;
            flaps++;

            return true;
        }

        if (t - lastTap < cool) {
            debugReason = "COOLDOWN";
        } else if (yp > thr) {
            debugReason = "WAIT";
        } else {
            debugReason = "SAFE";
        }

        return false;
    }

    /** Debug text for overlay */
    public String debugText() {

        return String.format(
                java.util.Locale.US,
                "Y=%.0f VY=%.0f\n" +
                "YP=%.0f THR=%.0f\n" +
                "H=%.0f G=%.0f\n" +
                "LAT=%.0fms COOL=%.0fms\n" +
                "BIAS=%.0f %s",
                debugY,
                debugVy,
                debugYP,
                debugTHR,
                debugH,
                debugG,
                lat * 1000,
                cool * 1000,
                biasK,
                debugReason
        );
    }
}
