package net.glassbot;

import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.item.Items;
import net.minecraft.text.Text;

import java.util.List;

/** Control panel with live status, settings and a log. Open with /glassbot gui. */
final class BotScreen extends Screen {
    private final Bot bot;
    private int counter;
    private ButtonWidget h1, h2, h3, startStop, only, blocks, chat, speed, radiusUp, restockUp;
    private final ButtonWidget[] logRows = new ButtonWidget[4];

    BotScreen(Bot bot) {
        super(Text.literal("GlassBot"));
        this.bot = bot;
    }

    private ButtonWidget btn(int x, int y, int w, int h, String msg, Runnable action) {
        ButtonWidget b = ButtonWidget.builder(Text.literal(msg), button -> { action.run(); refresh(); })
                .dimensions(x, y, w, h).build();
        addDrawableChild(b);
        return b;
    }

    /** A disabled button used as a text label. */
    private ButtonWidget label(int x, int y, int w, int h) {
        ButtonWidget b = btn(x, y, w, h, "", () -> { });
        b.active = false;
        return b;
    }

    @Override
    protected void init() {
        int rows = 15;
        int step = Math.max(16, Math.min(22, (this.height - 12) / rows));
        int bh = step - 2;
        int y0 = Math.max(4, (this.height - rows * step) / 2);
        int fx = this.width / 2 - 205, lx = fx, rx = this.width / 2 + 5;

        h1 = label(fx, y0, 410, bh);
        h2 = label(fx, y0 + step, 410, bh);
        h3 = label(fx, y0 + step * 2, 410, bh);

        int by = y0 + step * 3;
        // left column: running + villagers
        startStop = btn(lx, by, 200, bh, "", () -> {
            boolean was = bot.running;
            bot.toggle();
            if (!was && bot.running) this.close();
        });
        btn(lx, by + step, 200, bh, "Test: trade once with the villager I looked at", () -> {
            bot.testVillager(false);
            if (bot.running) this.close();
        });
        btn(lx, by + step * 2, 200, bh, "Add the villager I looked at", () -> bot.selectVillager(bot.lastVillager, true));
        btn(lx, by + step * 3, 200, bh, "Remove the villager I looked at", () -> bot.selectVillager(bot.lastVillager, false));
        btn(lx, by + step * 4, 200, bh, "Add all villagers within 10 blocks", () -> bot.selectNear(10));
        btn(lx, by + step * 5, 200, bh, "Clear the added villagers", bot::clearSelection);
        only = btn(lx, by + step * 6, 200, bh, "", () -> { bot.cfg.onlySelected = !bot.cfg.onlySelected; bot.cfg.save(); });
        btn(lx, by + step * 7, 200, bh, "Print a status report to chat", () -> bot.say(bot.report()));

        // right column: settings
        blocks = btn(rx, by, 200, bh, "", () -> { bot.cfg.useEmeraldBlocks = !bot.cfg.useEmeraldBlocks; bot.cfg.save(); });
        chat = btn(rx, by + step, 200, bh, "", () -> { bot.cfg.chat = !bot.cfg.chat; bot.cfg.save(); });
        speed = btn(rx, by + step * 2, 200, bh, "", () -> {
            int d = bot.cfg.clickDelayTicks;
            bot.cfg.clickDelayTicks = d >= 6 ? 4 : (d >= 4 ? 2 : 6);
            bot.cfg.save();
        });
        btn(rx, by + step * 3, 98, bh, "Radius -10", () -> { bot.cfg.radius = Math.max(2, bot.cfg.radius - 10); bot.cfg.save(); });
        radiusUp = btn(rx + 102, by + step * 3, 98, bh, "", () -> { bot.cfg.radius = Math.min(200, bot.cfg.radius + 10); bot.cfg.save(); });
        btn(rx, by + step * 4, 98, bh, "Restock -16", () -> { bot.cfg.lowEmeralds = Math.max(8, bot.cfg.lowEmeralds - 16); bot.cfg.save(); });
        restockUp = btn(rx + 102, by + step * 4, 98, bh, "", () -> { bot.cfg.lowEmeralds = Math.min(1000, bot.cfg.lowEmeralds + 16); bot.cfg.save(); });
        btn(rx, by + step * 5, 200, bh, "Set emerald chest (block I looked at)", () -> bot.setChest(true, false));
        btn(rx, by + step * 6, 200, bh, "Set glass chest (block I looked at)", () -> bot.setChest(false, false));
        btn(rx, by + step * 7, 200, bh, "Close", this::close);

        int ly = y0 + step * 11;
        for (int i = 0; i < logRows.length; i++) logRows[i] = label(fx, ly + step * i, 410, bh);

        bot.refreshCounts();
        refresh();
    }

    private void refresh() {
        var p = bot.mc.player;
        int em = p == null ? 0 : Util.count(p, Items.EMERALD);
        int bl = p == null ? 0 : Util.count(p, Items.EMERALD_BLOCK);
        int free = p == null ? 0 : Util.freeSlots(p);

        h1.setMessage(Text.literal((bot.running ? "RUNNING - " : "STOPPED - ") + bot.task));
        h2.setMessage(Text.literal("Glass bought: " + bot.totalGlass + " (~" + bot.glassPerMin() + "/min)  |  Emeralds " + em
                + "  |  Blocks " + bl + "  |  Free slots " + free));
        h3.setMessage(Text.literal("Villagers: " + bot.cachedCounts[0] + " ready, " + bot.cachedCounts[1]
                + " cooling, " + bot.cachedCounts[2] + " far, " + bot.cachedCounts[3] + " asleep  |  " + bot.selected.size()
                + " selected  |  chests: " + (bot.cfg.emeraldChest != null ? "E" : "-") + (bot.cfg.glassChest != null ? "G" : "-")));

        startStop.setMessage(Text.literal(bot.running ? "STOP" : "START (area centre = where I stand)"));
        only.setMessage(Text.literal("Only trade with selected: " + (bot.cfg.onlySelected ? "ON" : "OFF")));
        blocks.setMessage(Text.literal("Craft emerald blocks: " + (bot.cfg.useEmeraldBlocks ? "ON" : "OFF")));
        chat.setMessage(Text.literal("Chat messages: " + (bot.cfg.chat ? "ON" : "OFF")));
        int d = bot.cfg.clickDelayTicks;
        speed.setMessage(Text.literal("Click speed: " + (d >= 6 ? "Slow" : d >= 4 ? "Normal" : "Fast") + " (click to change)"));
        radiusUp.setMessage(Text.literal("+10 (radius " + bot.cfg.radius + ")"));
        restockUp.setMessage(Text.literal("+16 (now " + bot.cfg.lowEmeralds + ")"));

        List<String> lines = bot.recentLog(logRows.length);
        for (int i = 0; i < logRows.length; i++) {
            int src = i - (logRows.length - lines.size());
            logRows[i].setMessage(Text.literal(src >= 0 ? lines.get(src) : ""));
        }
    }

    // not annotated on purpose: if this hook ever changes name it simply won't refresh instead of breaking the build
    public void tick() {
        if (++counter % 10 == 0) bot.refreshCounts();
        refresh();
    }

    @Override
    public boolean shouldPause() { return false; }
}
