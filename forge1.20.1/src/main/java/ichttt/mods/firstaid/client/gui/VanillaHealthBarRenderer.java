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

package ichttt.mods.firstaid.client.gui;

import ichttt.mods.firstaid.api.damagesystem.AbstractDamageablePart;
import ichttt.mods.firstaid.api.damagesystem.AbstractPlayerDamageModel;
import ichttt.mods.firstaid.client.util.HealthRenderUtils;
import ichttt.mods.firstaid.common.util.CommonUtils;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;

import java.util.function.IntSupplier;

/** Draws the vanilla heart bar in HIGHLIGHT_CRITICAL_PATH mode: hearts up to the weakest critical part use the hardcore style. */
public final class VanillaHealthBarRenderer {
    // Indices of the heart types in gui/icons.png, as in vanilla's Gui.HeartType
    private static final int NORMAL = 2;
    private static final int POISONED = 4;
    private static final int WITHERED = 6;
    private static final int ABSORBING = 8;
    private static final int FROZEN = 9;

    private VanillaHealthBarRenderer() {
    }

    public static void renderCriticalPath(GuiGraphics guiGraphics, Player player, int left, int top, int rowHeight, int regenIndex,
                                          float maxHealth, int currentHealth, int displayHealth, int absorption, boolean blinking, IntSupplier jitter) {
        int critical = criticalHalfHearts(player, maxHealth, currentHealth);
        boolean hardcore = player.level().getLevelData().isHardcore();
        int healthType = player.hasEffect(MobEffects.POISON) ? POISONED : player.hasEffect(MobEffects.WITHER) ? WITHERED : player.isFullyFrozen() ? FROZEN : NORMAL;
        for (HealthBarLayout.Heart heart : HealthBarLayout.layout(left, top, rowHeight, regenIndex, maxHealth, currentHealth, displayHealth,
                absorption, blinking, critical, jitter)) {
            int u;
            boolean hardcoreStyle;
            switch (heart.kind()) {
                case CONTAINER -> {
                    u = 16 + (blinking ? 1 : 0) * 9;
                    hardcoreStyle = hardcore;
                }
                case ABSORBING -> {
                    u = 16 + (ABSORBING * 2 + (heart.half() ? 1 : 0)) * 9;
                    hardcoreStyle = hardcore;
                }
                case BLINKING_HEALTH -> {
                    u = 16 + (healthType * 2 + (heart.half() ? 1 : 0) + (healthType == FROZEN ? 0 : 2)) * 9;
                    hardcoreStyle = hardcore != heart.critical();
                }
                default -> {
                    u = 16 + (healthType * 2 + (heart.half() ? 1 : 0)) * 9;
                    hardcoreStyle = hardcore != heart.critical();
                }
            }
            guiGraphics.blit(HealthRenderUtils.GUI_ICONS_LOCATION, heart.x(), heart.y(), u, hardcoreStyle ? 45 : 0, 9, 9);
        }
    }

    static int criticalHalfHearts(Player player, float maxHealth, int currentHealth) {
        AbstractPlayerDamageModel damageModel = CommonUtils.getDamageModel(player);
        if (damageModel == null) {
            return 0;
        }
        float weakest = Float.POSITIVE_INFINITY;
        for (AbstractDamageablePart part : damageModel) {
            if (part.canCauseDeath) {
                weakest = Math.min(weakest, part.currentHealth);
            }
        }
        return HealthBarLayout.criticalHalfHearts(weakest, damageModel.getCurrentMaxHealth(), maxHealth, currentHealth);
    }
}
