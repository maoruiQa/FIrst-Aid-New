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

package ichttt.mods.firstaid.client;

import com.mojang.blaze3d.platform.InputConstants;
import ichttt.mods.firstaid.FirstAid;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import ichttt.mods.firstaid.FirstAidConfig;
import ichttt.mods.firstaid.client.util.ArmorTooltipHelper;
import ichttt.mods.firstaid.api.damagesystem.AbstractPartHealer;
import ichttt.mods.firstaid.api.damagesystem.AbstractPlayerDamageModel;
import ichttt.mods.firstaid.api.enums.EnumPlayerPart;
import ichttt.mods.firstaid.api.healing.ItemHealing;
import ichttt.mods.firstaid.api.medicine.ItemMedicine;
import ichttt.mods.firstaid.client.gui.FirstaidIngameGui;
import ichttt.mods.firstaid.client.gui.GuiHealthScreen;
import ichttt.mods.firstaid.client.util.EventCalendar;
import ichttt.mods.firstaid.client.util.PlayerModelRenderer;
import ichttt.mods.firstaid.common.RegistryObjects;
import ichttt.mods.firstaid.common.damagesystem.PlayerDamageModel;
import ichttt.mods.firstaid.common.network.MessageApplyHealingItem;
import ichttt.mods.firstaid.common.network.MessageClientRequest;
import ichttt.mods.firstaid.common.util.CommonUtils;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.util.StringUtil;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.CalculatePlayerTurnEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.event.entity.player.ItemTooltipEvent;

import java.util.Locale;

public class ClientEventHandler {
    @SubscribeEvent
    public static void registerClientCommands(RegisterClientCommandsEvent event) {
        TinnitusCommands.register(event.getDispatcher());
    }

    private static final Identifier PLAYER_HEALTH_LAYER = VanillaGuiLayers.PLAYER_HEALTH;
    private static final int GIVE_UP_HOLD_TICKS = 60;
    private static final int RESCUE_HOLD_TICKS = PlayerDamageModel.getRescueDurationTicks();
    private static final int DEFIBRILLATOR_RESCUE_HOLD_TICKS = PlayerDamageModel.getDefibrillatorRescueDurationTicks();
    private static final int EXECUTION_HOLD_TICKS = PlayerDamageModel.getExecutionDurationTicks();
    private static final int RESCUE_SOUND_DELAY_TICKS = 10;
    private static final int SYNC_RETRY_TICKS = 20;
    private static final SuppressionFeedbackController SUPPRESSION_FEEDBACK_CONTROLLER = new SuppressionFeedbackController();
    private static final PainVisualEffectsController PAIN_VISUAL_EFFECTS_CONTROLLER = new PainVisualEffectsController();
   private static final MorphineRushController MORPHINE_RUSH_CONTROLLER = new MorphineRushController();
    private static final ProjectileNearMissDetector PROJECTILE_NEAR_MISS_DETECTOR = new ProjectileNearMissDetector(SUPPRESSION_FEEDBACK_CONTROLLER);
    private static final HeartbeatSoundController HEARTBEAT_SOUND_CONTROLLER = new HeartbeatSoundController();

    private static int id;
    private static boolean showedCriticalPrompt;
    private static int syncRetryTicks;
    private static int giveUpHoldTicks;
    private static boolean giveUpTriggered;
    private static int interactionHoldTicks;
    private static boolean interactionTriggered;
    private static boolean interactionSoundTriggered;
    private static InteractionPrompt interactionPrompt;
    private static PendingHealingSelection pendingHealingSelection;
    private static boolean requireUseReleaseBeforeHealingSelection;
   private static boolean wasCriticalRescuable;
   private static boolean wasLocalPlayerAlive = true;

    @SubscribeEvent
    public static void clientTick(ClientTickEvent.Pre event) {
        Minecraft mc = Minecraft.getInstance();
        TinnitusSoundController.tick(mc);
        KnockdownNoticeClient.tick(mc);
        if (mc.level == null || mc.player == null || mc.player.connection == null) {
            syncRetryTicks = 0;
            resetGiveUpHoldState();
            resetInteractionPromptState();
            clearPendingHealingSelection();
            requireUseReleaseBeforeHealingSelection = false;
            ItemMedicine.clearAllClientReuseBlocks();
            return;
        }

        if (mc.isPaused()) {
            return;
        }

        if (isUnconscious(mc.player)) {
            clearUnconsciousClientInput(mc.player, canCrawlWhileDowned(mc.player));
        }

        if (!mc.options.keyUse.isDown()) {
            requireUseReleaseBeforeHealingSelection = false;
            ItemMedicine.clearClientReuseBlock(mc.player);
        }
        if (shouldBlockMedicineReuse(mc) && mc.player.isUsingItem()) {
            mc.player.stopUsingItem();
        }

        retryDamageModelSync(mc);
        SUPPRESSION_FEEDBACK_CONTROLLER.tick(mc);
        PAIN_VISUAL_EFFECTS_CONTROLLER.tick(mc);
         MORPHINE_RUSH_CONTROLLER.tick(mc);
        HEARTBEAT_SOUND_CONTROLLER.tick(mc);
        HealingSoundController.tick(mc);
        PROJECTILE_NEAR_MISS_DETECTOR.tick(mc);

        if (EventCalendar.isGuiFun()) {
            GuiHealthScreen.BED_ITEMSTACK.setDamageValue(id);
            if (mc.level.getGameTime() % 3L == 0L) {
                id++;
            }
            if (id > 15) {
                id = 0;
            }
            GuiHealthScreen.tickFun();
            PlayerModelRenderer.tickFun();
        }

        if (HUDHandler.INSTANCE.ticker >= 0) {
            HUDHandler.INSTANCE.ticker--;
        }

        AbstractPlayerDamageModel damageModel = CommonUtils.getDamageModel(mc.player);
        boolean alive = mc.player.isAlive();
        if (wasLocalPlayerAlive && !alive) {
            hardStopFeedbackAudio(80);
        }
        wasLocalPlayerAlive = alive;

        if (damageModel instanceof PlayerDamageModel playerDamageModel) {
            boolean canBeRescued = playerDamageModel.canBeRescued();
            if (wasCriticalRescuable && !canBeRescued) {
                hardStopFeedbackAudio(60);
            }
            wasCriticalRescuable = canBeRescued;

            updateGiveUpHoldState(mc, playerDamageModel);
            updatePendingHealingState(mc, damageModel);
            updateInteractionPromptState(mc);
            updateMedicineUseFeedback(mc);
            boolean shouldShowCriticalPrompt = playerDamageModel.canGiveUp();
            if (shouldShowCriticalPrompt && !showedCriticalPrompt) {
                mc.player.sendOverlayMessage(Component.translatable("firstaid.gui.waiting_for_rescue").withStyle(ChatFormatting.RED));
                mc.player.sendSystemMessage(Component.translatable("firstaid.gui.give_up_hint", ClientHooks.GIVE_UP.getTranslatedKeyMessage()).withStyle(ChatFormatting.RED));
                mc.player.sendSystemMessage(Component.translatable("firstaid.gui.self_defib_hint").withStyle(ChatFormatting.YELLOW));
            }
            showedCriticalPrompt = shouldShowCriticalPrompt;
        } else {
            showedCriticalPrompt = false;
            wasCriticalRescuable = false;
            resetGiveUpHoldState();
            resetInteractionPromptState();
            clearPendingHealingSelection();
        }

        if (damageModel != null && damageModel.getUnconsciousTicks() > 0 && mc.gui.screen() instanceof GuiHealthScreen) {
            mc.gui.setScreen(null);
        }
    }

    @SubscribeEvent
    public static void onKeyPress(InputEvent.Key event) {
        if (event.getAction() != InputConstants.PRESS) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();
        if (mc.gui.screen() != null) {
            return;
        }

        KeyEvent keyEvent = event.getKeyEvent();
        if (!ClientHooks.SHOW_WOUNDS.matches(keyEvent)) {
            return;
        }

        onShowWoundsPressed(mc);
    }

    @SubscribeEvent
    public static void clientTickPost(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.isPaused()) {
            return;
        }
        if (isUnconscious(mc.player)) {
            clearUnconsciousClientInput(mc.player, canCrawlWhileDowned(mc.player));
        }
    }

    @SubscribeEvent
    public static void renderFramePre(RenderFrameEvent.Pre event) {
        PAIN_VISUAL_EFFECTS_CONTROLLER.applyPostEffect(Minecraft.getInstance());
    }

    @SubscribeEvent
    public static void onPlayerTurn(CalculatePlayerTurnEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && isUnconscious(mc.player)) {
            event.setMouseSensitivity(0.0D);
        }
    }

    @SubscribeEvent
    public static void onInteractionKey(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && isUnconscious(mc.player)) {
            event.setSwingHand(false);
            event.setCanceled(true);
            return;
        }
        if (event.isUseItem() && shouldBlockMedicineReuse(mc)) {
            event.setSwingHand(false);
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public static void onComputeCameraAngles(ViewportEvent.ComputeCameraAngles event) {
        SUPPRESSION_FEEDBACK_CONTROLLER.applyCameraAngles(event);
    }

    @SubscribeEvent
    public static void onComputeFov(ViewportEvent.ComputeFov event) {
        SUPPRESSION_FEEDBACK_CONTROLLER.applyFov(event);
    }

    @SubscribeEvent
    public static void onPlaySound(PlaySoundEvent event) {
        SUPPRESSION_FEEDBACK_CONTROLLER.onPlaySound(event);
    }

    @SubscribeEvent
    public static void preRender(RenderGuiLayerEvent.Pre event) {
        if (!PLAYER_HEALTH_LAYER.equals(event.getName())) {
            return;
        }
        if (FirstAidConfig.CLIENT.vanillaHealthBarMode.get() != FirstAidConfig.Client.VanillaHealthbarMode.HIDE) {
            // Vanilla hearts; HudHeartsMixin highlights the critical path when asked to.
            return;
        }
        event.setCanceled(true);
        Minecraft mc = Minecraft.getInstance();
        if (mc.gameMode == null || !mc.gameMode.canHurtPlayer() || mc.gui.hud.isHidden() || mc.player == null) {
            return;
        }
        FirstaidIngameGui.renderHealth(mc.gui, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight(), event.getGuiGraphics());
    }

    @SubscribeEvent
    public static void tooltipItems(ItemTooltipEvent event) {
        ItemStack stack = event.getItemStack();
        ArmorTooltipHelper.apply(stack, event.getToolTip());
        if (stack.getItem() instanceof ItemHealing itemHealing && event.getEntity() != null) {
            AbstractPartHealer healer = itemHealing.createNewHealer(stack);
            if (healer != null) {
                event.getToolTip().add(Component.translatable(
                        "firstaid.tooltip.healer",
                        healer.maxHeal.getAsInt() / 2,
                        StringUtil.formatTickDuration(healer.ticksPerHeal.getAsInt(), 20F)
                ));
            }
        }
    }

    @SubscribeEvent
    public static void onDisconnect(ClientPlayerNetworkEvent.LoggingOut event) {
        FirstAid.isSynced = false;
        KnockdownNoticeClient.reset();
        HUDHandler.INSTANCE.ticker = -1;
        syncRetryTicks = 0;
        showedCriticalPrompt = false;
      wasCriticalRescuable = false;
      wasLocalPlayerAlive = true;
        resetGiveUpHoldState();
        resetInteractionPromptState();
        clearPendingHealingSelection();
        ItemMedicine.clearAllClientReuseBlocks();
        HealingSoundController.clear();
        HEARTBEAT_SOUND_CONTROLLER.clear();
        SUPPRESSION_FEEDBACK_CONTROLLER.clear();
        PAIN_VISUAL_EFFECTS_CONTROLLER.clear();
      MORPHINE_RUSH_CONTROLLER.clear();
        PROJECTILE_NEAR_MISS_DETECTOR.clear();
        HUDHandler.INSTANCE.resetDebugState();
        StatusEffectLayer.INSTANCE.resetDebugState();
    }

    private static void hardStopFeedbackAudio(int muteTicks) {
        HEARTBEAT_SOUND_CONTROLLER.clear();
        SUPPRESSION_FEEDBACK_CONTROLLER.clear();
        if (muteTicks > 0) {
            HEARTBEAT_SOUND_CONTROLLER.beginMute(muteTicks);
            SUPPRESSION_FEEDBACK_CONTROLLER.beginMute(muteTicks);
        }
    }

    @SubscribeEvent
    public static void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        FirstAid.isSynced = false;
        KnockdownNoticeClient.reset();
        syncRetryTicks = SYNC_RETRY_TICKS;
        wasCriticalRescuable = false;
      wasLocalPlayerAlive = true;
      hardStopFeedbackAudio(80);
      resetGiveUpHoldState();
        resetInteractionPromptState();
        clearPendingHealingSelection();
        ItemMedicine.clearAllClientReuseBlocks();

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }

        FirstAid.NETWORKING.sendToServer(new MessageClientRequest(MessageClientRequest.RequestType.REQUEST_REFRESH));
        MutableComponent message = Component.empty()
                .append(Component.literal("! ").withStyle(ChatFormatting.RED, ChatFormatting.BOLD))
                .append(Component.literal("[First Aid] ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
                .append(Component.literal("Press ").withStyle(ChatFormatting.YELLOW))
                .append(Component.literal(ClientHooks.SHOW_WOUNDS.getTranslatedKeyMessage().getString()).withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD, ChatFormatting.UNDERLINE))
                .append(Component.literal(" to open the health UI ").withStyle(ChatFormatting.AQUA))
                .append(Component.literal("and inspect or treat body parts.").withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" ").withStyle(ChatFormatting.WHITE))
                .append(Component.translatable("firstaid.login.tinnitus").withStyle(ChatFormatting.LIGHT_PURPLE))
                .append(Component.literal(" ").withStyle(ChatFormatting.WHITE))
                .append(Component.translatable("firstaid.login.hud").withStyle(ChatFormatting.GREEN));
        mc.player.sendSystemMessage(message);
    }

    public static boolean isUnconscious(Player player) {
        AbstractPlayerDamageModel damageModel = CommonUtils.getDamageModel(player);
        return damageModel instanceof PlayerDamageModel playerDamageModel
                ? playerDamageModel.isUnconscious()
                : damageModel != null && damageModel.getUnconsciousTicks() > 0;
    }

    public static boolean canCrawlWhileDowned(Player player) {
        AbstractPlayerDamageModel damageModel = CommonUtils.getDamageModel(player);
        return damageModel instanceof PlayerDamageModel playerDamageModel && playerDamageModel.canCrawlWhileDowned();
    }

    private static void clearUnconsciousClientInput(net.minecraft.client.player.LocalPlayer player, boolean allowCrawl) {
        net.minecraft.client.player.ClientInput input = player.input;
        float crawlFactor = 0.55F;
        if (allowCrawl) {
            AbstractPlayerDamageModel damageModel = CommonUtils.getDamageModel(player);
            if (damageModel instanceof PlayerDamageModel playerDamageModel) {
                crawlFactor = Math.max(0.35F, Math.min(0.70F, playerDamageModel.getCrawlSpeedFactor() * 2.0F));
            }
        }
        if (input != null) {
            if (allowCrawl) {
                // 26.x ClientInput: forward-only crawl, strip reverse/strafe/jump/sprint.
                var presses = input.keyPresses;
                input.keyPresses = new net.minecraft.world.entity.player.Input(
                        presses.forward(),
                        false,
                        false,
                        false,
                        false,
                        false,
                        false
                );
                player.xxa = 0.0F;
                if (player.zza < 0.0F) {
                    player.zza = 0.0F;
                } else {
                    player.zza *= crawlFactor;
                }
            } else {
                input.keyPresses = net.minecraft.world.entity.player.Input.EMPTY;
                player.xxa = 0.0F;
                player.zza = 0.0F;
            }
        }
        player.setSprinting(false);
        player.setJumping(false);

        Minecraft mc = Minecraft.getInstance();
        if (mc.options != null) {
            if (!allowCrawl) {
                mc.options.keyUp.setDown(false);
            }
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keyJump.setDown(false);
            mc.options.keySprint.setDown(false);
            for (net.minecraft.client.KeyMapping keyMapping : mc.options.keyMappings) {
                String name = keyMapping.getName();
                String categoryId = keyMapping.getCategory() != null && keyMapping.getCategory().id() != null
                        ? keyMapping.getCategory().id().toString()
                        : "";
                if ((name != null && name.toLowerCase(java.util.Locale.ROOT).contains("parcool"))
                        || categoryId.toLowerCase(java.util.Locale.ROOT).contains("parcool")) {
                    keyMapping.setDown(false);
                }
            }
        }

        var motion = player.getDeltaMovement();
        double y = Math.min(0.0D, motion.y);
        if (allowCrawl) {
            player.setDeltaMovement(projectForwardCrawlMotion(player, motion.x, y, motion.z, 0.10D));
        } else if (motion.x != 0.0D || motion.z != 0.0D || motion.y > 0.0D) {
            player.setDeltaMovement(0.0D, y, 0.0D);
        }
    }

    private static net.minecraft.world.phys.Vec3 projectForwardCrawlMotion(
            net.minecraft.world.entity.player.Player player,
            double motionX,
            double motionY,
            double motionZ,
            double maxHorizontal
    ) {
        net.minecraft.world.phys.Vec3 look = player.getLookAngle();
        double fx = look.x;
        double fz = look.z;
        double flen = Math.sqrt(fx * fx + fz * fz);
        if (flen < 1.0E-4D) {
            fx = 0.0D;
            fz = 1.0D;
            flen = 1.0D;
        }
        fx /= flen;
        fz /= flen;
        double along = motionX * fx + motionZ * fz;
        if (along < 0.0D) {
            along = 0.0D;
        }
        if (along > maxHorizontal) {
            along = maxHorizontal;
        }
        return new net.minecraft.world.phys.Vec3(fx * along, motionY, fz * along);
    }

    public static float getGiveUpHoldProgress(float partialTick) {
        return Math.min(1.0F, getDisplayedGiveUpHoldTicks(partialTick) / GIVE_UP_HOLD_TICKS);
    }

    public static float getGiveUpHoldSeconds(float partialTick) {
        return getDisplayedGiveUpHoldTicks(partialTick) / 20.0F;
    }

    public static float getGiveUpHoldDurationSeconds() {
        return GIVE_UP_HOLD_TICKS / 20.0F;
    }

    public static boolean hasInteractionPrompt() {
        return interactionPrompt != null;
    }

    public static boolean selectPendingHealing(EnumPlayerPart part, InteractionHand hand) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return false;
        }

        AbstractPlayerDamageModel damageModel = CommonUtils.getDamageModel(mc.player);
        if (damageModel == null) {
            return false;
        }

        ItemStack stack = mc.player.getItemInHand(hand);
        if (!(stack.getItem() instanceof ItemHealing itemHealing)) {
            return false;
        }

        var damageablePart = damageModel.getFromEnum(part);
        if (damageablePart.activeHealer != null || CommonUtils.isPartVisuallyFull(damageablePart)) {
            return false;
        }

        pendingHealingSelection = new PendingHealingSelection(
                part,
                hand,
                stack.copyWithCount(1),
                getHealingHoldDurationTicks(itemHealing, stack),
                0,
                false
        );
        return true;
    }

    public static boolean hasValidPendingHealingSelection(InteractionHand hand) {
        Minecraft mc = Minecraft.getInstance();
        if (pendingHealingSelection == null || mc.player == null || pendingHealingSelection.hand() != hand) {
            return false;
        }

        ItemStack currentStack = mc.player.getItemInHand(hand);
        return !currentStack.isEmpty()
                && currentStack.getItem() instanceof ItemHealing
                && ItemStack.isSameItemSameComponents(currentStack, pendingHealingSelection.selectedStack());
    }

    public static boolean canOpenHealingScreen(InteractionHand hand) {
        Minecraft mc = Minecraft.getInstance();
        if (requireUseReleaseBeforeHealingSelection || mc.player == null || isUnconscious(mc.player)) {
            return false;
        }

        AbstractPlayerDamageModel damageModel = CommonUtils.getDamageModel(mc.player);
        if (damageModel == null) {
            return false;
        }

        ItemStack stack = mc.player.getItemInHand(hand);
        if (!(stack.getItem() instanceof ItemHealing)) {
            return false;
        }

        for (EnumPlayerPart part : EnumPlayerPart.VALUES) {
            var damageablePart = damageModel.getFromEnum(part);
            if (damageablePart.activeHealer == null && !CommonUtils.isPartVisuallyFull(damageablePart)) {
                return true;
            }
        }

        return false;
    }

    public static Component getInteractionPromptTitle() {
        if (interactionPrompt == null) {
            return Component.empty();
        }

        return switch (interactionPrompt.type()) {
            case HEAL_SELF -> Component.translatable("firstaid.gui.healing_prompt_title").withStyle(ChatFormatting.AQUA);
            case USE_MEDICINE_SELF -> Component.translatable("firstaid.gui.medicine_prompt_title").withStyle(ChatFormatting.AQUA);
            case SELF_DEFIB -> Component.translatable("firstaid.gui.self_defib_prompt_title").withStyle(ChatFormatting.GREEN);
            case RESCUE -> Component.translatable("firstaid.gui.rescue_prompt_title", interactionPrompt.targetName()).withStyle(ChatFormatting.GREEN);
            case EXECUTE -> Component.translatable("firstaid.gui.execute_prompt_title", interactionPrompt.targetName()).withStyle(ChatFormatting.RED);
            default -> Component.translatable(
                    "firstaid.gui.rescue_execute_prompt_title",
                    getStyledRescueAction(),
                    getStyledExecutionAction(),
                    interactionPrompt.targetName()
            );
        };
    }

    public static Component getInteractionPromptDetail() {
        if (interactionPrompt == null) {
            return Component.empty();
        }

        return switch (interactionPrompt.type()) {
            case HEAL_SELF -> Component.translatable(
                    "firstaid.gui.healing_prompt_detail",
                    Component.translatable("key.use").withStyle(ChatFormatting.GOLD),
                    Component.translatable("firstaid.gui." + pendingHealingSelection.part().toString().toLowerCase(Locale.ROOT)),
                    formatSingleDecimal(getInteractionHoldDurationSeconds())
            ).withStyle(ChatFormatting.AQUA);
            case USE_MEDICINE_SELF -> Component.translatable(
                    "firstaid.gui.medicine_prompt_detail",
                    Component.translatable("key.use").withStyle(ChatFormatting.GOLD),
                    interactionPrompt.targetName(),
                    formatSingleDecimal(getInteractionHoldDurationSeconds())
            ).withStyle(ChatFormatting.AQUA);
            case SELF_DEFIB -> Component.translatable(
                    "firstaid.gui.self_defib_prompt_detail",
                    Component.translatable("key.use").withStyle(ChatFormatting.GOLD),
                    formatSingleDecimal(getInteractionHoldDurationSeconds())
            ).withStyle(ChatFormatting.GREEN);
            case RESCUE -> Component.translatable("firstaid.gui.rescue_prompt_crouch", formatSingleDecimal(getInteractionHoldDurationSeconds())).withStyle(ChatFormatting.GREEN);
            case EXECUTE -> Component.translatable("firstaid.gui.execute_prompt_crouch", formatSingleDecimal(getInteractionHoldDurationSeconds())).withStyle(ChatFormatting.RED);
            default -> Component.translatable("firstaid.gui.rescue_execute_prompt_item", getStyledRescueAction(), getStyledExecutionAction());
        };
    }

    public static float getInteractionHoldProgress(float partialTick) {
        int holdDurationTicks = getCurrentInteractionHoldDurationTicks();
        return holdDurationTicks <= 0 ? 0.0F : Math.min(1.0F, getDisplayedInteractionHoldTicks(partialTick) / holdDurationTicks);
    }

    public static Component getInteractionPromptProgressText(float partialTick) {
        if (interactionPrompt == null) {
            return Component.empty();
        }

        return switch (interactionPrompt.type()) {
            case HEAL_SELF -> Component.translatable(
                    "firstaid.gui.healing_progress",
                    formatSingleDecimal(getInteractionHoldSeconds(partialTick)),
                    formatSingleDecimal(getInteractionHoldDurationSeconds())
            ).withStyle(ChatFormatting.AQUA);
            case USE_MEDICINE_SELF -> Component.translatable(
                    "firstaid.gui.medicine_progress",
                    interactionPrompt.targetName(),
                    formatSingleDecimal(getInteractionHoldSeconds(partialTick)),
                    formatSingleDecimal(getInteractionHoldDurationSeconds())
            ).withStyle(ChatFormatting.AQUA);
            case SELF_DEFIB -> Component.translatable(
                    "firstaid.gui.self_defib_progress",
                    formatSingleDecimal(getInteractionHoldSeconds(partialTick)),
                    formatSingleDecimal(getInteractionHoldDurationSeconds())
            ).withStyle(ChatFormatting.AQUA);
            case RESCUE -> Component.translatable(
                    "firstaid.gui.rescue_progress",
                    formatSingleDecimal(getInteractionHoldSeconds(partialTick)),
                    formatSingleDecimal(getInteractionHoldDurationSeconds())
            ).withStyle(ChatFormatting.GREEN);
            case EXECUTE -> Component.translatable(
                    "firstaid.gui.execute_progress",
                    formatSingleDecimal(getInteractionHoldSeconds(partialTick)),
                    formatSingleDecimal(getInteractionHoldDurationSeconds())
            ).withStyle(ChatFormatting.RED);
            default -> Component.empty();
        };
    }

    public static boolean isRescueInteractionPrompt() {
        return interactionPrompt != null
                && (interactionPrompt.type() == InteractionType.RESCUE
                || interactionPrompt.type() == InteractionType.SELF_DEFIB);
    }

    public static boolean isSelfDefibInteractionPrompt() {
        return interactionPrompt != null && interactionPrompt.type() == InteractionType.SELF_DEFIB;
    }

    public static boolean isExecutionInteractionPrompt() {
        return interactionPrompt != null && interactionPrompt.type() == InteractionType.EXECUTE;
    }

    public static boolean isHealingInteractionPrompt() {
        return interactionPrompt != null
                && (interactionPrompt.type() == InteractionType.HEAL_SELF || interactionPrompt.type() == InteractionType.USE_MEDICINE_SELF);
    }

    public static float getInteractionHoldSeconds(float partialTick) {
        return getDisplayedInteractionHoldTicks(partialTick) / 20.0F;
    }

    public static float getInteractionHoldDurationSeconds() {
        return getCurrentInteractionHoldDurationTicks() / 20.0F;
    }

    public static PainVisualEffectsController getPainVisualEffectsController() {
        return PAIN_VISUAL_EFFECTS_CONTROLLER;
    }

    public static SuppressionFeedbackController getSuppressionFeedbackController() {
        return SUPPRESSION_FEEDBACK_CONTROLLER;
    }

    private static void onShowWoundsPressed(Minecraft mc) {
        AbstractPlayerDamageModel damageModel = CommonUtils.getDamageModel(mc.player);
        if (damageModel == null) {
            return;
        }

        if (damageModel.getUnconsciousTicks() > 0) {
            mc.player.sendOverlayMessage(Component.translatable("firstaid.gui.unconscious_hint").withStyle(ChatFormatting.RED));
            return;
        }

        FirstAid.NETWORKING.sendToServer(new MessageClientRequest(MessageClientRequest.RequestType.REQUEST_REFRESH));
        mc.gui.setScreen(new GuiHealthScreen(damageModel));
    }

    private static void retryDamageModelSync(Minecraft mc) {
        if (mc.player == null || mc.player.connection == null) {
            syncRetryTicks = 0;
        } else if (FirstAid.isSynced) {
            syncRetryTicks = 0;
        } else if (syncRetryTicks <= 0) {
            FirstAid.NETWORKING.sendToServer(new MessageClientRequest(MessageClientRequest.RequestType.REQUEST_REFRESH));
            syncRetryTicks = SYNC_RETRY_TICKS;
        } else {
            syncRetryTicks--;
        }
    }

    private static float getDisplayedGiveUpHoldTicks(float partialTick) {
        if (giveUpHoldTicks <= 0) {
            return 0.0F;
        }

        float extraTicks = isGiveUpKeyHeld() && !giveUpTriggered ? Math.max(0.0F, partialTick) : 0.0F;
        return Math.min(GIVE_UP_HOLD_TICKS, giveUpHoldTicks + extraTicks);
    }

    private static void updateGiveUpHoldState(Minecraft mc, PlayerDamageModel playerDamageModel) {
        if (!playerDamageModel.canGiveUp() || mc.gui.screen() != null) {
            resetGiveUpHoldState();
            return;
        }
        if (!isGiveUpKeyHeld()) {
            resetGiveUpHoldState();
            return;
        }
        if (giveUpTriggered) {
            return;
        }

        giveUpHoldTicks = Math.min(GIVE_UP_HOLD_TICKS, giveUpHoldTicks + 1);
        if (giveUpHoldTicks >= GIVE_UP_HOLD_TICKS) {
            giveUpTriggered = true;
            FirstAid.NETWORKING.sendToServer(new MessageClientRequest(MessageClientRequest.RequestType.GIVE_UP));
        }
    }

    private static void updateInteractionPromptState(Minecraft mc) {
        InteractionPrompt nextPrompt = findInteractionPrompt(mc);
        if (nextPrompt != null && (nextPrompt.type() == InteractionType.HEAL_SELF || nextPrompt.type() == InteractionType.USE_MEDICINE_SELF)) {
            resetInteractionPromptHoldState();
            interactionPrompt = nextPrompt;
            return;
        }

        if (interactionPrompt == null
                || nextPrompt == null
                || interactionPrompt.targetId() != nextPrompt.targetId()
                || interactionPrompt.type() != nextPrompt.type()
                || interactionPrompt.hand() != nextPrompt.hand()
                || interactionPrompt.holdDurationTicks() != nextPrompt.holdDurationTicks()) {
            resetInteractionPromptHoldState();
        }

        interactionPrompt = nextPrompt;
        if (interactionPrompt != null && mc.gui.screen() == null && interactionPrompt.type() != InteractionType.INVALID_ITEM && interactionPrompt.isSneaking()) {
            int holdDurationTicks = getCurrentInteractionHoldDurationTicks();
            interactionHoldTicks = Math.min(holdDurationTicks, interactionHoldTicks + 1);
            if ((interactionPrompt.type() == InteractionType.RESCUE
                    || interactionPrompt.type() == InteractionType.SELF_DEFIB)
                    && interactionHoldTicks >= RESCUE_SOUND_DELAY_TICKS
                    && !interactionSoundTriggered
                    && mc.player != null) {
                HealingSoundController.playRescueInteractionSound(mc.player.getItemInHand(interactionPrompt.hand()));
                interactionSoundTriggered = true;
            }
            if (interactionHoldTicks >= holdDurationTicks && !interactionTriggered) {
                interactionTriggered = true;
                if (interactionPrompt.type() == InteractionType.RESCUE) {
                    FirstAid.NETWORKING.sendToServer(new MessageClientRequest(MessageClientRequest.RequestType.ATTEMPT_RESCUE));
                } else if (interactionPrompt.type() == InteractionType.SELF_DEFIB) {
                    FirstAid.NETWORKING.sendToServer(new MessageClientRequest(MessageClientRequest.RequestType.ATTEMPT_SELF_DEFIB));
                } else if (interactionPrompt.type() == InteractionType.EXECUTE) {
                    FirstAid.NETWORKING.sendToServer(new MessageClientRequest(MessageClientRequest.RequestType.ATTEMPT_EXECUTION));
                }
            }
        } else {
            resetInteractionPromptHoldState();
        }
    }

    private static InteractionPrompt findInteractionPrompt(Minecraft mc) {
        if (pendingHealingSelection != null && mc.player != null && mc.player.isAlive() && !isUnconscious(mc.player)) {
            return new InteractionPrompt(
                    mc.player.getId(),
                    mc.player.getDisplayName().copy(),
                    InteractionType.HEAL_SELF,
                    isHealingUseHeld(mc),
                    pendingHealingSelection.hand(),
                    pendingHealingSelection.holdDurationTicks()
            );
        }

        if (isMedicineUseActive(mc)) {
            return new InteractionPrompt(
                    mc.player.getId(),
                    mc.player.getUseItem().getHoverName().copy(),
                    InteractionType.USE_MEDICINE_SELF,
                    true,
                    getMedicineUseHand(mc.player),
                    getMedicineUseDurationTicks(mc.player)
            );
        }

        // Self-defibrillator while critical-downed (issue #7).
        if (mc.player != null && mc.level != null && mc.player.isAlive()
                && CommonUtils.getExistingDamageModel(mc.player) instanceof PlayerDamageModel selfModel
                && selfModel.canBeRescued()) {
            InteractionHand defibHand = null;
            if (isDefibrillator(mc.player.getMainHandItem())) {
                defibHand = InteractionHand.MAIN_HAND;
            } else if (isDefibrillator(mc.player.getOffhandItem())) {
                defibHand = InteractionHand.OFF_HAND;
            }
            if (defibHand != null) {
                return new InteractionPrompt(
                        mc.player.getId(),
                        mc.player.getDisplayName().copy(),
                        InteractionType.SELF_DEFIB,
                        mc.gui.screen() == null && mc.options.keyUse.isDown(),
                        defibHand,
                        DEFIBRILLATOR_RESCUE_HOLD_TICKS
                );
            }
        }

        if (mc.player == null || mc.level == null || !mc.player.isAlive() || isUnconscious(mc.player)) {
            return null;
        }

        Player closestTarget = findClosestRescueTarget(mc);
        if (closestTarget == null) {
            return null;
        }

        InteractionSelection selection = getInteractionSelection(mc.player);
        InteractionType type = selection == null ? InteractionType.INVALID_ITEM : selection.type();
        InteractionHand hand = selection == null ? InteractionHand.MAIN_HAND : selection.hand();
        int holdDurationTicks = selection == null ? 0 : getInteractionHoldDurationTicks(mc.player.getItemInHand(hand), type);
        return new InteractionPrompt(closestTarget.getId(), closestTarget.getDisplayName().copy(), type, mc.player.isCrouching(), hand, holdDurationTicks);
    }

    private static Player findClosestRescueTarget(Minecraft mc) {
        double maxDistanceSqr = PlayerDamageModel.getRescueRange() * PlayerDamageModel.getRescueRange();
        Player closestTarget = null;
        double closestDistanceSqr = maxDistanceSqr;
        for (Player candidate : mc.level.players()) {
            if (candidate != mc.player
                    && candidate.isAlive()
                    && CommonUtils.getExistingDamageModel(candidate) instanceof PlayerDamageModel playerDamageModel
                    && playerDamageModel.canBeRescued()) {
                double distanceSqr = mc.player.distanceToSqr(candidate);
                if (distanceSqr <= closestDistanceSqr) {
                    closestDistanceSqr = distanceSqr;
                    closestTarget = candidate;
                }
            }
        }
        return closestTarget;
    }

    private static InteractionSelection getInteractionSelection(Player player) {
        if (isRescueItem(player.getMainHandItem())) {
            return new InteractionSelection(InteractionType.RESCUE, InteractionHand.MAIN_HAND);
        }
        if (CommonUtils.isExecutionItem(player.getMainHandItem())) {
            return new InteractionSelection(InteractionType.EXECUTE, InteractionHand.MAIN_HAND);
        }
        if (isRescueItem(player.getOffhandItem())) {
            return new InteractionSelection(InteractionType.RESCUE, InteractionHand.OFF_HAND);
        }
        if (CommonUtils.isExecutionItem(player.getOffhandItem())) {
            return new InteractionSelection(InteractionType.EXECUTE, InteractionHand.OFF_HAND);
        }
        return null;
    }

    private static boolean isRescueItem(ItemStack stack) {
        return stack.is(RegistryObjects.BANDAGE.get()) || stack.is(RegistryObjects.PLASTER.get())
                || isDefibrillator(stack) || stack.is(RegistryObjects.ADRENALINE_INJECTOR.get());
    }

    private static boolean isDefibrillator(ItemStack stack) {
        return stack.is(RegistryObjects.DEFIBRILLATOR.get());
    }

    private static int getCurrentInteractionHoldDurationTicks() {
        if (interactionPrompt == null) {
            return 0;
        }
        if (interactionPrompt.type() == InteractionType.HEAL_SELF) {
            return pendingHealingSelection == null ? 0 : pendingHealingSelection.holdDurationTicks();
        }
        if (interactionPrompt.type() == InteractionType.USE_MEDICINE_SELF) {
            Minecraft minecraft = Minecraft.getInstance();
            return minecraft.player == null ? 0 : getMedicineUseDurationTicks(minecraft.player);
        }
        return interactionPrompt.holdDurationTicks();
    }

    private static int getInteractionHoldDurationTicks(ItemStack stack, InteractionType type) {
        return switch (type) {
            case RESCUE -> isDefibrillator(stack) || stack.is(RegistryObjects.ADRENALINE_INJECTOR.get())
                    ? DEFIBRILLATOR_RESCUE_HOLD_TICKS : RESCUE_HOLD_TICKS;
            case SELF_DEFIB -> DEFIBRILLATOR_RESCUE_HOLD_TICKS;
            case EXECUTE -> EXECUTION_HOLD_TICKS;
            default -> 0;
        };
    }

    private static float getDisplayedInteractionHoldTicks(float partialTick) {
        if (interactionPrompt != null && interactionPrompt.type() == InteractionType.HEAL_SELF) {
            return getDisplayedPendingHealingHoldTicks(partialTick);
        }
        if (interactionPrompt != null && interactionPrompt.type() == InteractionType.USE_MEDICINE_SELF) {
            return getDisplayedMedicineUseTicks(Minecraft.getInstance(), partialTick);
        }
        if (interactionHoldTicks <= 0) {
            return 0.0F;
        }

        int holdDurationTicks = getCurrentInteractionHoldDurationTicks();
        float extraTicks = interactionPrompt != null
                && interactionPrompt.type() != InteractionType.INVALID_ITEM
                && interactionPrompt.isSneaking()
                && Minecraft.getInstance().gui.screen() == null
                ? Math.max(0.0F, partialTick)
                : 0.0F;
        return Math.min(holdDurationTicks, interactionHoldTicks + extraTicks);
    }

    private static void updatePendingHealingState(Minecraft mc, AbstractPlayerDamageModel damageModel) {
        if (pendingHealingSelection == null || mc.player == null) {
            return;
        }

        if (!mc.player.isAlive() || isUnconscious(mc.player) || damageModel == null) {
            clearPendingHealingSelection(mc.player);
            return;
        }

        if (mc.gui.screen() != null && !(mc.gui.screen() instanceof GuiHealthScreen)) {
            clearPendingHealingSelection(mc.player);
            return;
        }

        ItemStack currentStack = mc.player.getItemInHand(pendingHealingSelection.hand());
        if (!(currentStack.getItem() instanceof ItemHealing) || !ItemStack.isSameItemSameComponents(currentStack, pendingHealingSelection.selectedStack())) {
            clearPendingHealingSelectionWithFeedback(mc);
            return;
        }

        var damageablePart = damageModel.getFromEnum(pendingHealingSelection.part());
        if (damageablePart.activeHealer != null || CommonUtils.isPartVisuallyFull(damageablePart)) {
            clearPendingHealingSelection(mc.player);
            return;
        }

        if (mc.gui.screen() instanceof GuiHealthScreen || !isHealingUseHeld(mc)) {
            pendingHealingSelection = pendingHealingSelection.withProgress(0, false);
            return;
        }

        int holdDurationTicks = pendingHealingSelection.holdDurationTicks();
        int nextHoldTicks = holdDurationTicks <= 0 ? 0 : Math.min(holdDurationTicks, pendingHealingSelection.holdTicks() + 1);
        if (!pendingHealingSelection.triggered() && (holdDurationTicks <= 0 || nextHoldTicks >= holdDurationTicks)) {
            ItemStack completedStack = currentStack.copyWithCount(1);
            FirstAid.NETWORKING.sendToServer(new MessageApplyHealingItem(pendingHealingSelection.part(), pendingHealingSelection.hand()));
            HealingSoundController.playHealingApplySound(completedStack);
            requireUseReleaseBeforeHealingSelection = true;
            clearPendingHealingSelection(mc.player);
        } else {
            pendingHealingSelection = pendingHealingSelection.withProgress(nextHoldTicks, false);
        }
    }

    private static void updateMedicineUseFeedback(Minecraft mc) {
    }

    private static int getHealingHoldDurationTicks(ItemHealing itemHealing, ItemStack stack) {
        return Mth.ceil(Math.max(0, itemHealing.getApplyTime(stack)) / 50.0F);
    }

    private static float getDisplayedPendingHealingHoldTicks(float partialTick) {
        if (pendingHealingSelection == null) {
            return 0.0F;
        }

        int holdDurationTicks = pendingHealingSelection.holdDurationTicks();
        if (holdDurationTicks <= 0) {
            return 0.0F;
        }

        float extraTicks = isHealingUseHeld(Minecraft.getInstance()) ? Math.max(0.0F, partialTick) : 0.0F;
        return Math.min(holdDurationTicks, pendingHealingSelection.holdTicks() + extraTicks);
    }

    private static boolean isMedicineUseActive(Minecraft mc) {
        return mc.player != null
                && mc.player.isAlive()
                && !isUnconscious(mc.player)
                && mc.gui.screen() == null
                && mc.player.isUsingItem()
                && mc.player.getUseItem().getItem() instanceof ItemMedicine;
    }

    private static InteractionHand getMedicineUseHand(Player player) {
        InteractionHand usedHand = player.getUsedItemHand();
        return usedHand == null ? InteractionHand.MAIN_HAND : usedHand;
    }

    private static int getMedicineUseDurationTicks(Player player) {
        ItemStack stack = player.getUseItem();
        return stack.getItem() instanceof ItemMedicine itemMedicine ? itemMedicine.getUseDuration(stack, player) : 0;
    }

    private static float getDisplayedMedicineUseTicks(Minecraft mc, float partialTick) {
        if (!isMedicineUseActive(mc)) {
            return 0.0F;
        }
        int holdDurationTicks = getMedicineUseDurationTicks(mc.player);
        if (holdDurationTicks <= 0) {
            return 0.0F;
        }
        int usedTicks = Math.max(0, holdDurationTicks - mc.player.getUseItemRemainingTicks());
        return Math.min((float) holdDurationTicks, usedTicks + Math.max(0.0F, partialTick));
    }

    private static String formatSingleDecimal(float value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static Component getStyledRescueAction() {
        return Component.translatable("firstaid.gui.prompt_action_rescue").withStyle(ChatFormatting.GREEN);
    }

    private static Component getStyledExecutionAction() {
        return Component.translatable("firstaid.gui.prompt_action_execute").withStyle(ChatFormatting.RED);
    }

    private static boolean isGiveUpKeyHeld() {
        Minecraft mc = Minecraft.getInstance();
        return mc.gui.screen() == null && ClientHooks.GIVE_UP.isDown();
    }

    private static boolean isHealingUseHeld(Minecraft mc) {
        if (pendingHealingSelection == null || mc.player == null || mc.gui.screen() != null || !mc.options.keyUse.isDown()) {
            return false;
        }

        InteractionHand usedItemHand = mc.player.getUsedItemHand();
        return usedItemHand == null || usedItemHand == pendingHealingSelection.hand();
    }

    private static void resetGiveUpHoldState() {
        giveUpHoldTicks = 0;
        giveUpTriggered = false;
    }

    private static void resetInteractionPromptState() {
        resetInteractionPromptHoldState();
        interactionPrompt = null;
    }

    private static void resetInteractionPromptHoldState() {
        interactionHoldTicks = 0;
        interactionTriggered = false;
        interactionSoundTriggered = false;
        HealingSoundController.stopRescueInteractionSound();
    }

    private static void clearPendingHealingSelection() {
        pendingHealingSelection = null;
    }

    private static void clearPendingHealingSelection(Player player) {
        clearPendingHealingSelection();
        if (player != null && player.isUsingItem()) {
            player.stopUsingItem();
        }
    }

    private static void clearPendingHealingSelectionWithFeedback(Minecraft mc) {
        clearPendingHealingSelection(mc.player);
        if (mc.player != null) {
            mc.player.sendOverlayMessage(Component.translatable("firstaid.gui.healing_selection_cleared").withStyle(ChatFormatting.YELLOW));
        }
    }

    private static boolean shouldBlockMedicineReuse(Minecraft mc) {
        if (mc.player == null || !ItemMedicine.isClientReuseBlocked(mc.player)) {
            return false;
        }

        ItemStack mainHandStack = mc.player.getMainHandItem();
        ItemStack offHandStack = mc.player.getOffhandItem();
        return mainHandStack.getItem() instanceof ItemMedicine || offHandStack.getItem() instanceof ItemMedicine;
    }

    private record InteractionPrompt(int targetId, Component targetName, InteractionType type, boolean isSneaking, InteractionHand hand, int holdDurationTicks) {
    }

    private record InteractionSelection(InteractionType type, InteractionHand hand) {
    }

    private record PendingHealingSelection(
            EnumPlayerPart part,
            InteractionHand hand,
            ItemStack selectedStack,
            int holdDurationTicks,
            int holdTicks,
            boolean triggered
    ) {
        private PendingHealingSelection withProgress(int holdTicks, boolean triggered) {
            return new PendingHealingSelection(this.part, this.hand, this.selectedStack, this.holdDurationTicks, holdTicks, triggered);
        }
    }

    private enum InteractionType {
        HEAL_SELF,
        USE_MEDICINE_SELF,
        SELF_DEFIB,
        RESCUE,
        EXECUTE,
        INVALID_ITEM
    }
}
