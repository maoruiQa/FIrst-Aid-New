/*
 * FirstAid
 * Copyright (C) 2017-2024
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package ichttt.mods.firstaid.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import ichttt.mods.firstaid.FirstAidConfig;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * Personal client display settings: {@code /firstaid hud ...} and {@code /firstaid sounds ...}.
 * Every change is saved to the client config and read by the HUD on the next frame.
 */
public final class ClientSettingsCommands {
    public static final String[] BRANCHES = {"hud", "sounds"};

    private ClientSettingsCommands() {
    }

    public static <S> LiteralArgumentBuilder<S> hud(BiConsumer<S, Component> feedback) {
        FirstAidConfig.Client client = FirstAidConfig.CLIENT;
        LiteralArgumentBuilder<S> hud = LiteralArgumentBuilder.<S>literal("hud").executes(context -> show(context, feedback));
        hud.then(enumBranch("healthbar", FirstAidConfig.Client.VanillaHealthbarMode.values(), client.vanillaHealthBarMode::set, feedback));
        hud.then(enumBranch("overlay", FirstAidConfig.Client.OverlayMode.values(), client.overlayMode::set, feedback));
        hud.then(enumBranch("position", FirstAidConfig.Client.Position.values(), client.pos::set, feedback));
        hud.then(enumBranch("armortooltip", FirstAidConfig.Client.TooltipMode.values(), client.armorTooltipMode::set, feedback));
        hud.then(LiteralArgumentBuilder.<S>literal("offset")
                .then(RequiredArgumentBuilder.<S, Integer>argument("x", IntegerArgumentType.integer(Short.MIN_VALUE, Short.MAX_VALUE))
                        .then(RequiredArgumentBuilder.<S, Integer>argument("y", IntegerArgumentType.integer(Short.MIN_VALUE, Short.MAX_VALUE))
                                .executes(context -> {
                                    client.xOffset.set(IntegerArgumentType.getInteger(context, "x"));
                                    client.yOffset.set(IntegerArgumentType.getInteger(context, "y"));
                                    return saveAndShow(context, feedback);
                                }))));
        hud.then(intBranch("alpha", 0, 200, client.alpha::set, feedback));
        hud.then(intBranch("duration", -1, 600, client.visibleDurationTicks::set, feedback));
        hud.then(toggle("flash", client.flash::set, feedback));
        hud.then(toggle("indicators", value -> client.hidePlayerModelIndicators.set(!value), feedback));
        hud.then(toggle("eastereggs", client.enableEasterEggs::set, feedback));
        hud.then(LiteralArgumentBuilder.<S>literal("reset").executes(context -> {
            client.vanillaHealthBarMode.set(client.vanillaHealthBarMode.getDefault());
            client.overlayMode.set(client.overlayMode.getDefault());
            client.pos.set(client.pos.getDefault());
            client.armorTooltipMode.set(client.armorTooltipMode.getDefault());
            client.xOffset.set(client.xOffset.getDefault());
            client.yOffset.set(client.yOffset.getDefault());
            client.alpha.set(client.alpha.getDefault());
            client.visibleDurationTicks.set(client.visibleDurationTicks.getDefault());
            client.flash.set(client.flash.getDefault());
            client.hidePlayerModelIndicators.set(client.hidePlayerModelIndicators.getDefault());
            client.enableEasterEggs.set(client.enableEasterEggs.getDefault());
            feedback.accept(context.getSource(), Component.translatable("firstaid.command.hud.reset"));
            return saveAndShow(context, feedback);
        }));
        return hud;
    }

    public static <S> LiteralArgumentBuilder<S> sounds(BiConsumer<S, Component> feedback) {
        return LiteralArgumentBuilder.<S>literal("sounds")
                .executes(context -> showSounds(context, feedback))
                .then(LiteralArgumentBuilder.<S>literal("on").executes(context -> setSounds(context, feedback, true)))
                .then(LiteralArgumentBuilder.<S>literal("off").executes(context -> setSounds(context, feedback, false)));
    }

    private static <S> int setSounds(CommandContext<S> context, BiConsumer<S, Component> feedback, boolean enabled) {
        FirstAidConfig.CLIENT.enableSounds.set(enabled);
        if (!enabled) {
            TinnitusSoundController.clear();
        }
        FirstAidConfig.saveClient();
        return showSounds(context, feedback);
    }

    private static <S> int showSounds(CommandContext<S> context, BiConsumer<S, Component> feedback) {
        feedback.accept(context.getSource(), Component.translatable("firstaid.command.sounds", onOff(FirstAidConfig.CLIENT.enableSounds.get())));
        return 1;
    }

    private static <S, E extends Enum<E>> LiteralArgumentBuilder<S> enumBranch(String name, E[] values, Consumer<E> setter, BiConsumer<S, Component> feedback) {
        LiteralArgumentBuilder<S> branch = LiteralArgumentBuilder.<S>literal(name).executes(context -> show(context, feedback));
        for (E value : values) {
            branch.then(LiteralArgumentBuilder.<S>literal(name(value)).executes(context -> {
                setter.accept(value);
                return saveAndShow(context, feedback);
            }));
        }
        return branch;
    }

    private static <S> LiteralArgumentBuilder<S> intBranch(String name, int min, int max, Consumer<Integer> setter, BiConsumer<S, Component> feedback) {
        return LiteralArgumentBuilder.<S>literal(name).executes(context -> show(context, feedback))
                .then(RequiredArgumentBuilder.<S, Integer>argument("value", IntegerArgumentType.integer(min, max)).executes(context -> {
                    setter.accept(IntegerArgumentType.getInteger(context, "value"));
                    return saveAndShow(context, feedback);
                }));
    }

    private static <S> LiteralArgumentBuilder<S> toggle(String name, Consumer<Boolean> setter, BiConsumer<S, Component> feedback) {
        return LiteralArgumentBuilder.<S>literal(name).executes(context -> show(context, feedback))
                .then(LiteralArgumentBuilder.<S>literal("on").executes(context -> {
                    setter.accept(true);
                    return saveAndShow(context, feedback);
                }))
                .then(LiteralArgumentBuilder.<S>literal("off").executes(context -> {
                    setter.accept(false);
                    return saveAndShow(context, feedback);
                }));
    }

    private static <S> int saveAndShow(CommandContext<S> context, BiConsumer<S, Component> feedback) {
        FirstAidConfig.saveClient();
        return show(context, feedback);
    }

    private static <S> int show(CommandContext<S> context, BiConsumer<S, Component> feedback) {
        FirstAidConfig.Client client = FirstAidConfig.CLIENT;
        S source = context.getSource();
        int duration = client.visibleDurationTicks.get();
        Component visible = duration < 0 ? Component.translatable("firstaid.command.hud.always") : Component.translatable("firstaid.command.hud.ticks", duration);
        feedback.accept(source, Component.translatable("firstaid.command.hud.header").withStyle(ChatFormatting.GOLD));
        feedback.accept(source, Component.translatable("firstaid.command.hud.healthbar", value(client.vanillaHealthBarMode.get())));
        feedback.accept(source, Component.translatable("firstaid.command.hud.overlay", value(client.overlayMode.get())));
        feedback.accept(source, Component.translatable("firstaid.command.hud.position", value(client.pos.get()),
                client.xOffset.get(), client.yOffset.get(), client.alpha.get()));
        feedback.accept(source, Component.translatable("firstaid.command.hud.visibility", visible, onOff(client.flash.get()),
                onOff(!client.hidePlayerModelIndicators.get())));
        feedback.accept(source, Component.translatable("firstaid.command.hud.misc", value(client.armorTooltipMode.get()),
                onOff(client.enableEasterEggs.get())));
        return 1;
    }

    private static Component value(Enum<?> value) {
        return Component.literal(name(value)).withStyle(ChatFormatting.AQUA);
    }

    private static Component onOff(boolean enabled) {
        return Component.translatable(enabled ? "firstaid.command.tinnitus.on" : "firstaid.command.tinnitus.off").withStyle(ChatFormatting.AQUA);
    }

    private static String name(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
