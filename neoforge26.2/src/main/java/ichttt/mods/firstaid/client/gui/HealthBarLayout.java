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
