package net.glassbot;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * A* over the blocks the client can see. Nodes are "feet" cells. Moves: 8 directions, 1-block step-ups (jump),
 * drops of up to 3 blocks. Avoids water/lava/fire/etc. and cells occupied by other living entities
 * (villagers stand in the way!). The goal is "eyes within `reach` of the target", not a fixed block.
 */
final class Pathfinder {
    static final class Result {
        final List<BlockPos> path;   // excludes the start cell
        final boolean goal;          // false = best-effort partial path
        final double cost;
        Result(List<BlockPos> path, boolean goal, double cost) { this.path = path; this.goal = goal; this.cost = cost; }
    }

    private static final class N {
        final int x, y, z;
        double g, f;
        N parent;
        boolean done;
        N(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
    }

    private static final int MAX_NODES = 12000;
    private static final double W = 1.15;
    private static final int[][] DIRS = { {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1} };
    private static final Set<Block> BAD = Set.of(Blocks.FIRE, Blocks.SOUL_FIRE, Blocks.COBWEB, Blocks.SWEET_BERRY_BUSH,
            Blocks.WITHER_ROSE, Blocks.POWDER_SNOW, Blocks.MAGMA_BLOCK, Blocks.CACTUS, Blocks.CAMPFIRE,
            Blocks.SOUL_CAMPFIRE, Blocks.LAVA);

    private ClientWorld w;
    private double tx, ty, tz, reachDist;
    private boolean needLos;
    private Set<Long> losIgnore;
    private final Map<Long, Boolean> pass = new HashMap<>(), flr = new HashMap<>();
    private final Set<Long> blocked = new HashSet<>();

    // ------------------------------------------------------------ world queries
    private boolean passable(int x, int y, int z) {
        long k = BlockPos.asLong(x, y, z);
        Boolean c = pass.get(k);
        if (c != null) return c;
        boolean r = computePassable(x, y, z, k);
        pass.put(k, r);
        return r;
    }

    private boolean computePassable(int x, int y, int z, long k) {
        if (blocked.contains(k)) return false;
        BlockPos p = new BlockPos(x, y, z);
        BlockState s = w.getBlockState(p);
        if (!s.getFluidState().isEmpty()) return false;
        if (BAD.contains(s.getBlock())) return false;
        VoxelShape sh = s.getCollisionShape(w, p);
        return sh.isEmpty() || sh.getMax(Direction.Axis.Y) <= 0.13;   // air, plants, carpets, buttons...
    }

    /** Can the player stand on top of this block? (full blocks, slabs, lecterns; not fences/walls/hazards) */
    private boolean floor(int x, int y, int z) {
        long k = BlockPos.asLong(x, y, z);
        Boolean c = flr.get(k);
        if (c != null) return c;
        BlockPos p = new BlockPos(x, y, z);
        BlockState s = w.getBlockState(p);
        boolean r = false;
        if (s.getFluidState().isEmpty() && !BAD.contains(s.getBlock())) {
            VoxelShape sh = s.getCollisionShape(w, p);
            if (!sh.isEmpty()) {
                double h = sh.getMax(Direction.Axis.Y);
                r = h >= 0.5 && h <= 1.001;
            }
        }
        flr.put(k, r);
        return r;
    }

    private double h(int x, int y, int z) {
        double dx = x + 0.5 - tx, dy = y + 1.62 - ty, dz = z + 0.5 - tz;
        double base = Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - reachDist);
        if (base <= 0 && needLos && !hasLos(w, new Vec3d(x + 0.5, y + 1.62, z + 0.5), new Vec3d(tx, ty, tz), losIgnore)) return 0.6;
        return base;   // in range but can't see the target: not a goal, keep searching
    }

    /** True if no solid block lies between the two points (cells listed in `ignore`, e.g. the chest itself, are skipped). */
    static boolean hasLos(ClientWorld world, Vec3d from, Vec3d to, Set<Long> ignore) {
        double dx = to.x - from.x, dy = to.y - from.y, dz = to.z - from.z;
        int steps = (int) Math.ceil(Math.sqrt(dx * dx + dy * dy + dz * dz) / 0.2);
        for (int i = 1; i < steps; i++) {
            double t = (double) i / steps;
            double px = from.x + dx * t, py = from.y + dy * t, pz = from.z + dz * t;
            int x = (int) Math.floor(px), y = (int) Math.floor(py), z = (int) Math.floor(pz);
            if (ignore != null && ignore.contains(BlockPos.asLong(x, y, z))) return true;   // reached the target block
            BlockPos bp = new BlockPos(x, y, z);
            VoxelShape sh = world.getBlockState(bp).getCollisionShape(world, bp);
            if (!sh.isEmpty() && sh.getBoundingBox().contains(px - x, py - y, pz - z)) return false;
        }
        return true;
    }

    // ------------------------------------------------------------ search
    Result find(ClientWorld world, Entity self, Vec3d from, Vec3d target, double reach) {
        return find(world, self, from, target, reach, false, null);
    }

    /** needLos: only accept standing spots with a clear line from the eyes to the target (cells in `ignore` don't block). */
    Result find(ClientWorld world, Entity self, Vec3d from, Vec3d target, double reach, boolean los, Set<Long> ignore) {
        this.needLos = los;
        this.losIgnore = ignore;
        this.w = world;
        this.tx = target.x; this.ty = target.y; this.tz = target.z;
        this.reachDist = reach;
        pass.clear();
        flr.clear();
        blocked.clear();

        // other creatures are obstacles (villagers pack the halls we walk through)
        Box area = new Box(Math.min(from.x, target.x) - 8, Math.min(from.y, target.y) - 6, Math.min(from.z, target.z) - 8,
                Math.max(from.x, target.x) + 8, Math.max(from.y, target.y) + 6, Math.max(from.z, target.z) + 8);
        for (LivingEntity e : world.getEntitiesByClass(LivingEntity.class, area, e -> e != self && e.isAlive())) {
            Box b = e.getBoundingBox();
            for (int x = (int) Math.floor(b.minX + 0.01); x <= (int) Math.floor(b.maxX - 0.01); x++)
                for (int y = (int) Math.floor(b.minY + 0.01); y <= (int) Math.floor(b.maxY - 0.01); y++)
                    for (int z = (int) Math.floor(b.minZ + 0.01); z <= (int) Math.floor(b.maxZ - 0.01); z++)
                        blocked.add(BlockPos.asLong(x, y, z));
        }

        int sx = (int) Math.floor(from.x), sz = (int) Math.floor(from.z), sy = (int) Math.floor(from.y + 0.001);
        if (!passable(sx, sy, sz) && passable(sx, sy + 1, sz) && passable(sx, sy + 2, sz)) sy++;   // standing on a lectern/slab
        double limit = Math.hypot(target.x - from.x, target.z - from.z) + 40;

        Map<Long, N> all = new HashMap<>();
        PriorityQueue<N> open = new PriorityQueue<>(Comparator.comparingDouble((N n) -> n.f));
        N start = new N(sx, sy, sz);
        start.f = W * h(sx, sy, sz);
        all.put(BlockPos.asLong(sx, sy, sz), start);
        open.add(start);

        N best = start;
        double bestH = h(sx, sy, sz);
        int expanded = 0;

        while (!open.isEmpty() && expanded < MAX_NODES) {
            N cur = open.poll();
            if (cur.done || all.get(BlockPos.asLong(cur.x, cur.y, cur.z)) != cur) continue;
            cur.done = true;
            expanded++;

            double hc = h(cur.x, cur.y, cur.z);
            if (hc <= 0) return build(cur, true);
            if (hc < bestH) { bestH = hc; best = cur; }

            int x = cur.x, y = cur.y, z = cur.z;
            for (int[] d : DIRS) {
                int dx = d[0], dz = d[1], nx = x + dx, nz = z + dz;
                if (Math.abs(nx - sx) > limit || Math.abs(nz - sz) > limit) continue;
                boolean diag = dx != 0 && dz != 0;
                if (diag && !(passable(x + dx, y, z) && passable(x + dx, y + 1, z)
                        && passable(x, y, z + dz) && passable(x, y + 1, z + dz))) continue;   // no corner cutting
                double base = diag ? 1.4142 : 1.0;

                if (passable(nx, y, nz) && passable(nx, y + 1, nz)) {
                    if (floor(nx, y - 1, nz)) {
                        relax(all, open, cur, nx, y, nz, base);                       // walk
                    } else {
                        for (int k = 1; k <= 3; k++) {                                 // drop up to 3 blocks
                            if (!passable(nx, y - k, nz)) break;
                            if (floor(nx, y - k - 1, nz)) { relax(all, open, cur, nx, y - k, nz, base + 0.6 * k); break; }
                        }
                    }
                } else if (!diag && passable(x, y + 2, z) && passable(nx, y + 1, nz)
                        && passable(nx, y + 2, nz) && floor(nx, y, nz)) {
                    relax(all, open, cur, nx, y + 1, nz, base + 1.6);                 // jump up one block
                }
            }
        }
        return build(best, false);
    }

    private void relax(Map<Long, N> all, PriorityQueue<N> open, N cur, int nx, int ny, int nz, double cost) {
        long k = BlockPos.asLong(nx, ny, nz);
        double g = cur.g + cost;
        N ex = all.get(k);
        if (ex != null && g >= ex.g) return;
        N n = new N(nx, ny, nz);
        n.g = g;
        n.parent = cur;
        n.f = g + W * h(nx, ny, nz);
        all.put(k, n);
        open.add(n);
    }

    private Result build(N end, boolean goal) {
        List<BlockPos> out = new ArrayList<>();
        for (N n = end; n.parent != null; n = n.parent) out.add(new BlockPos(n.x, n.y, n.z));
        Collections.reverse(out);
        return new Result(out, goal, end.g);
    }
}
