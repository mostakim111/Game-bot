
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
    // মান ক্যাপচার ছবির স্কেলে (পুরো স্ক্রিনের অর্ধেক)।
    // বট নিজেই চার্টের সবুজ ব্যাজ ও আইকন খুঁজে নেয়।
    static final int LIST_Y = 215;               // ব্যাজ না পেলে ডিফল্ট সারি
    static final int SC_X0 = 76, SC_X1 = 464;    // চার্ট কার্ডের ভেতরের চওড়া
    static final int SC_Y0 = 150, SC_Y1 = 262;   // ব্যাজ খোঁজার উচ্চতা
    static final int MAXS = 10;
    static final int NBK = 18;                   // হিউ বাকেট
    static final int BADGE_DX = 18;              // ব্যাজ আইকনের ডানে-উপরে
    static final int BADGE_DY = -18;
    static final float MIN_SIM = 0.60f;          // লিস্টের আইটেমের সাথে এর নিচে মিল হলে ধরব না
    static final float NEG_MIN = 0.75f;          // "চাই না" আইকনের সাথে এর বেশি মিল হলে বাদ দেওয়ার কথা ভাবব
    static final float NEG_GAP = 0.15f;          // এবং চাই-আইকনের চেয়ে এতটা বেশি মিল হলে তবেই বাদ
    static final float MARGIN = 0.10f;           // ভুল আইটেমের মিল এর বেশি হলেই কেবল বাদ দেব

    float[][] slotSig = new float[MAXS][];
    boolean[] need = new boolean[MAXS];
    int nSlots = 0;
    int nNeed = 0;
    int nBadge = 0;
    int cardL = -1, cardR = -1, listRow = -1;
    int frameNo = 0;
    int lastSlot = -1;
    float lastSim = 0;
    int imgW = 0, imgH = 0;
    final float[] hsv = new float[3];

    // এই সেশনে দেখা সব আইকনের সিগনেচার (লিস্টে থাকা বা না থাকা)
    final float[][] lib = new float[48][];
    final boolean[] libWant = new boolean[48];
    int nLib = 0;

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

    // সবুজ গোল সংখ্যা-ব্যাজ আছে কি না
    boolean badge(ByteBuffer buf, int rs, int ps, int cx, int cy) {

        int c = 0;

        for (int dy = -8; dy <= 8; dy += 2) {
            for (int dx = -8; dx <= 8; dx += 2) {

                int x = cx + dx;
                int y = cy + dy;

                if (x < 0 || y < 0 || x >= W || y >= H) continue;

                int o = y * rs + x * ps;

                int r = buf.get(o) & 0xff;
                int g = buf.get(o + 1) & 0xff;
                int b = buf.get(o + 2) & 0xff;

                if (g > 110 && g - r > 60 && g - b > 30) c++;
            }
        }

        return c >= 20;
    }

    // সাদা চার্ট কার্ড নিজে খুঁজে (উপর-নিচ, ডান-বাম) আইকনের জায়গা হিসাব করে।
    // প্রথম আইকন = বাঁ কিনারা + 40, ধাপ = 60.75, SALE = ডান কিনারা - 34.5
    void readList(ByteBuffer buf, int rs, int ps) {

        // ১) সবচেয়ে লম্বা সাদা-সারির ঝাঁক = কার্ড
        int bestS = -1, bestE = -1, curS = -1;

        for (int y = 100; y <= 300; y += 2) {

            int c = 0;

            for (int x = 40; x < 500; x += 4) {

                int o = y * rs + x * ps;

                int r = buf.get(o) & 0xff;
                int g = buf.get(o + 1) & 0xff;
                int b = buf.get(o + 2) & 0xff;

                if (r >= 235 && g >= 235 && b >= 235) c++;
            }

            if (c >= 12) {
                if (curS < 0) curS = y;
                if (bestS < 0 || y - curS > bestE - bestS) {
                    bestS = curS;
                    bestE = y;
                }
            } else {
                curS = -1;
            }
        }

        if (bestS < 0 || bestE - bestS < 50) {
            nSlots = 0;
            nNeed = 0;
            nBadge = 0;
            cardL = -1;
            cardR = -1;
            listRow = -1;
            return;
        }

        final int rowY = (bestS + bestE) / 2 + 5;
        listRow = rowY;

        // ২) কার্ডের ডান-বাম কিনারা (নিচের দিকের সাদা সারিতে)
        final int ry = bestE - 6;

        int cl = -1, cr = -1;

        for (int x = 10; x < W - 10; x++) {

            int o = ry * rs + x * ps;

            int r = buf.get(o) & 0xff;
            int g = buf.get(o + 1) & 0xff;
            int b = buf.get(o + 2) & 0xff;

            if (r >= 235 && g >= 235 && b >= 235) {
                if (cl < 0) cl = x;
                cr = x;
            }
        }

        cardL = cl;
        cardR = cr;

        if (cl < 0 || cr - cl < 150) {
            nSlots = 0;
            nNeed = 0;
            nBadge = 0;
            return;
        }

        // ৩) আইকন ও ব্যাজ
        float first = cl + 40f;
        float saleX = cr - 34.5f;
        float step = 60.75f;

        int n = Math.round((saleX - 80f - first) / step) + 1;
        if (n < 0) n = 0;
        if (n > MAXS - 1) n = MAXS - 1;

        nSlots = n + 1;

        int cnt = 0;
        int nbd = 0;

        for (int k = 0; k <= n; k++) {

            boolean isSale = (k == n);

            int cx = isSale
                    ? Math.round(saleX)
                    : Math.round(first + k * step);

            slotSig[k] = sig(buf, rs, ps, cx, rowY, !isSale);

            if (isSale) {
                need[k] = slotSig[k] != null;
            } else {
                boolean has = badge(buf, rs, ps,
                        cx + BADGE_DX, rowY + BADGE_DY);
                if (has) nbd++;
                need[k] = has && slotSig[k] != null;
                if (need[k]) cnt++;
            }
        }

        // দেখা প্রতিটি আইকন লাইব্রেরিতে রাখি
        for (int k = 0; k <= n; k++) {

            if (slotSig[k] == null) continue;

            boolean known = false;

            for (int i = 0; i < nLib; i++) {
                if (sim(slotSig[k], lib[i]) >= 0.90f) {
                    known = true;
                    break;
                }
            }

            if (!known && nLib < lib.length) lib[nLib++] = slotSig[k];
        }

        // লাইব্রেরির কোনটা এখন লিস্টে "চাই"
        for (int i = 0; i < nLib; i++) {

            boolean w = false;

            for (int k = 0; k <= n; k++) {
                if (need[k] && slotSig[k] != null
                        && sim(lib[i], slotSig[k]) >= 0.78f) {
                    w = true;
                    break;
                }
            }

            libWant[i] = w;
        }

        nNeed = cnt;
        nBadge = nbd;
    }

    // এই সিগনেচারের আইটেম কি ধরা উচিত?
    // লিস্টের আইটেম মিস হলে লাইফ কাটে, ভুল আইটেম ধরলে শুধু পয়েন্ট কমে,
    // তাই সন্দেহ হলে ধরার দিকেই ঝুঁকি।
    boolean wanted(float[] s) {

        if (!Bot.filter) return true;

        // চার্ট পড়তে না পারলে ফিল্টার ছাড়াই চলবে
        if (nNeed == 0) return true;

        if (s == null) return true;

        float bestNeed = 0, bestNo = 0;
        int best = -1;
        float bestAll = 0;

        // লিস্টের "চাই" আইকনগুলোর সাথে মিল
        for (int k = 0; k < nSlots; k++) {

            if (slotSig[k] == null || !need[k]) continue;

            float v = sim(s, slotSig[k]);

            if (v > bestNeed) bestNeed = v;

            if (v > bestAll) {
                bestAll = v;
                best = k;
            }
        }

        // আগে দেখা "চাই না" আইকনগুলোর সাথে মিল
        for (int i = 0; i < nLib; i++) {

            if (libWant[i]) continue;

            float v = sim(s, lib[i]);

            if (v > bestNo) bestNo = v;
        }

        lastSlot = best;
        lastSim = bestAll;

        // লিস্টের আইটেম মিস হলে লাইফ কাটে, তাই ডিফল্টে ধরব।
        // শুধু নিশ্চিত হলে (জানা "চাই না" আইটেমের সাথে অনেক বেশি মিল) বাদ দেব।
        return !(bestNo >= NEG_MIN && bestNo >= bestNeed + NEG_GAP);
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
        for (int k = 0; k < nSlots; k++) {
            sb.append(k == nSlots - 1 ? 'S' : (need[k] ? '1' : '0'));
        }
        sb.append(" b=").append(nBadge).append(" c=").append(cardL).append("-").append(cardR).append(" y=").append(listRow).append(" lib=").append(nLib);
        return sb.toString();
    }

    void process(Image im) {

        Image.Plane p = im.getPlanes()[0];

        ByteBuffer buf = p.getBuffer();

        int rs = p.getRowStride();
        int ps = p.getPixelStride();

        imgW = im.getWidth();
        imgH = im.getHeight();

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
                            " img=" + imgW + "x" + imgH +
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
