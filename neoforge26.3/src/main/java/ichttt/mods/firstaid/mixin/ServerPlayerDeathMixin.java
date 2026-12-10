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
