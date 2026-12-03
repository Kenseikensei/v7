package net.glassbot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.util.math.BlockPos;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;

/** Saved to .minecraft/config/glassbot.json */
final class Config {
    int[] emeraldChest;          // {x,y,z} or null
    int[] glassChest;            // either half of the double chest
    int radius = 12;             // villagers within this many blocks of where you typed /glassbot start
    int lowEmeralds = 32;        // restock below this
    int withdrawAmount = 256;    // emeralds to hold after a restock
    int minFreeSlots = 2;        // deposit glass when free slots <= this
    int eatBelow = 14;           // eat when food level <= this (max 20)
    int restockMinutes = 10;     // cooldown after a villager is sold out
    int clickDelayTicks = 4;     // ticks between inventory clicks (20 ticks = 1s)
    String profession = "librarian";   // job filter used when NOT in "only selected" mode; "" = any
    boolean useEmeraldBlocks = true;   // take emerald blocks from the chest and craft them into emeralds
    boolean onlySelected = false;      // trade only with villagers you selected
    boolean chat = true;               // show GlassBot messages in chat (the GUI log always shows them)
    List<String> selected = new ArrayList<>();   // UUIDs of selected villagers
    List<String> known = new ArrayList<>();      // "uuid,x,y,z" last seen positions (so the bot can walk back to far-away villagers)

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    static Path path() { return FabricLoader.getInstance().getConfigDir().resolve("glassbot.json"); }

    static Config load() {
        try {
            if (Files.exists(path())) {
                Config c = GSON.fromJson(Files.readString(path()), Config.class);
                if (c != null) return c;
            }
        } catch (Exception ignored) { }
        return new Config();
    }

    void save() {
        try { Files.writeString(path(), GSON.toJson(this)); } catch (IOException ignored) { }
    }

    static BlockPos pos(int[] a) { return a == null || a.length < 3 ? null : new BlockPos(a[0], a[1], a[2]); }
}
