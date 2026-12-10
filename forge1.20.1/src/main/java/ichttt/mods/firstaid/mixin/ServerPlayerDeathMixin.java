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

package ichttt.mods.firstaid.mixin;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * First Aid kills the player from inside the damage pipeline, after which vanilla's hurt logic sees
 * zero health and calls {@code die} again. Unlike {@code LivingEntity.die}, {@code ServerPlayer.die}
 * has no guard, so the death message, death statistics and kill credit were applied twice.
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerDeathMixin {
   @Unique
   private boolean firstaid$deathHandled;

   @Inject(method = "die", at = @At("HEAD"), cancellable = true)
   private void firstaid$preventDuplicateDeath(DamageSource source, CallbackInfo ci) {
      if (this.firstaid$deathHandled && ((ServerPlayer)(Object)this).isDeadOrDying()) {
         ci.cancel();
         return;
      }
      this.firstaid$deathHandled = true;
   }

   @Inject(method = "tick", at = @At("HEAD"))
   private void firstaid$resetDeathState(CallbackInfo ci) {
      if (this.firstaid$deathHandled && !((ServerPlayer)(Object)this).isDeadOrDying()) {
         this.firstaid$deathHandled = false;
      }
   }
}
