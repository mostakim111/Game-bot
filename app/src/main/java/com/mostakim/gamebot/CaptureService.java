package com.mostakim.gamebot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.nio.ByteBuffer;

public class CaptureService extends Service {

    MediaProjection mp;
    VirtualDisplay vd;
    ImageReader ir;

    Handler h = new Handler(Looper.getMainLooper());

    static final int W = 540, H = 1170, STEP = 6;
    static final int X0 = 60, X1 = 480;
    static final int Y0 = 350, Y1 = 870;
    static final int THR = 35;

    static final int NR = 4;

    final int gw = (X1 - X0) / STEP;
    final int gh = (Y1 - Y0) / STEP;

    int[][] ring = new int[NR][];
    int ringPos = 0, ringN = 0;
    int[] ref = null;

    int[] bx = new int[16];
    int[] by = new int[16];

    int nb = 0;

    Tracker tr = new Tracker();
    int cartX = -1;

    SkyVision sv = new SkyVision();
    SkyCtl ctl = new SkyCtl();

    double gapC = -1;

    // ---------------- MY LIST (চার্ট) পড়ার অংশ ----------------
    // সব মান ক্যাপচার ছবির স্কেলে (পুরো স্ক্রিনের অর্ধেক)।
    // স্ক্রিনশটে আইকনের কেন্দ্র: y≈430, x≈223/345/465/587/708, SALE≈868 (পূর্ণ স্কেল)
    static final int LIST_Y = 215;
    static final int[] SLOT_X = {111, 172, 232, 293, 354, 434};
    static final int NSLOT = 6;          // শেষটা (৫ নম্বর) SALE ট্যাগ, সবসময় চাই
    static final int NBK = 18;           // হিউ বাকেট
    static final int BADGE_DX = 18;      // সবুজ সংখ্যা-ব্যাজ আইকনের ডানে-উপরে
    static final int BADGE_DY = -18;
    static final float MIN_SIM = 0.50f;  // এর নিচে মিল হলে ধরব না

    float[][] slotSig = new float[NSLOT][];
    boolean[] need = new boolean[NSLOT];
    int nNeed = 0;
    int frameNo = 0;
    int lastSlot = -1;
    float lastSim = 0;
    final float[] hsv = new float[3];

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public int onStartCommand(
            Intent in, int flags, int id) {

        NotificationManager nm =
                getSystemService(NotificationManager.class);

        nm.createNotificationChannel(
                new NotificationChannel(
                        "cap",
                        "Capture",
                        NotificationManager.IMPORTANCE_LOW
                )
        );

        Notification n =
                new Notification.Builder(this, "cap")
                        .setContentTitle("GameBot capture")
                        .setSmallIcon(
                                android.R.drawable.ic_dialog_info
                        )
                        .build();

        startForeground(
                1,
                n,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        );

        int code = in.getIntExtra("code", 0);

        Intent data = in.getParcelableExtra("data");

        MediaProjectionManager m =
                getSystemService(MediaProjectionManager.class);

        mp = m.getMediaProjection(code, data);

        mp.registerCallback(
                new MediaProjection.Callback() {
                    @Override
                    public void onStop() {}
                },
                h
        );

        ir = ImageReader.newInstance(
                W, H,
                PixelFormat.RGBA_8888,
                2
        );

        vd = mp.createVirtualDisplay(
                "cap",
                W, H,
                getResources().getDisplayMetrics().densityDpi / 2,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                ir.getSurface(),
                null,
                h
        );

        Link.target = -1;
        Link.start();

        ir.setOnImageAvailableListener(r -> {

            Image im = r.acquireLatestImage();

            if (im == null) return;

            try {
                process(im);
            } finally {
                im.close();
            }

        }, h);

        return START_NOT_STICKY;
    }

    // ---------------- রঙ-সিগনেচার ----------------

    // (cx, cy) কেন্দ্রের চারপাশের প্যাচ থেকে হিউ-হিস্টোগ্রাম।
    // skipBadge=true হলে আইকনের ডানে-উপরের কোণ (সবুজ ব্যাজ) বাদ যায়।
    float[] sig(ByteBuffer buf, int rs, int ps, int cx, int cy, boolean skipBadge) {
        float[] hist = new float[NBK];
        int n = 0;

        for (int dy = -16; dy <= 16; dy += 2) {
            for (int dx = -16; dx <= 16; dx += 2) {

                if (skipBadge && dx > 6 && dy < -6) continue;

                int x = cx + dx;
                int y = cy + dy;

                if (x < 0 || y < 0 || x >= W || y >= H) continue;

                int o = y * rs + x * ps;

                int r = buf.get(o) & 0xff;
                int g = buf.get(o + 1) & 0xff;
                int b = buf.get(o + 2) & 0xff;

                Color.RGBToHSV(r, g, b, hsv);

                // ধূসর / সাদা / কালো / ফ্যাকাশে ব্যাকগ্রাউন্ড বাদ
                if (hsv[1] < 0.28f || hsv[2] < 0.30f) continue;

                int k = ((int) (hsv[0] / (360f / NBK))) % NBK;

                // পাশের বাকেটেও অর্ধেক ওজন, যাতে লাল (০°/৩৬০°) না ভাঙে
                hist[k] += 1f;
                hist[(k + 1) % NBK] += 0.5f;
                hist[(k + NBK - 1) % NBK] += 0.5f;
                n++;
            }
        }

        if (n < 12) return null;

        float sum = 0;
        for (int i = 0; i < NBK; i++) sum += hist[i];
        for (int i = 0; i < NBK; i++) hist[i] /= sum;

        return hist;
    }

    float sim(float[] a, float[] b) {
        float s = 0;
        for (int i = 0; i < NBK; i++) s += Math.min(a[i], b[i]);
        return s;
    }

    // (cx, cy) এ সবুজ গোল সংখ্যা-ব্যাজ আছে কি না
    boolean badge(ByteBuffer buf, int rs, int ps, int cx, int cy) {
        int c = 0;

        for (int dy = -6; dy <= 6; dy += 2) {
            for (int dx = -6; dx <= 6; dx += 2) {

                int x = cx + dx;
                int y = cy + dy;

                if (x < 0 || y < 0 || x >= W || y >= H) continue;

                int o = y * rs + x * ps;

                int r = buf.get(o) & 0xff;
                int g = buf.get(o + 1) & 0xff;
                int b = buf.get(o + 2) & 0xff;

                if (g > 110 && g - r > 50 && g - b > 20) c++;
            }
        }

        return c >= 12;
    }

    void readList(ByteBuffer buf, int rs, int ps) {

        int n = 0;

        for (int k = 0; k < NSLOT; k++) {

            float[] s = sig(buf, rs, ps, SLOT_X[k], LIST_Y, k < NSLOT - 1);

            // নতুন সিগনেচার ভালো হলে বদলাই, না হলে আগেরটা রাখি
            if (s != null) slotSig[k] = s;

            if (k == NSLOT - 1) {
                need[k] = slotSig[k] != null; // SALE সবসময় চাই
            } else {
                need[k] = slotSig[k] != null
                        && badge(buf, rs, ps,
                        SLOT_X[k] + BADGE_DX, LIST_Y + BADGE_DY);
                if (need[k]) n++;
            }
        }

        nNeed = n;
    }

    // এই সিগনেচারের আইটেম কি ধরা উচিত?
    boolean wanted(float[] s) {

        if (!Bot.filter) return true;

        // চার্ট পড়তে না পারলে ফিল্টার ছাড়াই চলবে
        if (nNeed == 0) return true;

        if (s == null) return false;

        int best = -1;
        float bs = 0;

        for (int k = 0; k < NSLOT; k++) {
            if (slotSig[k] == null) continue;
            float v = sim(s, slotSig[k]);
            if (v > bs) {
                bs = v;
                best = k;
            }
        }

        lastSlot = best;
        lastSim = bs;

        if (best < 0 || bs < MIN_SIM) return false;

        return need[best];
    }

    // ---------------- আগের কোড ----------------

    boolean chg(int[] cur, int gy, int gx) {

        int i = gy * gw + gx;

        return Math.abs(cur[i] - ref[i]) > THR;
    }

    void findBlobs(int[] cur, ByteBuffer buf, int rs, int ps) {

        nb = 0;

        for (int gy = gh - 1; gy >= 0; gy--) {

            int gx = 0;

            while (gx < gw) {

                if (!chg(cur, gy, gx)) {
                    gx++;
                    continue;
                }

                int cnt = 0;
                int sum = 0;
                int last = gx;

                while (gx < gw && gx - last <= 2) {

                    if (chg(cur, gy, gx)) {
                        cnt++;
                        sum += gx;
                        last = gx;
                    }

                    gx++;
                }

                if (cnt < 4 || cnt > 16) continue;

                int px = X0 + (sum / cnt) * STEP; // ক্যাপচার স্কেল
                int py = Y0 + gy * STEP;

                int x = px * 2;
                int y = py * 2;

                boolean same = false;

                for (int k = 0; k < nb; k++) {

                    if (Math.abs(bx[k] - x) < 140
                            && by[k] - y <= 120) {

                        same = true;
                        break;
                    }
                }

                if (same || nb >= 16) continue;

                // ব্লবের y হলো আইটেমের নিচের কিনারা, তাই প্যাচ একটু উপরে
                float[] s = sig(buf, rs, ps, px, py - 22, false);

                if (!wanted(s)) continue;

                bx[nb] = x;
                by[nb] = y;

                nb++;
            }
        }
    }

    int findCart(ByteBuffer buf, int rs, int ps) {

        int best = 0;
        int cx = -1;

        for (int y = 1004; y <= 1016; y += 3) {

            int c = 0;
            int mn = 9999;
            int mx = -1;

            for (int x = 20; x < 520; x += 2) {

                int o = y * rs + x * ps;

                int r = buf.get(o) & 0xff;
                int g = buf.get(o + 1) & 0xff;
                int b = buf.get(o + 2) & 0xff;

                if (r > 180 && g < 100
                        && b > 40 && b < 170) {

                    c++;

                    if (x < mn) mn = x;
                    if (x > mx) mx = x;
                }
            }

            if (c > best && c >= 25) {

                best = c;
                cx = mn + mx;
            }
        }

        return cx;
    }

    void skyStep(ByteBuffer buf, int rs, int ps) {

        if (!Bot.running) {

            ctl.reset();
            gapC = -1;

            Bot.info =
                    "SKY: থেমে আছে\n" + Link.state;

            return;
        }

        double t =
                System.currentTimeMillis() / 1000.0;

        sv.analyze(buf, rs, ps);

        if (sv.haveGap) {
            gapC = sv.gapC;
        }

        double target =
                gapC > 0 ? gapC : 1350;

        if (sv.haveCart) {

            ctl.lat = Bot.skyLat;
            ctl.cool = Bot.skyCool;
            ctl.biasK = Bot.skyBias;

            if (ctl.update(t, sv.cartY, target)) {
                Link.flapSeq++;
            }
        }

        Bot.info =
                "SKY cart=" +
                        (sv.haveCart ? (int) sv.cartY : -1) +
                        " gap=" + (int) target +
                        (sv.haveGap ? "" : "?") +
                        " flap=" + ctl.flaps +
                        "\n" + ctl.debugText() +
                        "\n" + Link.state;
    }

    String listText() {
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < NSLOT - 1; k++) {
            sb.append(need[k] ? '1' : '0');
        }
        return sb.toString();
    }

    void process(Image im) {

        Image.Plane p = im.getPlanes()[0];

        ByteBuffer buf = p.getBuffer();

        int rs = p.getRowStride();
        int ps = p.getPixelStride();

        if (Bot.mode == 1) {

            skyStep(buf, rs, ps);

            return;
        }

        // চার্ট প্রতি ৪ ফ্রেমে একবার পড়ি
        if ((frameNo++ & 3) == 0) {
            readList(buf, rs, ps);
        }

        int[] cur = new int[gw * gh];

        for (int gy = 0; gy < gh; gy++) {

            for (int gx = 0; gx < gw; gx++) {

                int x = X0 + gx * STEP;
                int y = Y0 + gy * STEP;

                int o = y * rs + x * ps;

                int r = buf.get(o) & 0xff;
                int g = buf.get(o + 1) & 0xff;
                int b = buf.get(o + 2) & 0xff;

                cur[gy * gw + gx] =
                        (r * 3 + g * 6 + b) / 10;
            }
        }

        ref = (ringN >= NR)
                ? ring[ringPos]
                : null;

        if (Bot.running && ref != null) {

            long now = System.currentTimeMillis();

            cartX = findCart(buf, rs, ps);

            findBlobs(cur, buf, rs, ps);

            tr.holdAfter = Bot.catchHold;

            int tg = tr.update(
                    bx, by, nb, now
            );

            String flt =
                    "\nFLT:" + (Bot.filter ? "ON" : "OFF")
                            + " list=" + listText()
                            + " m=" + lastSlot
                            + "/" + (int) (lastSim * 100);

            if (tg > 0) {

                int aim = Math.max(
                        150,
                        Math.min(930, tg + Bot.catchBias)
                );

                Link.target = aim;

                Bot.info =
                        "লক্ষ্য x=" + aim +
                                " cart=" + cartX +
                                " আইটেম=" + tr.nTracks +
                                " গতি=" + (int) tr.vy +
                                flt +
                                "\n" + Link.state;

            } else {

                Bot.info =
                        "কিছু দেখছি না cart=" +
                                cartX + flt +
                                "\n" + Link.state;
            }

        } else if (!Bot.running) {

            tr = new Tracker();

            Bot.info =
                    "থেমে আছে list=" + listText() +
                            "\n" + Link.state;
        }

        ring[ringPos] = cur;

        ringPos = (ringPos + 1) % NR;

        if (ringN < NR) {
            ringN++;
        }
    }

    @Override
    public void onDestroy() {

        Bot.running = false;

        Link.shutdown();

        if (vd != null) vd.release();
        if (ir != null) ir.close();
        if (mp != null) mp.stop();
    }
}
