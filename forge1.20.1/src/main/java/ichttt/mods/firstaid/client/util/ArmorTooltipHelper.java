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

package ichttt.mods.firstaid.client.util;

import ichttt.mods.firstaid.FirstAidConfig;
import ichttt.mods.firstaid.common.util.ArmorUtils;
import ichttt.mods.firstaid.common.util.CommonUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;

import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.List;
import java.util.Locale;

/** Shows the armor First Aid actually applies to the matching body part, as chosen by armorTooltipMode. */
public final class ArmorTooltipHelper {
    private static final DecimalFormat FORMAT = new DecimalFormat("#.##", DecimalFormatSymbols.getInstance(Locale.ROOT));

    private ArmorTooltipHelper() {
    }

    public static void apply(ItemStack stack, List<Component> lines) {
        FirstAidConfig.Client.TooltipMode mode = FirstAidConfig.CLIENT.armorTooltipMode.get();
        if (mode == FirstAidConfig.Client.TooltipMode.NONE || stack.isEmpty()) {
            return;
        }
        for (EquipmentSlot slot : CommonUtils.ARMOR_SLOTS) {
            double armor = ArmorUtils.applyArmorModifier(slot, ArmorUtils.getArmor(stack, slot));
            double toughness = ArmorUtils.applyToughnessModifier(slot, ArmorUtils.getArmorToughness(stack, slot));
            if (armor <= 0.0D && toughness <= 0.0D) {
                continue;
            }
            if (armor > 0.0D) {
                replaceOrAppend(lines, mode, "armor", Component.translatable("firstaid.specificarmor", FORMAT.format(armor)).withStyle(ChatFormatting.BLUE));
            }
            if (toughness > 0.0D) {
                replaceOrAppend(lines, mode, "armor_toughness",
                        Component.translatable("firstaid.specifictoughness", FORMAT.format(toughness)).withStyle(ChatFormatting.BLUE));
            }
            return;
        }
    }

    private static void replaceOrAppend(List<Component> lines, FirstAidConfig.Client.TooltipMode mode, String attribute, Component replacement) {
        if (mode == FirstAidConfig.Client.TooltipMode.REPLACE) {
            for (int i = 0; i < lines.size(); i++) {
                if (isAttributeLine(lines.get(i), attribute)) {
                    lines.set(i, replacement);
                    return;
                }
            }
        }
        lines.add(replacement);
    }

    /**
     * Modifier lines are "attribute.modifier.*" in vanilla and "neoforge.modifier.*" with NeoForge's attribute tooltips.
     * Both carry the translated attribute name as an argument; NeoForge puts a translated value before it.
     */
    private static boolean isAttributeLine(Component line, String attribute) {
        if (!(line.getContents() instanceof TranslatableContents contents)
                || !(contents.getKey().startsWith("attribute.modifier.") || contents.getKey().startsWith("neoforge.modifier."))) {
            return false;
        }
        for (Object argument : contents.getArgs()) {
            if (argument instanceof Component name && name.getContents() instanceof TranslatableContents nameContents
                    && nameContents.getKey().endsWith("." + attribute)) {
                return true;
            }
        }
        return false;
    }
}
