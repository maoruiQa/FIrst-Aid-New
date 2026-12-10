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

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;

/**
 * Lays out the vanilla heart bar like vanilla does, and marks the hearts up to the health of the
 * weakest critical body part. Independent of the renderer so every loader line shares it.
 */
public final class HealthBarLayout {
    public enum Kind {
        CONTAINER,
        ABSORBING,
        BLINKING_HEALTH,
        HEALTH
    }

    public record Heart(Kind kind, int x, int y, boolean half, boolean critical) {
    }

    private HealthBarLayout() {
    }

    public static List<Heart> layout(int left, int top, int rowHeight, int regenIndex, float maxHealth, int currentHealth,
                                     int displayHealth, int absorption, boolean blinking, int criticalHalfHearts, IntSupplier jitter) {
        List<Heart> hearts = new ArrayList<>();
        int healthHearts = (int) Math.ceil(maxHealth / 2.0D);
        int absorptionHearts = (int) Math.ceil(absorption / 2.0D);
        int healthHalves = healthHearts * 2;
        for (int index = healthHearts + absorptionHearts - 1; index >= 0; index--) {
            int x = left + index % 10 * 8;
            int y = top - index / 10 * rowHeight;
            if (currentHealth + absorption <= 4) {
                y += jitter.getAsInt();
            }
            if (index < healthHearts && index == regenIndex) {
                y -= 2;
            }
            hearts.add(new Heart(Kind.CONTAINER, x, y, false, false));
            int halfIndex = index * 2;
            if (index >= healthHearts) {
                int absorbed = halfIndex - healthHalves;
                if (absorbed < absorption) {
                    hearts.add(new Heart(Kind.ABSORBING, x, y, absorbed + 1 == absorption, false));
                }
            }
            if (blinking && halfIndex < displayHealth) {
                hearts.add(new Heart(Kind.BLINKING_HEALTH, x, y, halfIndex + 1 == displayHealth, halfIndex < criticalHalfHearts));
            }
            if (halfIndex < currentHealth) {
                hearts.add(new Heart(Kind.HEALTH, x, y, halfIndex + 1 == currentHealth, halfIndex < criticalHalfHearts));
            }
        }
        return hearts;
    }

    /** Half hearts covered by the weakest critical part, scaled from the body's max health to the bar's max health. */
    public static int criticalHalfHearts(float weakestCriticalHealth, float bodyMaxHealth, float barMaxHealth, int currentHealth) {
        if (!(bodyMaxHealth > 0.0F) || !Float.isFinite(weakestCriticalHealth) || !Float.isFinite(barMaxHealth)) {
            return 0;
        }
        int halfHearts = (int) Math.ceil(Math.max(0.0F, weakestCriticalHealth) / bodyMaxHealth * barMaxHealth);
        return Math.max(0, Math.min(halfHearts, currentHealth));
    }
}
