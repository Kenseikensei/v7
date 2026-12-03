package net.glassbot;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

final class Util {
    private Util() {}

    static int count(ClientPlayerEntity p, Item item) {
        int n = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getStack(i);
            if (s.isOf(item)) n += s.getCount();
        }
        return n;
    }

    static int freeSlots(ClientPlayerEntity p) {
        int n = 0;
        for (int i = 0; i < 36; i++) if (p.getInventory().getStack(i).isEmpty()) n++;
        return n;
    }

    /** How many more of this item fit in the main inventory + hotbar. */
    static int roomFor(ClientPlayerEntity p, Item item) {
        int room = freeSlots(p) * item.getMaxCount();
        for (int i = 0; i < 36; i++) {
            ItemStack s = p.getInventory().getStack(i);
            if (s.isOf(item)) room += s.getMaxCount() - s.getCount();
        }
        return room;
    }

    /** Snap the camera onto a point (what a real player does before clicking something). */
    static void lookAt(ClientPlayerEntity p, Vec3d t) {
        double dx = t.x - p.getX(), dy = t.y - p.getEyeY(), dz = t.z - p.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);
        p.setYaw((float) (MathHelper.atan2(dz, dx) * 180.0 / Math.PI) - 90.0f);
        p.setPitch((float) -(MathHelper.atan2(dy, flat) * 180.0 / Math.PI));
    }

    /** The face of a block (centred at `c`) that is nearest to `from` - what a real click would hit first. */
    static Direction nearestFace(Vec3d from, Vec3d c) {
        double dx = from.x - c.x, dy = from.y - c.y, dz = from.z - c.z;
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ax >= ay && ax >= az) return dx > 0 ? Direction.EAST : Direction.WEST;
        if (ay >= az) return dy > 0 ? Direction.UP : Direction.DOWN;
        return dz > 0 ? Direction.SOUTH : Direction.NORTH;
    }

    static Vec3d facePoint(Vec3d c, Direction d) {
        if (d == Direction.EAST) return c.add(0.5, 0, 0);
        if (d == Direction.WEST) return c.add(-0.5, 0, 0);
        if (d == Direction.UP) return c.add(0, 0.5, 0);
        if (d == Direction.DOWN) return c.add(0, -0.5, 0);
        if (d == Direction.SOUTH) return c.add(0, 0, 0.5);
        return c.add(0, 0, -0.5);
    }
}
