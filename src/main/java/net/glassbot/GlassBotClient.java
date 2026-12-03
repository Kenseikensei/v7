package net.glassbot;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public class GlassBotClient implements ClientModInitializer {
    static Bot bot;

    @Override
    public void onInitializeClient() {
        bot = new Bot();
        ClientTickEvents.END_CLIENT_TICK.register(client -> bot.tick());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> bot.stop("disconnected"));
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> register(dispatcher));
    }

    private static void register(CommandDispatcher<FabricClientCommandSource> d) {
        d.register(literal("glassbot")
                .then(literal("start").executes(c -> { bot.start(); return 1; }))
                .then(literal("stop").executes(c -> { bot.stop("manual"); return 1; }))
                .then(literal("status").executes(c -> { bot.say(bot.describe()); return 1; }))
                .then(literal("test").executes(c -> { bot.testVillager(true); return 1; }))
                .then(literal("log").executes(c -> { bot.dumpLog(); return 1; }))
                .then(literal("chat").then(argument("on", BoolArgumentType.bool()).executes(c -> {
                    bot.cfg.chat = BoolArgumentType.getBool(c, "on");
                    bot.cfg.save();
                    bot.say("chat messages: " + bot.cfg.chat);
                    return 1;
                })))
                .then(literal("testchest")
                        .then(literal("emerald").executes(x -> { bot.testChest(true); return 1; }))
                        .then(literal("glass").executes(x -> { bot.testChest(false); return 1; })))
                .then(literal("report").executes(c -> { bot.say(bot.report()); return 1; }))
                .then(literal("gui").executes(c -> { bot.captureTargets(); bot.openGui = true; return 1; }))
                .then(literal("emeraldchest").executes(c -> { bot.setChest(true, true); return 1; }))
                .then(literal("glasschest").executes(c -> { bot.setChest(false, true); return 1; }))
                .then(literal("add").executes(c -> { bot.selectLooked(true); return 1; }))
                .then(literal("remove").executes(c -> { bot.selectLooked(false); return 1; }))
                .then(literal("clearselection").executes(c -> { bot.clearSelection(); return 1; }))
                .then(literal("selectnear").then(argument("blocks", IntegerArgumentType.integer(1, 200)).executes(c -> {
                    bot.selectNear(IntegerArgumentType.getInteger(c, "blocks"));
                    return 1;
                })))
                .then(literal("only").then(argument("on", BoolArgumentType.bool()).executes(c -> {
                    bot.cfg.onlySelected = BoolArgumentType.getBool(c, "on");
                    bot.cfg.save();
                    bot.say("only trade with selected villagers: " + bot.cfg.onlySelected);
                    return 1;
                })))
                .then(literal("blocks").then(argument("on", BoolArgumentType.bool()).executes(c -> {
                    bot.cfg.useEmeraldBlocks = BoolArgumentType.getBool(c, "on");
                    bot.cfg.save();
                    bot.say("use emerald blocks: " + bot.cfg.useEmeraldBlocks);
                    return 1;
                })))
                .then(literal("radius").then(argument("blocks", IntegerArgumentType.integer(2, 200)).executes(c -> {
                    bot.cfg.radius = IntegerArgumentType.getInteger(c, "blocks");
                    bot.cfg.save();
                    bot.say("radius = " + bot.cfg.radius);
                    return 1;
                })))
                .then(literal("profession").then(argument("name", StringArgumentType.word()).executes(c -> {
                    String n = StringArgumentType.getString(c, "name");
                    bot.cfg.profession = n.equalsIgnoreCase("any") ? "" : n.toLowerCase();
                    bot.cfg.save();
                    bot.say("profession filter = " + (bot.cfg.profession.isEmpty() ? "any" : bot.cfg.profession));
                    return 1;
                })))
                .then(literal("lowemeralds").then(argument("n", IntegerArgumentType.integer(1, 2000)).executes(c -> {
                    bot.cfg.lowEmeralds = IntegerArgumentType.getInteger(c, "n");
                    bot.cfg.save();
                    bot.say("restock below " + bot.cfg.lowEmeralds + " emeralds");
                    return 1;
                }))));
    }
}
