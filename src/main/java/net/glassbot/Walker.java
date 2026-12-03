package net.glassbot;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Follows an A* path (see Pathfinder): turns in place at corners, jumps for step-ups, re-plans when it gets
 * stuck or the target moves, and reports "hopeless" if there is no route so jobs can give up cleanly.
 */
final class Walker {
    private final MinecraftClient mc;
    private final Consumer<String> log;
    private final Pathfinder pf = new Pathfinder();

    private List<BlockPos> path;
    private int idx, replans, noProgress, progIdx = -1;
    private boolean hopeless, loggedFirst, plannedLos;
    private Vec3d plannedTarget;
    private double plannedReach, bestDist = 1e9;

    Walker(MinecraftClient mc, Consumer<String> log) { this.mc = mc; this.log = log; }

    Pathfinder pathfinder() { return pf; }

    void reset() {
        path = null;
        idx = 0;
        replans = 0;
        noProgress = 0;
        progIdx = -1;
        hopeless = false;
        loggedFirst = false;
        plannedTarget = null;
        bestDist = 1e9;
    }

    boolean hopeless() { return hopeless; }

    boolean step(Vec3d target, double reach) { return step(target, reach, false, null); }

    /**
     * Returns true once the player's eyes are within `reach` of the target (and, if needLos, can see it) and stops walking.
     * Cells in `ignore` don't block the line of sight (e.g. the chest itself).
     */
    boolean step(Vec3d target, double reach, boolean needLos, Set<Long> ignore) {
        ClientPlayerEntity p = mc.player;
        Vec3d eye = new Vec3d(p.getX(), p.getEyeY(), p.getZ());
        if (eye.distanceTo(target) <= reach && (!needLos || Pathfinder.hasLos(mc.world, eye, target, ignore))) { stop(); return true; }
        if (hopeless) { stop(); return false; }

        boolean stuck = noProgress > 40;
        boolean replan = path == null || plannedTarget == null || plannedReach != reach || plannedLos != needLos
                || plannedTarget.distanceTo(target) > 1.2 || idx >= path.size() || stuck;
        if (replan) {
            if (stuck) {                       // finishing a long partial route is normal; only being stuck counts
                replans++;
                log.accept("stuck - re-planning (" + replans + ")");
            }
            if (replans > 6) { hopeless = true; stop(); log.accept("giving up: kept getting stuck on the way"); return false; }
            plan(p, target, reach, needLos, ignore);
            if (hopeless) { stop(); return false; }
            if (path.isEmpty()) { stop(); return true; }   // already as close as the route allows
        }

        // advance past waypoints we've reached
        while (idx < path.size()) {
            BlockPos wp = path.get(idx);
            double dx = wp.getX() + 0.5 - p.getX(), dz = wp.getZ() + 0.5 - p.getZ();
            if (Math.hypot(dx, dz) < 0.3 && Math.abs(p.getY() - wp.getY()) < 1.3) idx++; else break;
        }
        if (idx >= path.size()) { stop(); return false; }   // end of path: next tick re-plans from here

        BlockPos wp = path.get(idx);
        double tx = wp.getX() + 0.5, tz = wp.getZ() + 0.5;
        double dx = tx - p.getX(), dz = tz - p.getZ(), hd = Math.hypot(dx, dz);

        float want = (float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f;
        float diff = MathHelper.wrapDegrees(want - p.getYaw());
        p.setYaw(p.getYaw() + MathHelper.clamp(diff, -45.0f, 45.0f));
        boolean aligned = Math.abs(diff) < 30.0f;
        mc.options.forwardKey.setPressed(aligned);
        mc.options.sprintKey.setPressed(aligned && longStraight() && p.getHungerManager().getFoodLevel() > 6);

        int curY = (int) Math.floor(p.getY() + 0.1);
        boolean needJump = wp.getY() > curY && hd < 1.4 && p.isOnGround();
        mc.options.jumpKey.setPressed(needJump || noProgress > 12);

        // progress tracking for stuck detection
        if (idx != progIdx) { progIdx = idx; bestDist = 1e9; noProgress = 0; }
        double d = hd + Math.abs(wp.getY() - p.getY()) * 0.5;
        if (d < bestDist - 0.15) { bestDist = d; noProgress = 0; } else noProgress++;
        return false;
    }

    private void plan(ClientPlayerEntity p, Vec3d target, double reach, boolean needLos, Set<Long> ignore) {
        Pathfinder.Result r = pf.find(mc.world, p, new Vec3d(p.getX(), p.getY(), p.getZ()), target, reach, needLos, ignore);
        plannedTarget = target;
        plannedReach = reach;
        plannedLos = needLos;
        path = r.path;
        idx = 0;
        noProgress = 0;
        progIdx = -1;
        bestDist = 1e9;
        if (!loggedFirst || !r.goal) {
            loggedFirst = true;
            log.accept("path: " + path.size() + " steps" + (r.goal ? "" : " (partial, no full route)"));
        }
        if (path.isEmpty() && !r.goal) { hopeless = true; log.accept("no walkable route found"); }
    }

    /** 7+ upcoming nodes in a straight, level, axis-aligned line - safe to sprint. */
    private boolean longStraight() {
        if (path.size() - idx < 7) return false;
        BlockPos a = path.get(idx);
        for (int i = idx + 1; i <= idx + 6; i++) {
            BlockPos b = path.get(i);
            if (b.getY() != a.getY()) return false;
            if (!(b.getX() == a.getX() || b.getZ() == a.getZ())) return false;
        }
        return true;
    }

    void stop() {
        mc.options.forwardKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
    }
}
