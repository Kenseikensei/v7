package net.glassbot;

import net.minecraft.block.BarrelBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.ChestBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.FoodComponent;
import net.minecraft.entity.passive.VillagerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.SelectMerchantTradeC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.MerchantScreenHandler;
import net.minecraft.screen.PlayerScreenHandler;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.village.TradeOffer;
import net.minecraft.village.TradeOfferList;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** One Job = one self-contained task (eat, deposit, restock, craft, travel, visit a villager). Ticked once per client tick. */
final class Jobs {
    private Jobs() {}

    enum R { RUNNING, DONE, FAILED }

    static abstract class Job {
        final Bot bot;
        final MinecraftClient mc;
        Job(Bot bot) { this.bot = bot; this.mc = bot.mc; }
        abstract R tick();
        void abort() { bot.walker.stop(); }
    }

    // ---------------------------------------------------------------- eating
    static final class EatJob extends Job {
        static final Set<String> NEVER = Set.of("rotten_flesh", "spider_eye", "poisonous_potato", "pufferfish",
                "chicken", "golden_apple", "enchanted_golden_apple", "chorus_fruit", "golden_carrot", "suspicious_stew");
        private int phase, t, startFood;

        EatJob(Bot bot) { super(bot); }

        static int bestFood(ClientPlayerEntity p) {
            int best = -1;
            float bestSat = -1;
            for (int i = 0; i < 36; i++) {
                ItemStack s = p.getInventory().getStack(i);
                FoodComponent f = s.get(DataComponentTypes.FOOD);
                if (f == null || NEVER.contains(Registries.ITEM.getId(s.getItem()).getPath())) continue;
                if (f.saturation() > bestSat) { bestSat = f.saturation(); best = i; }
            }
            return best;
        }

        @Override R tick() {
            ClientPlayerEntity p = mc.player;
            switch (phase) {
                case 0 -> {
                    startFood = p.getHungerManager().getFoodLevel();
                    int best = bestFood(p);
                    if (best < 0) return R.FAILED;
                    int hotbar = best < 9 ? best : 8;
                    if (best >= 9) mc.interactionManager.clickSlot(p.playerScreenHandler.syncId, best, 8, SlotActionType.SWAP, p);
                    p.getInventory().setSelectedSlot(hotbar);
                    p.setPitch(-90f);                      // look at the sky so nothing in front of us gets clicked
                    mc.options.sneakKey.setPressed(false);
                    phase = 1;
                    t = 0;
                }
                case 1 -> {
                    if (++t >= 3) {
                        mc.interactionManager.interactItem(p, Hand.MAIN_HAND);   // start eating explicitly...
                        mc.options.useKey.setPressed(true);                      // ...and keep holding "use" until finished
                        phase = 2;
                        t = 0;
                    }
                }
                case 2 -> {
                    t++;
                    if ((t > 8 && !p.isUsingItem()) || t > 70) { mc.options.useKey.setPressed(false); phase = 3; t = 0; }
                }
                case 3 -> {
                    t++;
                    int now = p.getHungerManager().getFoodLevel();
                    if (now > startFood) { bot.log("ate: food " + startFood + " -> " + now); return R.DONE; }
                    if (t >= 12) { bot.log("eating had no effect (food still " + now + ")"); return R.FAILED; }
                }
                default -> { }
            }
            return R.RUNNING;
        }

        @Override void abort() { mc.options.useKey.setPressed(false); }
    }

    // ---------------------------------------------------------------- walking to far-away villagers
    /** Walks to where a villager was last seen so it loads into view (entities only exist near the player). */
    static final class TravelJob extends Job {
        private final UUID id;
        private final Vec3d target;
        private int total;

        TravelJob(Bot bot, UUID id) {
            super(bot);
            this.id = id;
            Bot.VState s = bot.vs(id);
            this.target = new Vec3d(s.x, s.y + 0.9, s.z);
            bot.walker.reset();
            bot.log("travelling to a far-away villager (" + (int) Math.hypot(s.x - mc.player.getX(), s.z - mc.player.getZ()) + " blocks)");
        }

        private void miss() {
            Bot.VState s = bot.vs(id);
            s.misses++;
            s.next = System.currentTimeMillis() + 300_000L;
            bot.log("villager not found at its last known spot - will look again in 5 minutes");
        }

        @Override R tick() {
            if (++total > 3000) { bot.walker.stop(); miss(); return R.FAILED; }
            if (total % 10 == 0 && bot.isLoaded(id)) { bot.walker.stop(); return R.DONE; }
            if (bot.walker.step(target, 5.0)) { miss(); return R.DONE; }
            if (bot.walker.hopeless()) { bot.walker.stop(); miss(); return R.FAILED; }
            return R.RUNNING;
        }
    }

    // ---------------------------------------------------------------- shared walk / open / work / close logic
    static abstract class ScreenJob extends Job {
        private int phase, wait, tries, cooldown, total, settle;
        boolean failed;
        String failReason = "";
        String abortReason;      // set by open() to stop the job immediately

        ScreenJob(Bot bot) { super(bot); bot.walker.reset(); }

        abstract Vec3d target();
        abstract double reach();
        abstract void open();
        abstract boolean screenOpen();
        /** @return 0 = keep going, 1 = finished, -1 = failed (set failReason) */
        abstract int work();
        abstract void onFinish(boolean ok);
        void face() { }
        boolean relax() { return false; }
        boolean gone() { return false; }
        boolean loud() { return false; }           // report failures in chat (not just the GUI log)
        String label() { return "job"; }
        boolean needLos() { return false; }                 // require a clear line of sight from where we stand
        Set<Long> losIgnore() { return null; }              // cells that don't block that line (the target itself)
        String hint() { return ""; }                        // extra advice appended to "window did not open"

        private R fail(String why) {
            failed = true;
            failReason = why;
            String msg = label() + ": " + why + (why.startsWith("window did not open") ? hint() : "");
            bot.lastFailure = msg;
            if (loud()) bot.say(msg); else bot.log(msg);
            if (mc.player != null && mc.player.currentScreenHandler != mc.player.playerScreenHandler) mc.player.closeHandledScreen();
            finish(false);
            return R.FAILED;
        }

        @Override R tick() {
            if (++total > 1500) return fail("timed out");   // ~75 s safety net
            if (gone()) return fail("target went out of range");
            switch (phase) {
                case 0 -> {
                    if (bot.walker.step(target(), reach(), needLos(), losIgnore())) phase = 1;
                    else if (bot.walker.hopeless()) {
                        if (relax()) bot.walker.reset();
                        else return fail("no walkable route to it (blocked?)");
                    }
                }
                case 1 -> {
                    if (cooldown > 0) cooldown--;
                    else if (tries >= 4) return fail("window did not open (4 attempts)");
                    else {
                        tries++;
                        mc.options.sneakKey.setPressed(false);
                        face();            // the new rotation is only sent to the server next tick, so wait before clicking
                        phase = 6;
                        wait = 3;
                        settle = 0;
                    }
                }
                case 6 -> {
                    Vec3d vel = mc.player.getVelocity();            // don't click while still sliding to a stop
                    if (--wait <= 0 && (vel.x * vel.x + vel.z * vel.z < 0.002 || ++settle > 15)) {
                        bot.log("opening (attempt " + tries + ")");
                        open();
                        if (abortReason != null) return fail(abortReason);
                        phase = 2;
                        wait = 0;
                    }
                }
                case 2 -> {
                    if (screenOpen()) { phase = 3; cooldown = 3; bot.log("window opened"); }
                    else if (++wait > 40) { phase = 1; cooldown = 4; }
                }
                case 3 -> {
                    if (cooldown > 0) cooldown--;
                    else {
                        int r = work();
                        cooldown = bot.cfg.clickDelayTicks;
                        if (r != 0) { failed = r < 0; phase = 4; }
                    }
                }
                case 4 -> { mc.player.closeHandledScreen(); phase = 5; wait = 4; }
                case 5 -> {
                    if (--wait <= 0) {
                        if (failed) { String msg = label() + ": " + failReason; bot.lastFailure = msg; if (loud()) bot.say(msg); else bot.log(msg); }
                        finish(!failed);
                        return failed ? R.FAILED : R.DONE;
                    }
                }
                default -> { }
            }
            return R.RUNNING;
        }

        private void finish(boolean ok) { bot.walker.stop(); mc.options.useKey.setPressed(false); onFinish(ok); }

        @Override void abort() {
            super.abort();
            if (mc.player != null && mc.player.currentScreenHandler != mc.player.playerScreenHandler) mc.player.closeHandledScreen();
        }
    }

    // ---------------------------------------------------------------- chest jobs
    static abstract class ChestJob extends ScreenJob {
        final BlockPos pos;
        private int attempts, lastSlot = -1, lastCount, stagnant, usePress, stage;

        ChestJob(Bot bot, BlockPos pos) { super(bot); this.pos = pos; }

        // stage 0: within 4.2 blocks AND a clear view of the chest; 1: within 5.0 with a clear view; 2: within 5.0, any view
        @Override Vec3d target() { return Vec3d.ofCenter(pos); }
        @Override double reach() { return stage == 0 ? 4.2 : 5.0; }
        @Override boolean needLos() { return stage < 2; }
        @Override Set<Long> losIgnore() {
            Set<Long> s = new HashSet<>();
            s.add(pos.asLong());
            BlockPos o = otherHalf(mc.world.getBlockState(pos));
            if (o != null) s.add(o.asLong());
            return s;
        }
        @Override boolean relax() {
            if (stage >= 2) return false;
            stage++;
            bot.log(stage == 1 ? "no clear view from 4 blocks - trying from up to 5 blocks" : "no spot with a clear view - trying anyway");
            return true;
        }
        @Override void face() { Util.lookAt(mc.player, Vec3d.ofCenter(pos)); }
        @Override boolean loud() { return true; }
        @Override String hint() {
            return " | Check: is a solid block directly above the chest? Can you open it by hand from where the bot stands? "
                    + "Is it inside a protected claim? Then send me /glassbot log";
        }
        @Override boolean screenOpen() {
            if (usePress > 0 && --usePress == 0) mc.options.useKey.setPressed(false);
            return mc.player.currentScreenHandler instanceof GenericContainerScreenHandler;
        }
        @Override void abort() { mc.options.useKey.setPressed(false); super.abort(); }

        private static boolean isContainer(BlockState st) {
            return st.getBlock() instanceof ChestBlock || st.getBlock() instanceof BarrelBlock;
        }

        /** The other half of a double chest (or null). */
        private BlockPos otherHalf(BlockState st) {
            if (!(st.getBlock() instanceof ChestBlock)) return null;
            if (st.get(ChestBlock.CHEST_TYPE).name().equals("SINGLE")) return null;
            for (Direction d : Direction.values()) {
                if (d.getAxis().isVertical()) continue;
                BlockPos np = pos.offset(d);
                BlockState ns = mc.world.getBlockState(np);
                if (ns.getBlock() instanceof ChestBlock && !ns.get(ChestBlock.CHEST_TYPE).name().equals("SINGLE")
                        && ns.get(ChestBlock.FACING) == st.get(ChestBlock.FACING)) return np;
            }
            return null;
        }

        /**
         * Each attempt tries something different: 1) click the face the crosshair is on, 2) the other half of the
         * double chest, 3) the nearest face again, 4) a real right-click via the use key (exactly what a player does).
         */
        @Override void open() {
            attempts++;
            ClientPlayerEntity p = mc.player;
            BlockState st = mc.world.getBlockState(pos);
            if (!isContainer(st)) {
                abortReason = "no chest at " + pos.toShortString() + " (found " + st.getBlock().getName().getString()
                        + ") - set it again with /glassbot emeraldchest or /glassbot glasschest";
                return;
            }
            BlockPos other = otherHalf(st);
            BlockPos tgt = (attempts % 2 == 0 && other != null) ? other : pos;
            Vec3d eye = new Vec3d(p.getX(), p.getEyeY(), p.getZ());
            Vec3d c = Vec3d.ofCenter(tgt);
            BlockPos above = tgt.up();
            BlockState aboveState = mc.world.getBlockState(above);
            boolean solidAbove = !aboveState.getCollisionShape(mc.world, above).isEmpty();
            bot.log(String.format("chest %s: eye distance %.1f, block above: %s%s", tgt.toShortString(), eye.distanceTo(c),
                    aboveState.getBlock().getName().getString(), solidAbove ? " (SOLID)" : ""));

            if (attempts == 4) {
                Util.lookAt(p, c);
                mc.options.useKey.setPressed(true);
                usePress = 3;
                bot.log("trying a real right-click on the chest");
                return;
            }
            BlockHitResult hit = null;
            if (mc.crosshairTarget instanceof BlockHitResult bh && bh.getType() == HitResult.Type.BLOCK) {
                if (bh.getBlockPos().equals(tgt)) hit = bh;
                else bot.log("something is in the way: the crosshair is on "
                        + mc.world.getBlockState(bh.getBlockPos()).getBlock().getName().getString() + ", not the chest");
            }
            if (hit == null) {
                Direction side = Util.nearestFace(eye, c);
                hit = new BlockHitResult(Util.facePoint(c, side), side, tgt, false);
            }
            var r = mc.interactionManager.interactBlock(p, Hand.MAIN_HAND, hit);
            bot.log("interact result: " + r + ", face " + hit.getSide());
        }

        /** Free room for `item` inside the container part of the open window. */
        static int space(ScreenHandler h, int containerSize, Item item) {
            int s = 0;
            for (int i = 0; i < containerSize; i++) {
                ItemStack st = h.getSlot(i).getStack();
                if (st.isEmpty()) s += item.getMaxCount();
                else if (st.isOf(item)) s += st.getMaxCount() - st.getCount();
            }
            return s;
        }

        /** Shift-click a slot. Returns true if the same slot keeps showing the same count `limit` times (nothing is moving). */
        boolean clickSlot(ScreenHandler h, int i, int limit) {
            int count = h.getSlot(i).getStack().getCount();
            stagnant = (i == lastSlot && count == lastCount) ? stagnant + 1 : 0;
            if (stagnant >= limit) return true;
            lastSlot = i;
            lastCount = count;
            mc.interactionManager.clickSlot(h.syncId, i, 0, SlotActionType.QUICK_MOVE, mc.player);
            return false;
        }
    }

    static final class DepositJob extends ChestJob {
        private final int startGlass;
        private boolean full;
        DepositJob(Bot bot, BlockPos pos) { super(bot, pos); startGlass = Util.count(mc.player, Items.GLASS); }
        @Override String label() { return "glass chest"; }

        @Override int work() {
            ScreenHandler h = mc.player.currentScreenHandler;
            int containerSize = h.slots.size() - 36;
            if (space(h, containerSize, Items.GLASS) <= 0) { full = true; return 1; }   // nothing more fits
            for (int i = containerSize; i < h.slots.size(); i++) {
                if (!h.getSlot(i).getStack().isOf(Items.GLASS)) continue;               // ONLY glass is ever deposited
                if (clickSlot(h, i, 12)) { failReason = "the chest is not accepting items (server lag?)"; return -1; }
                return 0;
            }
            return 1;
        }

        @Override void onFinish(boolean ok) {
            int moved = startGlass - Util.count(mc.player, Items.GLASS);
            if (moved > 0) bot.progress();
            bot.say("deposited " + moved + " glass" + (full ? " - the chest is now full" : ""));
            if (full) {
                bot.depositBackoff = System.currentTimeMillis() + 20_000;     // hoppers drain it slowly; try again soon
                if (moved == 0) bot.say("glass chest is full - waiting for the hoppers to empty it");
            } else if (!ok) {
                bot.depositBackoff = System.currentTimeMillis() + 60_000;
            }
        }
    }

    static final class RestockJob extends ChestJob {
        private final int startEquiv;
        RestockJob(Bot bot, BlockPos pos) { super(bot, pos); startEquiv = equiv(); }
        @Override String label() { return "emerald chest"; }

        private int equiv() { return Util.count(mc.player, Items.EMERALD) + 9 * Util.count(mc.player, Items.EMERALD_BLOCK); }

        @Override int work() {
            ClientPlayerEntity p = mc.player;
            if (equiv() >= bot.cfg.withdrawAmount) return 1;
            ScreenHandler h = p.currentScreenHandler;
            int containerSize = h.slots.size() - 36;

            if (bot.cfg.useEmeraldBlocks) {   // blocks first (compact), only if there's room for them once crafted
                for (int i = 0; i < containerSize; i++) {
                    ItemStack s = h.getSlot(i).getStack();
                    if (!s.isOf(Items.EMERALD_BLOCK)) continue;
                    int needSlots = (int) Math.ceil(s.getCount() * 9 / 64.0);
                    if (Util.freeSlots(p) - 1 < needSlots) continue;
                    return clickSlot(h, i, 12) ? 1 : 0;
                }
            }
            if (Util.roomFor(p, Items.EMERALD) <= 0) return 1;
            for (int i = 0; i < containerSize; i++) {
                if (!h.getSlot(i).getStack().isOf(Items.EMERALD)) continue;
                return clickSlot(h, i, 12) ? 1 : 0;
            }
            return 1;
        }

        @Override void onFinish(boolean ok) {
            int got = equiv() - startEquiv;
            bot.lastRestock = System.currentTimeMillis();
            if (got > 0) bot.progress();
            bot.say("took emeralds worth " + got + " from the chest (blocks count as 9)");
            if (got <= 0 || !ok) {
                bot.emeraldBackoff = System.currentTimeMillis() + 60_000;
                if (got <= 0) bot.say("the emerald chest has nothing usable right now - will retry in a minute");
            }
        }
    }

    // ---------------------------------------------------------------- crafting blocks -> emeralds
    /** Uses the 2x2 crafting grid in your inventory (works without opening it). */
    static final class CraftJob extends Job {
        private int phase, wait, tries;
        private final int startEm;

        CraftJob(Bot bot) { super(bot); startEm = Util.count(mc.player, Items.EMERALD); }

        static int blockSlot(ClientPlayerEntity p) {
            for (int i = 0; i < 36; i++) if (p.getInventory().getStack(i).isOf(Items.EMERALD_BLOCK)) return i;
            return -1;
        }

        static boolean canCraft(ClientPlayerEntity p) {
            int i = blockSlot(p);
            return i >= 0 && Util.roomFor(p, Items.EMERALD) >= 9 * p.getInventory().getStack(i).getCount();
        }

        private static int slotId(int idx) { return idx < 9 ? 36 + idx : idx; }

        private R fail(String why) {
            bot.say("crafting failed (" + why + ") - will retry later");
            bot.craftBackoff = System.currentTimeMillis() + 120_000;
            return R.FAILED;
        }

        @Override R tick() {
            if (wait > 0) { wait--; return R.RUNNING; }
            ClientPlayerEntity p = mc.player;
            if (mc.currentScreen != null || p.currentScreenHandler != p.playerScreenHandler) return fail("a menu is open");
            PlayerScreenHandler h = p.playerScreenHandler;
            int d = bot.cfg.clickDelayTicks;

            switch (phase) {
                case 0 -> {
                    for (int s = 1; s <= 4; s++) {
                        if (!h.getSlot(s).getStack().isEmpty()) {
                            mc.interactionManager.clickSlot(h.syncId, s, 0, SlotActionType.QUICK_MOVE, p);
                            wait = d;
                            return R.RUNNING;
                        }
                    }
                    if (!h.getCursorStack().isEmpty()) return fail("something is on your cursor");
                    phase = 1;
                }
                case 1 -> {
                    int i = blockSlot(p);
                    if (i < 0) return fail("no emerald blocks");
                    mc.interactionManager.clickSlot(h.syncId, slotId(i), 0, SlotActionType.PICKUP, p);
                    phase = 2;
                    wait = d;
                }
                case 2 -> {
                    mc.interactionManager.clickSlot(h.syncId, 1, 0, SlotActionType.PICKUP, p);
                    phase = 3;
                    wait = d;
                    tries = 0;
                }
                case 3 -> {
                    if (h.getSlot(0).getStack().isOf(Items.EMERALD)) phase = 4;
                    else if (++tries > 20) return fail("no crafting result");
                }
                case 4 -> {
                    mc.interactionManager.clickSlot(h.syncId, 0, 0, SlotActionType.QUICK_MOVE, p);
                    phase = 5;
                    wait = d + 4;
                }
                case 5 -> {
                    if (!h.getSlot(1).getStack().isEmpty()) {
                        mc.interactionManager.clickSlot(h.syncId, 1, 0, SlotActionType.QUICK_MOVE, p);
                        wait = d + 2;
                    }
                    phase = 6;
                }
                case 6 -> {
                    int gained = Util.count(p, Items.EMERALD) - startEm;
                    if (gained <= 0) return fail("no emeralds received");
                    bot.log("crafted " + gained + " emeralds from blocks");
                    bot.progress();
                    return R.DONE;
                }
                default -> { }
            }
            return R.RUNNING;
        }
    }

    // ---------------------------------------------------------------- villager trading
    static final class TradeJob extends ScreenJob {
        private final VillagerEntity villager;
        private final Bot.VState state;
        private final int startGlass;
        private int idx = -1, emptyWaits, emptyOut, reselects;
        private boolean selected, traded, listed;
        private String outcome = "";
        private double reachDist = 2.6;   // start close like a real player; fall back to 3.8 if blocked

        TradeJob(Bot bot, VillagerEntity v) {
            super(bot);
            this.villager = v;
            this.state = bot.state(v);
            this.startGlass = Util.count(mc.player, Items.GLASS);
            bot.trackPos(v);
        }

        @Override String label() { return "villager"; }
        @Override boolean gone() { return villager.isRemoved(); }
        @Override Vec3d target() { return new Vec3d(villager.getX(), villager.getY() + villager.getHeight() * 0.5, villager.getZ()); }
        @Override double reach() { return reachDist; }
        @Override boolean relax() {
            if (reachDist >= 3.8) return false;
            reachDist = 3.8;
            bot.log("can't get closer - trying from here");
            return true;
        }
        @Override void face() { Util.lookAt(mc.player, target()); }
        @Override boolean screenOpen() { return mc.player.currentScreenHandler instanceof MerchantScreenHandler; }

        /** Same two-step interaction the vanilla client does on right-click (interact-at, then interact). */
        @Override void open() {
            ClientPlayerEntity p = mc.player;
            Vec3d hit = new Vec3d(villager.getX(), villager.getY() + villager.getHeight() * 0.6, villager.getZ());
            double dist = new Vec3d(p.getX(), p.getEyeY(), p.getZ()).distanceTo(hit);
            bot.log(String.format("distance %.1f, sneaking %b, asleep %b, holding %s", dist,
                    p.isSneaking(), villager.isSleeping(), p.getMainHandStack().getName().getString()));
            var r1 = mc.interactionManager.interactEntityAtLocation(p, villager, new EntityHitResult(villager, hit), Hand.MAIN_HAND);
            var r2 = r1.isAccepted() ? r1 : mc.interactionManager.interactEntity(p, villager, Hand.MAIN_HAND);
            bot.log("interact results: " + r1 + " / " + r2);
        }

        private void listOffers(TradeOfferList offers) {
            StringBuilder sb = new StringBuilder("offers: ");
            for (int i = 0; i < Math.min(offers.size(), 8); i++) {
                TradeOffer t = offers.get(i);
                ItemStack in = t.getDisplayedFirstBuyItem(), out = t.getSellItem();
                sb.append(in.getCount()).append("x ").append(in.getName().getString())
                  .append(" -> ").append(out.getCount()).append("x ").append(out.getName().getString())
                  .append(t.isDisabled() ? " (sold out)" : "").append("; ");
            }
            bot.log(sb.toString());
        }

        @Override int work() {
            ClientPlayerEntity p = mc.player;
            MerchantScreenHandler h = (MerchantScreenHandler) p.currentScreenHandler;
            TradeOfferList offers = h.getRecipes();
            if (offers.isEmpty()) {                      // offers arrive a moment after the window opens
                if (++emptyWaits > 20) { outcome = "NO_TRADE"; bot.log("this villager has no trades"); return 1; }
                return 0;
            }
            if (!listed) { listed = true; listOffers(offers); }
            if (idx < 0) {
                for (int i = 0; i < offers.size(); i++) {
                    TradeOffer o = offers.get(i);
                    if (o.getSellItem().isOf(Items.GLASS) && o.getDisplayedFirstBuyItem().isOf(Items.EMERALD)
                            && o.getDisplayedSecondBuyItem().isEmpty()) { idx = i; break; }
                }
                if (idx < 0) { outcome = "NO_TRADE"; bot.log("no emerald -> glass trade here"); return 1; }
            }
            TradeOffer o = offers.get(idx);
            if (o.isDisabled()) { outcome = "SOLD_OUT"; return 1; }
            if (Util.count(p, Items.EMERALD) < o.getDisplayedFirstBuyItem().getCount()) { outcome = "NEED_EMERALDS"; return 1; }
            if (Util.roomFor(p, Items.GLASS) < o.getSellItem().getCount()) { outcome = "FULL"; return 1; }

            if (!selected) {
                h.setRecipeIndex(idx);
                h.switchTo(idx);
                mc.getNetworkHandler().sendPacket(new SelectMerchantTradeC2SPacket(idx));
                selected = true;
                emptyOut = 0;
                return 0;
            }
            if (h.getSlot(2).getStack().isEmpty()) {     // no result in the output slot
                if (++emptyOut > 10) {
                    emptyOut = 0;
                    if (traded) { outcome = "SOLD_OUT"; return 1; }   // we bought, and now nothing is left to buy
                    selected = false;
                    if (++reselects > 3) { failReason = "trade result never appeared"; return -1; }
                    bot.log("result slot empty - selecting the trade again (" + reselects + ")");
                }
                return 0;
            }
            // Shift-click on the result buys repeatedly until stock, emeralds or space run out.
            mc.interactionManager.clickSlot(h.syncId, 2, 0, SlotActionType.QUICK_MOVE, p);
            traded = true;
            emptyOut = 0;
            return 0;
        }

        @Override void onFinish(boolean ok) {
            long now = System.currentTimeMillis();
            int gained = Math.max(0, Util.count(mc.player, Items.GLASS) - startGlass);
            bot.totalGlass += gained;
            bot.visits++;
            if (gained > 0) { bot.progress(); bot.log("bought " + gained + " glass (total " + bot.totalGlass + ")"); }
            if (!ok) {
                state.fails++;
                boolean unreachable = failReason.contains("route");
                state.next = now + (unreachable ? 120_000L : Math.min(30 * 60_000L, 30_000L << Math.min(state.fails, 6)));
                return;
            }
            state.fails = 0;
            switch (outcome) {
                case "SOLD_OUT" -> {
                    if (traded) { state.soldOutStreak = 0; state.next = now + bot.cfg.restockMinutes * 60_000L; }
                    else {   // still sold out when we came back: check again later, backing off gradually
                        state.soldOutStreak++;
                        state.next = now + Math.min(bot.cfg.restockMinutes * 60_000L, 60_000L << Math.min(state.soldOutStreak - 1, 4));
                    }
                    state.interrupted = false;
                }
                case "NO_TRADE" -> {
                    state.next = now + 30 * 60_000L;
                    state.interrupted = false;
                    if (bot.selected.contains(villager.getUuid())) bot.say("a selected villager has no emerald -> glass trade (offers are in /glassbot gui log)");
                }
                default -> { state.next = now; state.interrupted = true; }   // NEED_EMERALDS / FULL: come back first
            }
            bot.log("villager done: " + outcome + ", bought " + gained);
        }
    }
}
