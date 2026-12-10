package ichttt.mods.firstaid.client.gui;

import ichttt.mods.firstaid.api.damagesystem.AbstractDamageablePart;
import ichttt.mods.firstaid.api.damagesystem.AbstractPlayerDamageModel;
import ichttt.mods.firstaid.client.util.HeartSpriteHelper;
import ichttt.mods.firstaid.common.util.CommonUtils;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;

import java.util.function.IntSupplier;

/** Draws the vanilla heart bar in HIGHLIGHT_CRITICAL_PATH mode: hearts up to the weakest critical part use the hardcore style. */
public final class VanillaHealthBarRenderer {
    private VanillaHealthBarRenderer() {
    }

    public static void renderCriticalPath(GuiGraphicsExtractor guiGraphics, Player player, int left, int top, int rowHeight, int regenIndex,
                                          float maxHealth, int currentHealth, int displayHealth, int absorption, boolean blinking, IntSupplier jitter) {
        int critical = criticalHalfHearts(player, maxHealth, currentHealth);
        boolean hardcore = player.level().getLevelData().isHardcore();
        for (HealthBarLayout.Heart heart : HealthBarLayout.layout(left, top, rowHeight, regenIndex, maxHealth, currentHealth, displayHealth,
                absorption, blinking, critical, jitter)) {
            Identifier sprite = switch (heart.kind()) {
                case CONTAINER -> HeartSpriteHelper.containerStyled(hardcore, blinking);
                case ABSORBING -> HeartSpriteHelper.heartStyled(player, true, heart.half(), false, hardcore);
                case BLINKING_HEALTH -> HeartSpriteHelper.heartStyled(player, false, heart.half(), true, hardcore != heart.critical());
                case HEALTH -> HeartSpriteHelper.heartStyled(player, false, heart.half(), false, hardcore != heart.critical());
            };
            guiGraphics.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, heart.x(), heart.y(), 9, 9);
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
