package com.slither.cyemer.module.implementation.combat;

import com.slither.cyemer.mixin.MinecraftClientAccessor;
import com.slither.cyemer.module.BooleanSetting;
import com.slither.cyemer.module.Category;
import com.slither.cyemer.module.Module;
import com.slither.cyemer.module.SliderSetting;
import com.slither.cyemer.util.PhysicalKeys;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.class_1268;
import net.minecraft.class_1792;
import net.minecraft.class_1799;
import net.minecraft.class_1802;
import net.minecraft.class_1887;
import net.minecraft.class_1890;
import net.minecraft.class_1893;
import net.minecraft.class_2338;
import net.minecraft.class_2350;
import net.minecraft.class_239;
import net.minecraft.class_243;
import net.minecraft.class_2561;
import net.minecraft.class_2680;
import net.minecraft.class_3481;
import net.minecraft.class_3959;
import net.minecraft.class_3965;
import net.minecraft.class_6880;
import net.minecraft.class_746;
import net.minecraft.class_7924;

/**
 * Bow, rail, TNT minecart: a flaming arrow lights the cart as it lands.
 *
 * The arrow is shot first and the rail and cart are placed after, so it only
 * works if the arrow comes down on the cart, and only after the cart exists.
 * Shooting along the crosshair does neither reliably: a short draw is a slow
 * arrow that drops about a block over a few blocks, so it lands short or
 * sticks in the ground before the cart is there.
 *
 * With Predict Arrow on, the shot is aimed for the cart instead. The arrow is
 * simulated by the game's own rules (it moves, then loses 1% speed, then
 * falls 0.05; its hit box around entities grows from 0 to 0.3 over its first
 * ticks; blocks stop it) against the cart's box on the rail you are looking
 * at. Of the aims that hit, it takes the middle of the widest band that still
 * hits if the server counts the draw a tick shorter or longer than we did,
 * and that only arrives after the cart is placed. The view turns to that aim
 * for the one tick the server reads it at release, then back to the block, so
 * the rail and cart go exactly where you looked.
 *
 * The cart explodes only for a burning arrow: the bow needs Flame.
 */
@Environment(EnvType.CLIENT)
public class InstaCart extends Module {
    private final SliderSetting railDelayMin = new SliderSetting("Rail Delay Min", 50.0, 0.0, 500.0, 0);
    private final SliderSetting railDelayMax = new SliderSetting("Rail Delay Max", 150.0, 0.0, 500.0, 0);
    /** Bow draw time, in tens of milliseconds. */
    private final SliderSetting cooldownMin = new SliderSetting("Min Cooldown", 25.0, 0.0, 100.0, 0);
    private final SliderSetting cooldownMax = new SliderSetting("Max Cooldown", 25.0, 0.0, 100.0, 0);
    private final SliderSetting cartDelayMin = new SliderSetting("Cart Delay Min", 50.0, 0.0, 500.0, 0);
    private final SliderSetting cartDelayMax = new SliderSetting("Cart Delay Max", 150.0, 0.0, 500.0, 0);
    private final BooleanSetting swapBack = new BooleanSetting("Swap Back", true);
    private final BooleanSetting predictArrow = new BooleanSetting("Predict Arrow", true);

    /** A bow drawn for fewer ticks than this does not fire at all. */
    private static final int MIN_DRAW = 3;
    private static final int MAX_DRAW = 20;
    /** How far from the set draw time the aim may move the draw to find a sure shot. */
    private static final int MAX_DRAW_SHIFT = 3;
    private static final int MAX_STEPS = 60;
    private static final double PITCH_STEP = 0.5;
    private static boolean warnedNoFlame = false;

    private final Random random = new Random();
    private boolean running = false;
    private int tick = 0;
    private int drawTicks;
    private int railAt;
    private int cartAt;
    private int doneAt;
    private int cartOffset;
    private int bowSlot;
    private int railSlot;
    private int cartSlot;
    private int originalSlot = -1;
    private boolean pressedUse = false;
    private float lookYaw;
    private float lookPitch;
    private Aim aim;
    private boolean aimApplied = false;
    private class_2338 rail;
    private boolean needRail;
    private class_3965 railHit;
    private class_3965 cartHit;

    private record Aim(float yaw, float pitch, int draw, int flight) {
    }

    public InstaCart() {
        super("InstaCart", "Shoots a flaming arrow, places a rail and a TNT minecart where it lands.", Category.COMBAT);
        this.addSetting(this.railDelayMin);
        this.addSetting(this.railDelayMax);
        this.addSetting(this.cooldownMin);
        this.addSetting(this.cooldownMax);
        this.addSetting(this.cartDelayMin);
        this.addSetting(this.cartDelayMax);
        this.addSetting(this.swapBack);
        this.addSetting(this.predictArrow);
    }

    @Override
    public void onEnable() {
        class_746 player = this.mc.field_1724;
        if (player == null || this.mc.field_1687 == null || this.mc.field_1761 == null) {
            this.toggle();
            return;
        }
        this.running = false;
        this.originalSlot = player.method_31548().method_67532();
        if (!(this.mc.field_1765 instanceof class_3965 hit) || hit.method_17783() == class_239.class_240.field_1333) {
            this.say("look at the block to put the cart on");
            this.toggle();
            return;
        }

        class_2338 hitPos = hit.method_17777();
        if (this.mc.field_1687.method_8320(hitPos).method_26164(class_3481.field_15463)) {
            this.rail = hitPos;
            this.needRail = false;
        } else {
            this.rail = hitPos.method_10093(hit.method_17780());
            this.needRail = true;
            if (!this.mc.field_1687.method_8320(this.rail).method_45474()) {
                this.say("no room for a rail there");
                this.toggle();
                return;
            }
        }

        this.bowSlot = this.findBow();
        this.railSlot = this.needRail ? this.findRailSlot() : -1;
        this.cartSlot = this.findItemSlot(class_1802.field_8069);
        if (this.bowSlot == -1 || this.cartSlot == -1 || (this.needRail && this.railSlot == -1)) {
            this.say(this.bowSlot == -1 ? "no bow in the hotbar" : this.cartSlot == -1 ? "no TNT minecart in the hotbar" : "no rail in the hotbar");
            this.toggle();
            return;
        }
        class_1799 bow = player.method_31548().method_5438(this.bowSlot);
        if (!player.method_31549().field_7477 && player.method_18808(bow).method_7960()) {
            this.say("no arrows");
            this.toggle();
            return;
        }
        if (!this.hasFlame(bow) && !warnedNoFlame) {
            warnedNoFlame = true;
            this.say("this bow has no Flame, so its arrow can't light the cart");
        }

        this.lookYaw = player.method_36454();
        this.lookPitch = player.method_36455();
        this.railHit = hit;
        this.cartHit = new class_3965(this.railTopPoint(player), class_2350.field_11036, this.rail, false);

        int draw = Math.max(MIN_DRAW, (int) Math.round(this.getDelay(this.cooldownMin.getValue() * 10.0, this.cooldownMax.getValue() * 10.0) / 50.0));
        int railTicks = msToTicks(this.getDelay(this.railDelayMin.getValue(), this.railDelayMax.getValue()));
        int cartTicks = msToTicks(this.getDelay(this.cartDelayMin.getValue(), this.cartDelayMax.getValue()));
        // Ticks from the release to the cart being placed.
        this.cartOffset = (this.needRail ? 1 + railTicks : 0) + 1 + cartTicks;

        this.aim = null;
        if (this.predictArrow.isEnabled()) {
            this.aim = this.plan(draw, player.method_23317(), player.method_23318(), player.method_23321());
            if (this.aim == null) {
                this.say("no arrow path lands on that spot, shooting straight");
            } else {
                draw = this.aim.draw();
            }
        }
        this.setTimeline(draw, railTicks);
        this.aimApplied = false;
        this.pressedUse = false;
        this.tick = 0;
        this.running = true;
    }

    private void setTimeline(int draw, int railTicks) {
        this.drawTicks = draw;
        this.railAt = this.needRail ? draw + 1 + railTicks : -1;
        this.cartAt = draw + this.cartOffset;
        this.doneAt = this.cartAt + 2;
    }

    @Override
    public void onTick() {
        if (!this.running) {
            return;
        }
        class_746 player = this.mc.field_1724;
        if (player == null || this.mc.field_1687 == null || this.mc.field_1761 == null) {
            this.finish();
            return;
        }
        int t = this.tick++;

        if (t == 0) {
            this.select(this.bowSlot);
            this.mc.field_1690.field_1904.method_23481(true);
            this.pressedUse = true;
            ((MinecraftClientAccessor) this.mc).useItem();
            return;
        }

        if (t < this.drawTicks) {
            if (!player.method_6115()) {
                this.finish(); // the bow never started drawing
                return;
            }
            if (t == this.drawTicks - 1 && this.aim != null) {
                // The server reads the aim from this tick's movement packet when
                // the release arrives next tick. Solve once more from where the
                // player is now, for the draw already committed to.
                class_243 vel = player.method_18798();
                Aim fresh = this.solveSurest(this.drawTicks, player.method_23317() + vel.field_1352, player.method_23318() + (player.method_24828() ? 0.0 : vel.field_1351), player.method_23321() + vel.field_1350);
                if (fresh != null) {
                    this.aim = fresh;
                }
                player.method_36456(this.aim.yaw());
                player.method_36457(this.aim.pitch());
                this.aimApplied = true;
            }
            return;
        }

        if (t == this.drawTicks) {
            this.releaseUse();
            this.restoreLook(player);
        }
        if (t == this.railAt) {
            this.select(this.railSlot);
            this.place(this.railHit);
        }
        if (t == this.cartAt) {
            this.select(this.cartSlot);
            this.place(this.cartHit);
        }
        if (t >= this.doneAt) {
            this.finish();
        }
    }

    /** Turned off halfway through: let go of right click, put the view and the slot back. */
    @Override
    public void onDisable() {
        if (this.running) {
            this.cleanUp();
        }
    }

    private void finish() {
        this.cleanUp();
        this.toggle();
    }

    private void cleanUp() {
        this.running = false;
        this.releaseUse();
        if (this.mc.field_1724 != null) {
            this.restoreLook(this.mc.field_1724);
            if (this.swapBack.isEnabled() && this.originalSlot != -1) {
                this.select(this.originalSlot);
            }
        }
        this.originalSlot = -1;
    }

    private void releaseUse() {
        if (this.pressedUse) {
            PhysicalKeys.release(this.mc.field_1690.field_1904);
            this.pressedUse = false;
        }
    }

    private void restoreLook(class_746 player) {
        if (this.aimApplied) {
            player.method_36456(this.lookYaw);
            player.method_36457(this.lookPitch);
            this.aimApplied = false;
        }
    }

    private void select(int slot) {
        if (slot >= 0 && this.mc.field_1724.method_31548().method_67532() != slot) {
            this.mc.field_1724.method_31548().method_61496(slot);
        }
    }

    private void place(class_3965 hit) {
        if (this.mc.field_1761.method_2896(this.mc.field_1724, class_1268.field_5808, hit).method_23665()) {
            this.mc.field_1724.method_6104(class_1268.field_5808);
        }
    }

    /**
     * Where the original look ray meets the top of the rail, so clicking the
     * rail to put the cart on it matches where the player is looking.
     */
    private class_243 railTopPoint(class_746 player) {
        class_243 eye = new class_243(player.method_23317(), player.method_23320(), player.method_23321());
        class_243 dir = player.method_5720();
        double top = this.rail.method_10264() + 0.125;
        if (dir.field_1351 < -1.0E-4) {
            double k = (top - eye.field_1351) / dir.field_1351;
            if (k > 0) {
                double x = clamp(eye.field_1352 + dir.field_1352 * k, this.rail.method_10263() + 0.01, this.rail.method_10263() + 0.99);
                double z = clamp(eye.field_1350 + dir.field_1350 * k, this.rail.method_10260() + 0.01, this.rail.method_10260() + 0.99);
                return new class_243(x, top, z);
            }
        }
        return new class_243(this.rail.method_10263() + 0.5, top, this.rail.method_10260() + 0.5);
    }

    // ------------------------------------------------------------- the aim

    /**
     * The surest aim: at the set draw time if a sure shot exists there,
     * otherwise up to a few ticks either side. "Sure" first means it hits for
     * the draw a tick short, exact and a tick long; failing that, exact and one
     * neighbour; failing that, exact only.
     */
    private Aim plan(int draw, double x, double y, double z) {
        for (int need = 6; need >= 4; need--) {
            for (int shift = 0; shift <= MAX_DRAW_SHIFT; shift++) {
                for (int sign : shift == 0 ? new int[]{1} : new int[]{1, -1}) {
                    int d = draw + sign * shift;
                    if (d < MIN_DRAW || d > MAX_DRAW) {
                        continue;
                    }
                    Aim a = this.solve(d, x, y, z, need);
                    if (a != null) {
                        return a;
                    }
                }
            }
        }
        return null;
    }

    /** The surest aim at exactly this draw, or null. */
    private Aim solveSurest(int draw, double x, double y, double z) {
        for (int need = 6; need >= 4; need--) {
            Aim a = this.solve(draw, x, y, z, need);
            if (a != null) {
                return a;
            }
        }
        return null;
    }

    /**
     * Scans the pitch, scores each aim (4 for a hit at this draw, 1 more for
     * each neighbouring draw that also hits), and returns the middle of the
     * best band scoring at least {@code need}. A band at least 1.5 degrees
     * wide beats a thinner one, whose middle the arrow's random spread can
     * miss; then the one that lands soonest; then the widest. Null if no aim
     * scores that much.
     */
    private Aim solve(int draw, double x, double y, double z, int need) {
        class_746 player = this.mc.field_1724;
        double eyeOffset = player.method_23320() - player.method_23318();
        class_243 start = new class_243(x, y + eyeOffset - 0.1, z);
        class_243 vel = player.method_18798();
        double mx = vel.field_1352;
        double my = player.method_24828() ? 0.0 : vel.field_1351;
        double mz = vel.field_1350;
        double[] speeds = {speed(draw - 1), speed(draw), speed(draw + 1)};
        int minStep = this.cartOffset + 2;

        double tx = this.rail.method_10263() + 0.5 - start.field_1352;
        double tz = this.rail.method_10260() + 0.5 - start.field_1350;
        double th = Math.sqrt(tx * tx + tz * tz);
        double ux = th < 1.0E-6 ? 0.0 : tx / th;
        double uz = th < 1.0E-6 ? 1.0 : tz / th;

        int n = (int) Math.round(178.0 / PITCH_STEP) + 1;
        int[] score = new int[n];
        int[] flight = new int[n];
        float[] yaws = new float[n];
        for (int i = 0; i < n; i++) {
            double pitch = -89.0 + i * PITCH_STEP;
            double cosP = Math.cos(Math.toRadians(pitch));
            // Pick the yaw so that the horizontal launch plus the player's own
            // motion points at the cart.
            double a = speeds[1] * cosP;
            double dm = ux * mx + uz * mz;
            double disc = dm * dm - (mx * mx + mz * mz) + a * a;
            double wx = ux;
            double wz = uz;
            if (a > 1.0E-6 && disc > 0) {
                double k = dm + Math.sqrt(disc);
                wx = (ux * k - mx) / a;
                wz = (uz * k - mz) / a;
            }
            float yaw = (float) Math.toDegrees(Math.atan2(-wx, wz));
            yaws[i] = yaw;
            int s = 0;
            for (int v = 0; v < 3; v++) {
                int f = this.flight(start, yaw, (float) pitch, speeds[v], mx, my, mz, minStep);
                if (f > 0) {
                    s += v == 1 ? 4 : 1;
                    if (v == 1) {
                        flight[i] = f;
                    }
                }
            }
            score[i] = s;
        }

        // Bands of neighbouring pitches that all score enough.
        List<int[]> bands = new ArrayList<>();
        int from = -1;
        for (int i = 0; i <= n; i++) {
            boolean ok = i < n && score[i] >= need && score[i] >= 4;
            if (ok && from < 0) {
                from = i;
            } else if (!ok && from >= 0) {
                bands.add(new int[]{from, i - 1});
                from = -1;
            }
        }
        int[] best = null;
        for (int[] band : bands) {
            if (best == null || this.better(band, best, flight)) {
                best = band;
            }
        }
        if (best == null) {
            return null;
        }
        int mid = (best[0] + best[1]) / 2;
        return new Aim(yaws[mid], (float) (-89.0 + mid * PITCH_STEP), draw, flight[mid]);
    }

    private boolean better(int[] a, int[] b, int[] flight) {
        int wideEnough = (int) Math.ceil(1.5 / PITCH_STEP);
        boolean aWide = a[1] - a[0] + 1 >= wideEnough;
        boolean bWide = b[1] - b[0] + 1 >= wideEnough;
        if (aWide != bWide) {
            return aWide;
        }
        int fa = flight[(a[0] + a[1]) / 2];
        int fb = flight[(b[0] + b[1]) / 2];
        if (fa != fb) {
            return fa < fb;
        }
        return a[1] - a[0] > b[1] - b[0];
    }

    /**
     * Flies the arrow and returns the tick it hits the cart's box, or -1 if a
     * block stops it first or it never gets there. The cart only counts from
     * {@code minStep} on, which is after it has been placed, with a tick to
     * spare for the server; an arrow that passes the spot earlier flies on into
     * the ground.
     */
    private int flight(class_243 start, float yaw, float pitch, double speed, double mx, double my, double mz, int minStep) {
        if (speed <= 0) {
            return -1;
        }
        double r = Math.PI / 180.0;
        double vx = -Math.sin(yaw * r) * Math.cos(pitch * r) * speed + mx;
        double vy = -Math.sin(pitch * r) * speed + my;
        double vz = Math.cos(yaw * r) * Math.cos(pitch * r) * speed + mz;
        double px = start.field_1352;
        double py = start.field_1351;
        double pz = start.field_1350;
        double bx = this.rail.method_10263();
        double by = this.rail.method_10264();
        double bz = this.rail.method_10260();
        for (int k = 1; k <= MAX_STEPS; k++) {
            double qx = px + vx;
            double qy = py + vy;
            double qz = pz + vz;
            class_3965 block = this.mc.field_1687.method_17742(new class_3959(
                new class_243(px, py, pz), new class_243(qx, qy, qz),
                class_3959.class_3960.field_17558, class_3959.class_242.field_1348, this.mc.field_1724));
            boolean stuck = block.method_17783() != class_239.class_240.field_1333;
            double ex = qx;
            double ey = qy;
            double ez = qz;
            if (stuck) {
                class_243 at = block.method_17784();
                ex = at.field_1352;
                ey = at.field_1351;
                ez = at.field_1350;
            }
            if (k >= minStep) {
                // The arrow's age during this step is k - 1; its margin around
                // entities is (age - 2) / 20, between 0 and 0.3.
                double m = Math.max(0.0, Math.min(0.3, (k - 3) / 20.0));
                if (segmentHitsBox(px, py, pz, ex, ey, ez,
                        bx + 0.01 - m, by + 0.0625 - m, bz + 0.01 - m,
                        bx + 0.99 + m, by + 0.7625 + m, bz + 0.99 + m)) {
                    return k;
                }
            }
            if (stuck) {
                return -1;
            }
            px = qx;
            py = qy;
            pz = qz;
            vx *= 0.99;
            vy = vy * 0.99 - 0.05;
            vz *= 0.99;
            if (vy < 0 && py < by - 2.0) {
                return -1;
            }
        }
        return -1;
    }

    private static boolean segmentHitsBox(double px, double py, double pz, double qx, double qy, double qz,
                                          double x0, double y0, double z0, double x1, double y1, double z1) {
        double t0 = 0.0;
        double t1 = 1.0;
        double[] p = {px, py, pz};
        double[] d = {qx - px, qy - py, qz - pz};
        double[] lo = {x0, y0, z0};
        double[] hi = {x1, y1, z1};
        for (int i = 0; i < 3; i++) {
            if (Math.abs(d[i]) < 1.0E-12) {
                if (p[i] < lo[i] || p[i] > hi[i]) {
                    return false;
                }
            } else {
                double a = (lo[i] - p[i]) / d[i];
                double b = (hi[i] - p[i]) / d[i];
                if (a > b) {
                    double s = a;
                    a = b;
                    b = s;
                }
                t0 = Math.max(t0, a);
                t1 = Math.min(t1, b);
                if (t0 > t1) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Arrow speed after {@code ticks} of draw, as BowItem works it out; 0 if the bow would not fire. */
    private static double speed(int ticks) {
        float f = ticks / 20.0F;
        float pull = Math.min(1.0F, (f * f + f * 2.0F) / 3.0F);
        return pull < 0.1F ? 0.0 : pull * 3.0;
    }

    private static int msToTicks(long ms) {
        return (int) Math.ceil(ms / 50.0);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ------------------------------------------------------------- inventory

    /** A bow in the hotbar, one with Flame if there is one. */
    private int findBow() {
        int any = -1;
        for (int i = 0; i < 9; i++) {
            class_1799 stack = this.mc.field_1724.method_31548().method_5438(i);
            if (stack.method_7909() == class_1802.field_8102) {
                if (this.hasFlame(stack)) {
                    return i;
                }
                if (any == -1) {
                    any = i;
                }
            }
        }
        return any;
    }

    private boolean hasFlame(class_1799 stack) {
        try {
            class_6880<class_1887> flame = this.mc.field_1687.method_30349().method_30530(class_7924.field_41265).method_46747(class_1893.field_9126);
            return class_1890.method_8225(flame, stack) > 0;
        } catch (Exception e) {
            return true; // can't tell; don't warn
        }
    }

    private int findRailSlot() {
        for (int i = 0; i < 9; i++) {
            class_1799 stack = this.mc.field_1724.method_31548().method_5438(i);
            if (stack != null && !stack.method_7960()) {
                class_1792 item = stack.method_7909();
                if (item == class_1802.field_8129 || item == class_1802.field_8848) {
                    return i;
                }
            }
        }
        return -1;
    }

    private int findItemSlot(class_1792 item) {
        for (int i = 0; i < 9; i++) {
            class_1799 stack = this.mc.field_1724.method_31548().method_5438(i);
            if (stack != null && !stack.method_7960() && stack.method_7909() == item) {
                return i;
            }
        }
        return -1;
    }

    private long getDelay(double min, double max) {
        return min >= max ? (long) min : (long) (min + this.random.nextDouble() * (max - min));
    }

    private void say(String message) {
        if (this.mc.field_1724 != null) {
            this.mc.field_1724.method_7353(class_2561.method_43470("§b[Cyemer]§r §7InstaCart: " + message), false);
        }
    }
}
