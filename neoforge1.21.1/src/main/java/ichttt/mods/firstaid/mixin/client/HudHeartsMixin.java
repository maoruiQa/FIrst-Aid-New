package ichttt.mods.firstaid.mixin.client;

import ichttt.mods.firstaid.FirstAidConfig;
import ichttt.mods.firstaid.client.gui.VanillaHealthBarRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vanilla hearts with the weakest critical part highlighted; HIDE is handled by the health layer event. */
@Mixin(Gui.class)
public abstract class HudHeartsMixin {
    @Shadow
    @Final
    private RandomSource random;

    @Inject(method = "renderHearts", at = @At("HEAD"), cancellable = true)
    private void firstaid$renderHearts(GuiGraphics guiGraphics, Player player, int x, int y, int lineHeight, int regen, float maxHealth,
                                       int currentHealth, int displayHealth, int absorption, boolean blinking, CallbackInfo ci) {
        if (FirstAidConfig.CLIENT.vanillaHealthBarMode.get() == FirstAidConfig.Client.VanillaHealthbarMode.HIGHLIGHT_CRITICAL_PATH) {
            ci.cancel();
            VanillaHealthBarRenderer.renderCriticalPath(guiGraphics, player, x, y, lineHeight, regen, maxHealth, currentHealth,
                    displayHealth, absorption, blinking, () -> this.random.nextInt(2));
        }
    }
}
