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

package ichttt.mods.firstaid.mixin.client;

import ichttt.mods.firstaid.FirstAidConfig;
import ichttt.mods.firstaid.client.gui.VanillaHealthBarRenderer;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Vanilla hearts with the weakest critical part highlighted; HIDE is handled by the health overlay event. */
@Mixin(Gui.class)
public abstract class HudHeartsMixin {
    @Inject(method = "renderHearts", at = @At("HEAD"), cancellable = true)
    private void firstaid$renderHearts(GuiGraphics guiGraphics, Player player, int x, int y, int lineHeight, int regen, float maxHealth,
                                       int currentHealth, int displayHealth, int absorption, boolean blinking, CallbackInfo ci) {
        if (FirstAidConfig.CLIENT.vanillaHealthBarMode.get() == FirstAidConfig.Client.VanillaHealthbarMode.HIGHLIGHT_CRITICAL_PATH) {
            ci.cancel();
            Gui gui = (Gui) (Object) this;
            VanillaHealthBarRenderer.renderCriticalPath(guiGraphics, player, x, y, lineHeight, regen, maxHealth, currentHealth,
                    displayHealth, absorption, blinking, () -> gui.random.nextInt(2));
        }
    }
}
