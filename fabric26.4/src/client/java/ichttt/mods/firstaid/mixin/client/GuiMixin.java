package ichttt.mods.firstaid.mixin.client;

import ichttt.mods.firstaid.FirstAidConfig;
import ichttt.mods.firstaid.client.gui.FirstaidIngameGui;
import ichttt.mods.firstaid.client.gui.VanillaHealthBarRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
public abstract class GuiMixin {
   @Shadow
   @Final
   private RandomSource healthExtractionRandom;

   @Inject(method = "extractHearts", at = @At("HEAD"), cancellable = true)
   private void firstaid$extractHearts(
      GuiGraphicsExtractor guiGraphics,
      Player player,
      int left,
      int top,
      int rowHeight,
      int regen,
      float maxHealth,
      int currentHealth,
      int displayHealth,
      int absorption,
      boolean blinking,
      CallbackInfo ci
   ) {
      FirstAidConfig.Client.VanillaHealthbarMode mode = FirstAidConfig.CLIENT.vanillaHealthBarMode.get();
      if (mode == FirstAidConfig.Client.VanillaHealthbarMode.NORMAL) {
         return;
      }
      ci.cancel();
      Minecraft mc = Minecraft.getInstance();
      if (mc.gameMode != null && mc.gameMode.canHurtPlayer() && !mc.gui.hud.isHidden()) {
         if (mode == FirstAidConfig.Client.VanillaHealthbarMode.HIGHLIGHT_CRITICAL_PATH) {
            VanillaHealthBarRenderer.renderCriticalPath(guiGraphics, player, left, top, rowHeight, regen, maxHealth, currentHealth,
               displayHealth, absorption, blinking, () -> this.healthExtractionRandom.nextInt(2));
         } else {
            FirstaidIngameGui.renderHealth(guiGraphics.guiWidth(), guiGraphics.guiHeight(), guiGraphics);
         }
      }
   }
}
