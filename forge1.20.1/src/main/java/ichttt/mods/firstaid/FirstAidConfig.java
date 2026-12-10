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

package ichttt.mods.firstaid;

import ichttt.mods.firstaid.api.enums.EnumPlayerPart;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.electronwill.nightconfig.core.file.FileConfig;
import com.electronwill.nightconfig.core.file.FileWatcher;
import com.electronwill.nightconfig.core.io.ParsingException;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.config.ConfigFileTypeHandler;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.apache.commons.lang3.tuple.Pair;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class FirstAidConfig {
    static final ForgeConfigSpec serverSpec;
    static final ForgeConfigSpec generalSpec;
    static final ForgeConfigSpec clientSpec;
    public static final FirstAidConfig.Server SERVER;
    public static final FirstAidConfig.General GENERAL;
    public static final FirstAidConfig.Client CLIENT;

    /*
     * firstaid-server.toml has two writers: First Aid's commands on the server thread and the loader's config watcher,
     * which reloads the file on its own thread after every write (Forge right away, NeoForge 0.5 s after the last one).
     * A reload that read the file before a newer setting was saved puts the older copy back, so the setting is lost in
     * memory and, with the next save, on disk. Values set through setServerValue are remembered and re-applied after a
     * reload for as long as the file still holds First Aid's own last save; edits made outside the game win as before.
     * Forge reloads in place (it clears the live values and parses the file into them), so a value written during
     * that parse breaks it; First Aid therefore also moves those reloads onto the server thread, see watchServerConfig.
     */
    private static final long COMMAND_VALUE_LIFETIME_NANOS = 5_000_000_000L;
    private static final Map<ForgeConfigSpec.ConfigValue<?>, Object> commandValues = new LinkedHashMap<>();
    private static final AtomicInteger serverConfigReloads = new AtomicInteger();
    private static volatile Path serverConfigPath;
    private static int handledServerConfigReloads;
    private static byte[] lastSavedServerConfig;
    private static long lastServerConfigSave;

    /*
     * Forge 1.20.1 watches config files with NightConfig 3.6, which skips a change once the JDK has merged its modify
     * events into one (WatchEvent.count() > 1). Windows usually reports a save as two such events, so an edit made
     * outside the game was sometimes never reloaded. Its watcher also reloads on the first event, often while the file
     * is still being written; the half-read file then fails the spec and is "corrected" to defaults over the edit.
     * First Aid therefore compares the files' contents once a second (sooner after a watcher event) and reloads a change
     * only once the file reads the same a few ticks later, on the client or server thread.
     */
    private static final int CONFIG_CHECK_TICKS = 20;
    private static final int CONFIG_SETTLE_TICKS = 5;
    private static final SettledFile clientFile = new SettledFile();
    private static final SettledFile serverFile = new SettledFile();
    private static volatile ModConfig clientConfig;
    private static volatile ModConfig serverConfig;

    static {
        final Pair<FirstAidConfig.Server, ForgeConfigSpec> specPair = new ForgeConfigSpec.Builder().configure(FirstAidConfig.Server::new);
        serverSpec = specPair.getRight();
        SERVER = specPair.getLeft();
    }

    static {
        final Pair<FirstAidConfig.General, ForgeConfigSpec> specPair = new ForgeConfigSpec.Builder().configure(FirstAidConfig.General::new);
        generalSpec = specPair.getRight();
        GENERAL = specPair.getLeft();
    }

    static {
        final Pair<FirstAidConfig.Client, ForgeConfigSpec> specPair = new ForgeConfigSpec.Builder().configure(FirstAidConfig.Client::new);
        clientSpec = specPair.getRight();
        CLIENT = specPair.getLeft();
    }

    public static void saveClient() {
        clientSpec.save();
        ModConfig config = clientConfig;
        if (config != null) {
            clientFile.known = readConfig(configPath(config));
        }
    }

    /** Client thread, every client tick: reloads firstaid-client.toml after it changed on disk. Returns true after a reload. */
    public static boolean tickClientConfig() {
        ModConfig config = clientConfig;
        if (config == null) {
            return false;
        }
        CommentedFileConfig data = (CommentedFileConfig) config.getConfigData();
        byte[] settled = clientFile.tick(data.getNioPath());
        if (settled == null) {
            return false;
        }
        clientFile.known = settled;
        try {
            data.load();
        } catch (ParsingException error) {
            // Probably saved halfway by an editor; keep the current values until the next valid save.
            FirstAid.LOGGER.warn("Ignoring edited {} until it parses again: {}", data.getNioPath().getFileName(), error.getMessage());
            return false;
        }
        if (!clientSpec.isCorrect(data)) {
            FirstAid.LOGGER.warn("Configuration file {} is not correct. Correcting", data.getNioPath());
            ConfigFileTypeHandler.backUpConfig(data);
            clientSpec.correct(data);
            data.save();
            clientFile.known = readConfig(data.getNioPath());
        }
        clientSpec.afterReload();
        FirstAid.LOGGER.info("Reloaded {} after it was edited", data.getNioPath().getFileName());
        return true;
    }

    public static ForgeConfigSpec.IntValue getPartMaxHealth(EnumPlayerPart part) {
        return switch (part) {
            case HEAD -> SERVER.maxHealthHead;
            case BODY -> SERVER.maxHealthBody;
            case LEFT_ARM -> SERVER.maxHealthLeftArm;
            case RIGHT_ARM -> SERVER.maxHealthRightArm;
            case LEFT_LEG -> SERVER.maxHealthLeftLeg;
            case RIGHT_LEG -> SERVER.maxHealthRightLeg;
            case LEFT_FOOT -> SERVER.maxHealthLeftFoot;
            case RIGHT_FOOT -> SERVER.maxHealthRightFoot;
        };
    }

    public static void resetServerSettings() {
        resetValues(serverSpec.getValues());
        // Save before copying to the runtime state: saving re-applies defaults a concurrent reload put back.
        saveServer();
        applyCommandSettings();
    }

    private static void resetValues(UnmodifiableConfig values) {
        for (Object value : values.valueMap().values()) {
            if (value instanceof UnmodifiableConfig section) {
                resetValues(section);
            } else if (value instanceof ForgeConfigSpec.ConfigValue<?> configValue) {
                resetValue(configValue);
            }
        }
    }

    private static <T> void resetValue(ForgeConfigSpec.ConfigValue<T> value) {
        setServerValue(value, value.getDefault());
        value.clearCache();
    }

    public static void persistCommandSettings() {
        setServerValue(SERVER.dynamicPainEnabled, FirstAid.dynamicPainEnabled);
        setServerValue(SERVER.mildPainLevel, FirstAid.mildPainLevel);
        setServerValue(SERVER.enablePainVignette, FirstAid.enablePainVignette);
        setServerValue(SERVER.enablePainBlur, FirstAid.enablePainBlur);
        setServerValue(SERVER.enablePainFovCompression, FirstAid.enablePainFovCompression);
        setServerValue(SERVER.enablePainAudioEffects, FirstAid.enablePainAudioEffects);
        setServerValue(SERVER.lowSuppressionEnabled, FirstAid.lowSuppressionEnabled);
        setServerValue(SERVER.projectileSuppressionEnabled, FirstAid.projectileSuppressionEnabled);
        setServerValue(SERVER.lowSuppressionMultiplier, (double) FirstAid.lowSuppressionMultiplier);
        setServerValue(SERVER.suppressionGainMultiplier, (double) FirstAid.suppressionGainMultiplier);
        setServerValue(SERVER.adrenalineReliefMultiplier, (double) FirstAid.adrenalineReliefMultiplier);
        setServerValue(SERVER.rescueWakeUpEnabled, FirstAid.rescueWakeUpEnabled);
        setServerValue(SERVER.rescueWakeUpDelaySeconds, FirstAid.rescueWakeUpDelaySeconds);
        setServerValue(SERVER.morphineActivationDelaySeconds, FirstAid.morphineActivationDelaySeconds);
        setServerValue(SERVER.painkillerActivationDelaySeconds, FirstAid.painkillerActivationDelaySeconds);
        setServerValue(SERVER.naturalRegenMode, FirstAid.naturalRegenMode);
        setServerValue(SERVER.naturalRegenStrategy, FirstAid.naturalRegenStrategy);
        setServerValue(SERVER.naturalRegenLimitRatio, (double) FirstAid.naturalRegenLimitRatio);
        setServerValue(SERVER.naturalRegenCriticalPriorityRatio, (double) FirstAid.naturalRegenCriticalPriorityRatio);
        setServerValue(SERVER.allowNaturalRegeneration, FirstAid.naturalRegenMode != FirstAid.NaturalRegenMode.OFF);
        setServerValue(SERVER.useFriendlyRandomDistribution, FirstAid.useFriendlyRandomDistribution);
        setServerValue(SERVER.friendlyRandomDistributionChance, (double) FirstAid.clampFriendlyRandomDistributionChance(FirstAid.friendlyRandomDistributionChance));
        setServerValue(SERVER.medicineEffectMode, FirstAid.medicineEffectMode);
        setServerValue(SERVER.medicineTimingMultiplier, (double) FirstAid.medicineTimingMultiplier);
        setServerValue(SERVER.injuryDebuffMode, FirstAid.injuryDebuffMode);
        setServerValue(SERVER.knockdownMode, FirstAid.knockdownMode);
        setServerValue(SERVER.knockdownOverflowCoefficient, FirstAid.knockdownOverflowCoefficient);
        setServerValue(SERVER.lowInjuryDebuffDamageScale, (double) FirstAid.lowInjuryDebuffDamageScale);
        setServerValue(SERVER.lowInjuryDebuffAmplifierScale, (double) FirstAid.lowInjuryDebuffAmplifierScale);
        setServerValue(SERVER.lowInjuryDebuffDurationScale, (double) FirstAid.lowInjuryDebuffDurationScale);
        setServerValue(SERVER.suppressionEntityBlacklist, serializeResourceLocationList(FirstAid.suppressionEntityBlacklist));
        saveServer();
    }

    /** Sets a server setting for a command; persist it with {@link #persistCommandSettings()}. Server thread only. */
    public static <T> void setServerValue(ForgeConfigSpec.ConfigValue<T> value, T newValue) {
        commandValues.put(value, newValue);
        if (!Objects.equals(currentValue(value), newValue)) {
            value.set(newValue);
        }
    }

    public static void onConfigLoading(ModConfigEvent.Loading event) {
        ModConfig config = event.getConfig();
        if (config.getSpec() == clientSpec && config.getConfigData() instanceof CommentedFileConfig) {
            watchClientConfig(config);
        } else if (trackServerConfig(config) && serverConfigPath != null) {
            watchServerConfig(config);
        }
    }

    /** Replaces the handler Forge registered for firstaid-client.toml: the watcher only flags the change for tickClientConfig. */
    private static void watchClientConfig(ModConfig config) {
        Path path = configPath(config);
        clientConfig = config;
        clientFile.known = readConfig(path);
        try {
            FileWatcher.defaultInstance().setWatch(path, () -> clientFile.changed.set(true));
        } catch (IOException error) {
            throw new UncheckedIOException("Could not watch " + path, error);
        }
    }

    /**
     * Replaces the handler Forge registered for firstaid-server.toml. While a server runs the reload is queued onto its
     * thread, between commands, instead of parsing into the live values next to them; a change that is First Aid's own
     * last save is skipped. Otherwise it reloads like Forge's ConfigFileTypeHandler.ConfigWatcher.
     */
    private static void watchServerConfig(ModConfig config) {
        serverConfig = config;
        serverFile.known = readServerConfig();
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        try {
            FileWatcher.defaultInstance().setWatch(serverConfigPath, () -> {
                Thread.currentThread().setContextClassLoader(classLoader);
                MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
                if (server == null) {
                    reloadServerConfig(config);
                } else {
                    // tickServerConfig reloads it on the server thread once the file has settled
                    serverFile.changed.set(true);
                }
            });
        } catch (IOException error) {
            throw new UncheckedIOException("Could not watch " + serverConfigPath, error);
        }
    }

    private static void reloadServerConfig(ModConfig config) {
        if (serverSpec.isCorrecting()) {
            return;
        }
        byte[] onDisk = readServerConfig();
        serverFile.known = onDisk;
        if (onDisk != null && Arrays.equals(onDisk, lastSavedServerConfig)) {
            return;
        }
        CommentedFileConfig data = (CommentedFileConfig) config.getConfigData();
        try {
            data.load();
        } catch (ParsingException error) {
            FirstAid.LOGGER.error("Failed to reload {}; fix the file and save it again", data.getNioPath(), error);
            return;
        }
        if (!serverSpec.isCorrect(data)) {
            FirstAid.LOGGER.warn("Configuration file {} is not correct. Correcting", data.getNioPath());
            ConfigFileTypeHandler.backUpConfig(data);
            serverSpec.correct(data);
            data.save();
            serverFile.known = readServerConfig();
        }
        serverSpec.afterReload();
        serverConfigReloads.incrementAndGet();
    }

    /**
     * Runs at the end of every server tick, on the server thread. Returns true after the file was reloaded,
     * once the settings mirrored on {@link FirstAid} match the reloaded values again.
     */
    public static boolean tickServerConfig() {
        ModConfig config = serverConfig;
        if (config != null && serverFile.tick(serverConfigPath) != null) {
            reloadServerConfig(config);
        }
        int reloads = serverConfigReloads.get();
        boolean reloaded = reloads != handledServerConfigReloads;
        handledServerConfigReloads = reloads;
        if (commandValues.isEmpty()) {
            if (reloaded) {
                applyCommandSettings();
            }
            return reloaded;
        }
        if (reloaded) {
            restoreCommandValues();
            applyCommandSettings();
        } else if (System.nanoTime() - lastServerConfigSave > COMMAND_VALUE_LIFETIME_NANOS) {
            // Every reload of First Aid's last save has long finished.
            forgetCommandValues();
        }
        return reloaded;
    }

    public static void forgetCommandValues() {
        commandValues.clear();
        lastSavedServerConfig = null;
    }

    private static boolean trackServerConfig(ModConfig config) {
        Object spec = config.getSpec();
        if (spec != serverSpec) {
            return false;
        }
        serverConfigPath = config.getConfigData() instanceof FileConfig file ? file.getNioPath() : null;
        return true;
    }

    private static void restoreCommandValues() {
        byte[] saved = readServerConfig();
        if (saved == null || !Arrays.equals(saved, lastSavedServerConfig)) {
            // The file was changed outside First Aid; keep what the loader reloaded from it.
            forgetCommandValues();
            return;
        }
        if (!commandValuesApplied()) {
            FirstAid.LOGGER.debug("A reload of an older {} reverted First Aid settings; restoring them", serverConfigPath.getFileName());
            saveServer();
        }
    }

    private static void saveServer() {
        // A reload may put an older copy back while this saves; save again until memory holds every value.
        for (int attempt = 0; attempt < 3; attempt++) {
            applyCommandValues();
            serverSpec.save();
            if (commandValuesApplied()) {
                break;
            }
        }
        lastSavedServerConfig = readServerConfig();
        serverFile.known = lastSavedServerConfig;
        lastServerConfigSave = System.nanoTime();
    }

    private static void applyCommandValues() {
        for (Map.Entry<ForgeConfigSpec.ConfigValue<?>, Object> entry : commandValues.entrySet()) {
            if (!Objects.equals(currentValue(entry.getKey()), entry.getValue())) {
                setUnchecked(entry.getKey(), entry.getValue());
            }
        }
    }

    private static boolean commandValuesApplied() {
        for (Map.Entry<ForgeConfigSpec.ConfigValue<?>, Object> entry : commandValues.entrySet()) {
            if (!Objects.equals(currentValue(entry.getKey()), entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    /** The value in the loaded config; the cache may still hold a value from before the last reload. */
    private static Object currentValue(ForgeConfigSpec.ConfigValue<?> value) {
        value.clearCache();
        return value.get();
    }

    @SuppressWarnings("unchecked")
    private static <T> void setUnchecked(ForgeConfigSpec.ConfigValue<T> value, Object newValue) {
        value.set((T) newValue);
    }

    private static byte[] readServerConfig() {
        return readConfig(serverConfigPath);
    }

    private static Path configPath(ModConfig config) {
        return ((CommentedFileConfig) config.getConfigData()).getNioPath();
    }

    private static byte[] readConfig(Path path) {
        if (path == null) {
            return null;
        }
        try {
            return Files.readAllBytes(path);
        } catch (IOException error) {
            // An editor may hold the file while it saves; the next check reads it again.
            FirstAid.LOGGER.debug("Could not read {}: {}", path, error.toString());
            return null;
        }
    }

    /** Tells when a watched config file is ready to reload: its contents changed and then read the same a few ticks later. */
    private static final class SettledFile {
        final AtomicBoolean changed = new AtomicBoolean();
        /** The contents last loaded or saved by First Aid. */
        volatile byte[] known;
        private byte[] pending;
        private int ticks;

        /** Called every tick by the thread that reloads the file; returns the settled new contents, or null. */
        byte[] tick(Path path) {
            if (changed.getAndSet(false)) {
                ticks = Math.max(ticks, CONFIG_CHECK_TICKS - CONFIG_SETTLE_TICKS);
            }
            if (++ticks < CONFIG_CHECK_TICKS) {
                return null;
            }
            ticks = 0;
            byte[] onDisk = readConfig(path);
            if (onDisk == null || Arrays.equals(onDisk, known)) {
                pending = null;
                return null;
            }
            if (!Arrays.equals(onDisk, pending)) {
                // Just changed, or still being written: look again shortly and load it if it still reads the same.
                pending = onDisk;
                ticks = CONFIG_CHECK_TICKS - CONFIG_SETTLE_TICKS;
                return null;
            }
            pending = null;
            return onDisk;
        }
    }

    public static void applyCommandSettings() {
        FirstAid.dynamicPainEnabled = SERVER.dynamicPainEnabled.get();
        FirstAid.mildPainLevel = SERVER.mildPainLevel.get();
        FirstAid.enablePainVignette = SERVER.enablePainVignette.get();
        FirstAid.enablePainBlur = SERVER.enablePainBlur.get();
        FirstAid.enablePainFovCompression = SERVER.enablePainFovCompression.get();
        FirstAid.enablePainAudioEffects = SERVER.enablePainAudioEffects.get();
        FirstAid.lowSuppressionEnabled = SERVER.lowSuppressionEnabled.get();
        FirstAid.projectileSuppressionEnabled = SERVER.projectileSuppressionEnabled.get();
        FirstAid.lowSuppressionMultiplier = SERVER.lowSuppressionMultiplier.get().floatValue();
        FirstAid.suppressionGainMultiplier = SERVER.suppressionGainMultiplier.get().floatValue();
        FirstAid.adrenalineReliefMultiplier = SERVER.adrenalineReliefMultiplier.get().floatValue();
        FirstAid.rescueWakeUpEnabled = SERVER.rescueWakeUpEnabled.get();
        FirstAid.rescueWakeUpDelaySeconds = SERVER.rescueWakeUpDelaySeconds.get();
        FirstAid.morphineActivationDelaySeconds = SERVER.morphineActivationDelaySeconds.get();
        FirstAid.painkillerActivationDelaySeconds = SERVER.painkillerActivationDelaySeconds.get();
        FirstAid.naturalRegenMode = SERVER.naturalRegenMode.get();
        FirstAid.naturalRegenStrategy = SERVER.naturalRegenStrategy.get();
        FirstAid.naturalRegenLimitRatio = SERVER.naturalRegenLimitRatio.get().floatValue();
        FirstAid.naturalRegenCriticalPriorityRatio = SERVER.naturalRegenCriticalPriorityRatio.get().floatValue();
        FirstAid.useFriendlyRandomDistribution = SERVER.useFriendlyRandomDistribution.get();
        FirstAid.friendlyRandomDistributionChance = SERVER.friendlyRandomDistributionChance.get().floatValue();
        FirstAid.medicineEffectMode = SERVER.medicineEffectMode.get();
        FirstAid.medicineTimingMultiplier = SERVER.medicineTimingMultiplier.get().floatValue();
        FirstAid.injuryDebuffMode = SERVER.injuryDebuffMode.get();
        FirstAid.knockdownMode = SERVER.knockdownMode.get();
        FirstAid.knockdownOverflowCoefficient = SERVER.knockdownOverflowCoefficient.get();
        FirstAid.lowInjuryDebuffDamageScale = SERVER.lowInjuryDebuffDamageScale.get().floatValue();
        FirstAid.lowInjuryDebuffAmplifierScale = SERVER.lowInjuryDebuffAmplifierScale.get().floatValue();
        FirstAid.lowInjuryDebuffDurationScale = SERVER.lowInjuryDebuffDurationScale.get().floatValue();
        FirstAid.setSuppressionEntityBlacklist(parseResourceLocationList(SERVER.suppressionEntityBlacklist.get()));
    }

    private static List<ResourceLocation> parseResourceLocationList(List<? extends String> entries) {
        List<ResourceLocation> values = new ArrayList<>();
        if (entries == null) {
            return values;
        }
        for (String entry : entries) {
            if (entry == null || entry.trim().isEmpty()) {
                continue;
            }
            ResourceLocation id = ResourceLocation.tryParse(entry.trim());
            if (id == null) {
                FirstAid.LOGGER.warn("Invalid suppression entity blacklist entry {}", entry);
                continue;
            }
            values.add(id);
        }
        return values;
    }

    private static List<String> serializeResourceLocationList(Iterable<ResourceLocation> entries) {
        List<String> values = new ArrayList<>();
        for (ResourceLocation entry : entries) {
            values.add(entry.toString());
        }
        return values;
    }

    public static class Server {

        public enum VanillaHealthCalculationMode {
            AVERAGE_ALL, AVERAGE_CRITICAL, MIN_CRITICAL, CRITICAL_50_PERCENT_OTHER_50_PERCENT
        }

        public enum ArmorEnchantmentMode {
            GLOBAL_ENCHANTMENTS, LOCAL_ENCHANTMENTS
        }

        Server(ForgeConfigSpec.Builder builder) {
            builder.comment("Server to Client synced configuration settings").push("Damage System");

            maxHealthHead = healthEntry(builder, "Head", 4);
            maxHealthLeftArm = healthEntry(builder, "Left Arm", 4);
            maxHealthLeftLeg = healthEntry(builder, "Left Leg", 4);
            maxHealthLeftFoot = healthEntry(builder, "Left Foot", 4);
            maxHealthBody = healthEntry(builder, "Body", 6);
            maxHealthRightArm = healthEntry(builder, "Right Arm", 4);
            maxHealthRightLeg = healthEntry(builder, "Right Leg", 4);
            maxHealthRightFoot = healthEntry(builder, "Right Foot", 4);
            causeDeathHead = builder
                    .comment("True if the head can cause death if health drops to 0")
                    .translation("firstaid.config.causedeath.head")
                    .define("causeDeathHead", true);
            causeDeathBody = builder
                    .comment("True if the body can cause death if health drops to 0")
                    .translation("firstaid.config.causedeath.body")
                    .define("causeDeathBody", true);

            builder.pop().push("Locational Armor").push("Armor");

            headArmorMultiplier = multiplierEntry(builder, "Head", 6D);
            chestArmorMultiplier = multiplierEntry(builder, "Chest", 2.5D);
            legsArmorMultiplier = multiplierEntry(builder, "Legs", 3D);
            feetArmorMultiplier = multiplierEntry(builder, "Feet", 6D);

            headArmorOffset = offsetEntry(builder, "Head", 1D);
            chestArmorOffset = offsetEntry(builder, "Chest", 0D);
            legsArmorOffset = offsetEntry(builder, "Legs", 0D);
            feetArmorOffset = offsetEntry(builder, "Feet", 0D);

            builder.pop().push("Toughness");

            headThoughnessMultiplier = multiplierEntry(builder, "Head", 4D);
            chestThoughnessMultiplier = multiplierEntry(builder, "Chest", 3D);
            legsThoughnessMultiplier = multiplierEntry(builder, "Legs", 3D);
            feetThoughnessMultiplier = multiplierEntry(builder, "Feet", 3.5D);

            headThoughnessOffset = offsetEntry(builder, "Head", 0D);
            chestThoughnessOffset = offsetEntry(builder, "Chest", 0D);
            legsThoughnessOffset = offsetEntry(builder, "Legs", 0D);
            feetThoughnessOffset = offsetEntry(builder, "Feet", 0D);

            builder.pop(2).push("Internal Healing");

            bandage = new IEEntry(builder, "bandage", 4, 18, 2500);
            plaster = new IEEntry(builder, "plaster", 2, 22, 3000);

            builder.pop().push("External Healing");

            allowNaturalRegeneration = builder
                    .comment("Allow vanilla's natural regeneration. Requires \"allowOtherHealingItems\" to be true", "**WARNING** This sets the gamerule \"naturalRegeneration\" for all of your worlds internally, so it persists even if you remove the mod")
                    .translation("firstaid.config.allownaturalregeneration")
                    .worldRestart()
                    .define("allowNaturalRegeneration", false);

            allowOtherHealingItems = builder
                    .comment("If false, healing potions and other healing items will have no effect")
                    .translation("firstaid.config.allowotherhealingitems")
                    .define("allowOtherHealingItems", true);

            sleepHealPercentage = builder
                    .comment("Specifies how much percent of the max health should be restored when sleeping")
                    .translation("firstaid.config.sleephealpercentage")
                    .defineInRange("sleepHealPercentage", 0.07D, 0D, 1D);
            otherRegenMultiplier = builder
                    .comment("The value external regen will be multiplied with. Has no effect if \"allowOtherHealingItems\" is disabled")
                    .translation("firstaid.config.otherregenmultiplier")
                    .defineInRange("otherRegenMultiplier", 0.75D, 0D, 20D);
            naturalRegenMultiplier = builder
                    .comment("The value vanilla's natural regeneration will be multiplied with. Has no effect if \"allowNaturalRegeneration\" is disabled")
                    .translation("firstaid.config.naturalregenmultiplier")
                    .defineInRange("naturalRegenMultiplier", 0.5D, 0D, 20D);
            naturalRegenMode = builder
                    .comment("Persistent mode for /firstaid naturalregen")
                    .defineEnum("naturalRegenMode", FirstAid.NaturalRegenMode.LIMITED);
            naturalRegenStrategy = builder
                    .comment("Persistent strategy for /firstaid naturalregen")
                    .defineEnum("naturalRegenStrategy", FirstAid.NaturalRegenStrategy.CRITICAL);
            resistanceReductionPercentPerLevel = builder
                    .comment("Specifies how the vanilla resistance potion effect should reduce damage.", "By default, one level of resistance reduces 20% of damage. Changing this value to e.g. 10 will reduce the reduction to 10% damage reduction per level")
                    .translation("firstaid.config.resistancereductionpercentperlevel")
                    .defineInRange("resistanceReductionPercentPerLevel", 20, 1, 40);

            builder.pop();
            builder.push("misc");
            scaleMaxHealth = builder
                    .comment("If true, max health is scaled to your hearts, and the config entries get multiplier to match the max health")
                    .translation("firstaid.config.scalemaxhealth")
                    .worldRestart()
                    .define("scaleMaxHealth", true);

            capMaxHealth = builder
                    .comment("If true, max health is capped at 6 hearts per limb. If false, it is capped at 64 hearts. Absorption uses the shared player pool.")
                    .translation("firstaid.config.scalemaxhealth")
                    .define("capMaxHealth", true);

            vanillaHealthCalculation = builder
                    .comment("Specifies how the vanilla health is calculated. Affects the vanilla visual health bar, as well as the value other mods get to see when they query the player health.",
                            "AVERAGE_ALL simply takes all limbs and calculates the average of it.",
                            "AVERAGE_CRITICAL takes all critical limbs and calculates the average of it.",
                            "MIN_CRITICAl takes the smallest health value of all critical limb.",
                            "Does not have any effect if all critical limbs have been disabled.")
                    .defineEnum("vanillaHealthCalculation", VanillaHealthCalculationMode.AVERAGE_ALL);

            useFriendlyRandomDistribution = builder
                    .comment("If enabled, random damage distributions can leave critical limbs at 1hp if possible.",
                            "When there is too much damage, the damage will still kill the player. Non-random distributions are not affected by this.")
                    .define("useFriendlyRandomDistribution", true);
            friendlyRandomDistributionChance = builder
                    .comment("Chance for friendly random damage behavior to trigger. 0 disables the protection roll, 1 always applies it when useFriendlyRandomDistribution is enabled.")
                    .defineInRange("friendlyRandomDistributionChance", FirstAid.DEFAULT_FRIENDLY_RANDOM_DISTRIBUTION_CHANCE, 0D, 1D);

            armorEnchantmentMode = builder
                    .comment("If set to LOCAL_ENCHANTMENTS, only the enchantments for the armor for the body part that is currently being damaged is taken into account. The strength of the armor is multiplied by 4 (default value, can be changed by enchantmentMultiplier), so it matches the vanilla default",
                            "If set to GLOBAL_ENCHANTMENTS, the enchantments of all armor pieces are taken into account for all body parts that have any kind of armor.")
                    .defineEnum("armorEnchantmentMode", ArmorEnchantmentMode.LOCAL_ENCHANTMENTS);

            builder.pop();

            builder.push("Command Settings");
            dynamicPainEnabled = builder
                    .comment("Persistent toggle for /firstaid pain (dynamic vs mild)")
                    .define("dynamicPainEnabled", true);
            mildPainLevel = builder
                    .comment("Pain level used when /firstaid pain mild is active")
                    .defineInRange("mildPainLevel", 1, 1, 5);
            enablePainVignette = builder
                    .comment("Enable red screen vignette overlay when in pain")
                    .define("enablePainVignette", true);
            enablePainBlur = builder
                    .comment("Enable radial pain blur / weak adrenaline warp post-processing")
                    .define("enablePainBlur", true);
            enablePainFovCompression = builder
                    .comment("Enable FOV compression (tunnel vision) when in pain")
                    .define("enablePainFovCompression", true);
            enablePainAudioEffects = builder
                    .comment("Enable severe pain audio effects (tinnitus sound)")
                    .define("enablePainAudioEffects", true);
            lowSuppressionEnabled = builder
                    .comment("Persistent toggle for /firstaid adrenaline (dynamic vs mild)")
                    .define("lowSuppressionEnabled", false);
            projectileSuppressionEnabled = builder
                    .comment("Persistent toggle for projectile near-miss adrenaline")
                    .define("projectileSuppressionEnabled", true);
            lowSuppressionMultiplier = builder
                    .comment("Visual adrenaline intensity multiplier used when /firstaid adrenaline mild is active")
                    .defineInRange("lowSuppressionMultiplier", 0.4D, 0D, 1D);

            suppressionGainMultiplier = builder

                    .comment("Global adrenaline gain multiplier for hits and projectile near misses; also set by /firstaid adrenaline gain")

                    .defineInRange("suppressionGainMultiplier", 0.15D, 0.01D, 1D);
            adrenalineReliefMultiplier = builder.comment("Adrenaline protection for injury debuffs and pain FOV; 1 restores previous strength, does not change pain blur").defineInRange("adrenalineReliefMultiplier", 1.7D, 0D, 2D);
            encounterSightRange = builder.comment("Visible hostile encounter range in blocks").defineInRange("encounterSightRange", 16.0D, 1.0D, 128.0D);
            encounterThreatRange = builder.comment("Current threat range in blocks").defineInRange("encounterThreatRange", 12.0D, 1.0D, 128.0D);
            encounterRecentAttackerTicks = builder.comment("Recent player attacker memory in ticks").defineInRange("encounterRecentAttackerTicks", 600, 1, 72000);
            adrenalineFatigueEnabled = builder.comment("Apply fatigue after prolonged adrenaline when no threats remain").define("adrenalineFatigueEnabled", true);
            adrenalineFatigueThresholdSeconds = builder.comment("Continuous adrenaline seconds before fatigue can occur").defineInRange("adrenalineFatigueThresholdSeconds", 60, 1, 3600);
            adrenalineFatigueDurationRatio = builder.comment("Fatigue duration as a fraction of adrenaline duration").defineInRange("adrenalineFatigueDurationRatio", 0.10D, 0.0D, 1.0D);
            encounterBaseIntensity = builder.comment("Minimum adrenaline intensity from seeing or being targeted by hostiles; does not affect adrenaline gained from hits").defineInRange("encounterBaseIntensity", 0.20D, 0.0D, 1.0D);
            adrenalineMaxLevel = builder.comment("Highest adrenaline tier (0-5) that combat can build from hits, projectile near misses and nearby enemies; 0 keeps combat below tier I. Adrenaline and morphine injectors still reach full strength. Also set by /firstaid adrenaline maxlevel").defineInRange("adrenalineMaxLevel", 5, 0, 5);
            adrenalineAttackGainMultiplier = builder.comment("Multiplier for adrenaline gained by hitting enemies, applied on top of suppressionGainMultiplier; 0 disables hit-driven adrenaline. Also set by /firstaid adrenaline attackgain").defineInRange("adrenalineAttackGainMultiplier", 1.0D, 0.0D, 2.0D);
            adrenalineAttackCooldownTicks = builder.comment("Minimum ticks between hit-driven adrenaline gains per player (20 ticks = 1 second); hits in the same tick such as sweeps, multishot and piercing always count once. Also set by /firstaid adrenaline attackcooldown").defineInRange("adrenalineAttackCooldownTicks", 0, 0, 200);
            adrenalineAttackHoldTicks = builder.comment("Ticks adrenaline is held after a hit before it starts to decay. Also set by /firstaid adrenaline attackhold").defineInRange("adrenalineAttackHoldTicks", 40, 0, 200);
            rescueWakeUpEnabled = builder
                    .comment("Persistent toggle for /firstaid revivewakeup (on vs off)")
                    .define("rescueWakeUpEnabled", true);
            rescueWakeUpDelaySeconds = builder
                    .comment("Persistent delay in seconds for /firstaid revivewakeup on [seconds]")
                    .defineInRange("rescueWakeUpDelaySeconds", FirstAid.DEFAULT_RESCUE_WAKE_UP_DELAY_SECONDS, 0D, 3600D);
            morphineActivationDelaySeconds = builder
                    .comment("Exact morphine activation delay in seconds")
                    .defineInRange("morphineActivationDelaySeconds", FirstAid.DEFAULT_MORPHINE_ACTIVATION_DELAY_SECONDS, 0D, 3600D);
            painkillerActivationDelaySeconds = builder
                    .comment("Exact painkiller activation delay in seconds")
                    .defineInRange("painkillerActivationDelaySeconds", FirstAid.DEFAULT_PAINKILLER_ACTIVATION_DELAY_SECONDS, 0D, 3600D);
            naturalRegenLimitRatio = builder
                    .comment("Maximum health fraction natural regeneration can restore in limited modes")
                    .defineInRange("naturalRegenLimitRatio", 0.85D, 0D, 1D);
            medicineEffectMode = builder
                    .comment("Persistent medicine timing preset selected by /firstaid medicineeffect")
                    .defineEnum("medicineEffectMode", FirstAid.MedicineEffectMode.REALISTIC);
            medicineTimingMultiplier = builder
                    .comment("Multiplier for bandage and plaster healing intervals; lower values heal faster")
                    .defineInRange("medicineTimingMultiplier", 1D, 0.01D, 20D);
            injuryDebuffMode = builder
                    .comment("Persistent injury debuff mode selected by /firstaid injurydebuff")
                    .defineEnum("injuryDebuffMode", FirstAid.InjuryDebuffMode.NORMAL);
            lowInjuryDebuffDamageScale = builder
                    .comment("Damage and healing signal multiplier for injury debuffs in low mode")
                    .defineInRange("lowInjuryDebuffDamageScale", 0.4D, 0D, 1D);
            lowInjuryDebuffAmplifierScale = builder
                    .comment("Effect amplifier multiplier for injury debuffs in low mode")
                    .defineInRange("lowInjuryDebuffAmplifierScale", 0.5D, 0D, 1D);
            lowInjuryDebuffDurationScale = builder
                    .comment("On-hit effect duration multiplier for injury debuffs in low mode")
                    .defineInRange("lowInjuryDebuffDurationScale", 0.5D, 0D, 1D);
            naturalRegenCriticalPriorityRatio = builder
                    .comment("Critical limb health fraction at or below which critical natural regeneration is prioritized")
                    .defineInRange("naturalRegenCriticalPriorityRatio", 0.85D, 0D, 1D);
            morphineUseDuration = builder
                    .comment("Use duration of morphine in ticks (20 ticks = 1 second)")
                    .defineInRange("morphineUseDuration", 40, 1, 72000);
            painkillersUseDuration = builder
                    .comment("Use duration of painkillers in ticks (20 ticks = 1 second)")
                    .defineInRange("painkillersUseDuration", 32, 1, 72000);
            adrenalineUseDuration = builder
                    .comment("Use duration of adrenaline injector in ticks (20 ticks = 1 second)")
                    .defineInRange("adrenalineUseDuration", 40, 1, 72000);
            morphineInjectorUseDuration = builder
                    .comment("Use duration of morphine injector in ticks (20 ticks = 1 second)")
                    .defineInRange("morphineInjectorUseDuration", 40, 1, 72000);
            criticalCrawlEnabled = builder
                    .comment("If true, critically downed players can crawl slowly during the first 60% of the downed timer")
                    .define("criticalCrawlEnabled", true);
            addictionEnabled = builder
                    .comment("If true, repeated morphine use builds addiction and can trigger withdrawal episodes")
                    .define("addictionEnabled", true);
            morphineAddictionGain = builder.defineInRange("morphineAddictionGain", 7.8, 0, 100);
            morphineInjectorAddictionGain = builder.defineInRange("morphineInjectorAddictionGain", 20.0D, 0.0D, 100.0D);
            bandageCraftYield = builder.defineInRange("bandageCraftYield", 4, 1, 16);
            plasterCraftYield = builder.defineInRange("plasterCraftYield", 4, 1, 16);
            painkillersCraftYield = builder.defineInRange("painkillersCraftYield", 2, 1, 16);
            morphineCraftYield = builder.defineInRange("morphineCraftYield", 1, 1, 16);
            morphineInjectorCraftUses = builder.defineInRange("morphineInjectorCraftUses", 2, 1, 1000);
            adrenalineInjectorCraftUses = builder.defineInRange("adrenalineInjectorCraftUses", 4, 1, 1000);
            defibrillatorCraftUses = builder.defineInRange("defibrillatorCraftUses", 3, 1, 1000);
            suppressionEntityBlacklist = builder
                    .comment("Entity type ids that cannot trigger adrenaline near-miss effects")
                    .defineList("suppressionEntityBlacklist", serializeResourceLocationList(FirstAid.getDefaultSuppressionEntityBlacklist()), o -> o != null && ResourceLocation.tryParse(o.toString()) != null);
            commandTipsEnabled = builder
                    .comment("If true, operators receive the FirstAid admin command tip when joining a world")
                    .define("commandTipsEnabled", true);
            knockdownMode = builder
                    .comment("Persistent toggle for /firstaid knockdown. ALWAYS: a collapsed head or body always downs the player.",
                            "CHANCE: the downed chance is exp(-knockdownOverflowCoefficient * overflow / partMaxHealth), where overflow is the damage beyond the critical part's remaining health.",
                            "NEVER: the player dies instead of going down.")
                    .defineEnum("knockdownMode", FirstAid.KnockdownMode.CHANCE);
            knockdownOverflowCoefficient = builder
                    .comment("Overflow sensitivity used by knockdownMode CHANCE; 0 always downs, higher values make heavy overkill hits lethal more often")
                    .defineInRange("knockdownOverflowCoefficient", FirstAid.DEFAULT_KNOCKDOWN_OVERFLOW_COEFFICIENT, 0D, FirstAid.MAX_KNOCKDOWN_OVERFLOW_COEFFICIENT);

            builder.pop();

            builder.push("Enchantment Handling");

            enchantmentMultiplier = builder
                    .comment("Specifies the default modifier. This is only used if armorEnchantmentMode is LOCAL_ENCHANTMENTS, as this is used scale up the values to somewhat match what vanilla balances around (as vanilla balances around global enchantments)")
                    .defineInRange("enchantmentMultiplier", 4, 0, 4);

            enchMulOverrideResourceLocations = builder
                    .comment("Specifies the overrides for the the modifier. This is only used if armorEnchantmentMode is LOCAL_ENCHANTMENTS. This can be used to set another multiplier for special enchantments",
                            "This list specifies the resource location of the enchantment. Must be fully specified and cannot use wildcard. Example: minecraft:feather_falling. First entry here will be matched to first multiplier, second entry to second multiplier and so on")
                    .defineList("resourceLocations", Collections.singletonList("minecraft:feather_falling"), o -> {
                        if (o == null || o.toString().isEmpty()) {
                            FirstAid.LOGGER.warn("Ignored empty or invalid string for resourceLocations");
                            return false;
                        } else {
                            return true;
                        }
                    });
            enchMulOverrideMultiplier = builder
                    .comment("Specifies the overrides for the the modifier. This is only used if armorEnchantmentMode is LOCAL_ENCHANTMENTS. This can be used to set another multiplier for special enchantments",
                            "This list specifies the multiplier of the corresponding resource location. See resourceLocations comment. Must be between 0 and 4")
                    .defineList("overrideMultiplier", Collections.singletonList(2), o -> {
                        try {
                            int val = Integer.parseInt(o.toString());
                            return val >= 0 && val <= 4;
                        } catch (NumberFormatException ignored) {}
                        FirstAid.LOGGER.warn("Invalid entry " + o.toString() + " for overrideMultiplier found!");
                        return false;
                    });

            builder.pop();
        }

        public final ForgeConfigSpec.IntValue maxHealthHead;
        public final ForgeConfigSpec.BooleanValue causeDeathHead;
        public final ForgeConfigSpec.IntValue maxHealthLeftArm;
        public final ForgeConfigSpec.IntValue maxHealthLeftLeg;
        public final ForgeConfigSpec.IntValue maxHealthLeftFoot;
        public final ForgeConfigSpec.IntValue maxHealthBody;
        public final ForgeConfigSpec.BooleanValue causeDeathBody;
        public final ForgeConfigSpec.IntValue maxHealthRightArm;
        public final ForgeConfigSpec.IntValue maxHealthRightLeg;
        public final ForgeConfigSpec.IntValue maxHealthRightFoot;

        public final ForgeConfigSpec.DoubleValue headArmorMultiplier;
        public final ForgeConfigSpec.DoubleValue chestArmorMultiplier;
        public final ForgeConfigSpec.DoubleValue legsArmorMultiplier;
        public final ForgeConfigSpec.DoubleValue feetArmorMultiplier;

        public final ForgeConfigSpec.DoubleValue headArmorOffset;
        public final ForgeConfigSpec.DoubleValue chestArmorOffset;
        public final ForgeConfigSpec.DoubleValue legsArmorOffset;
        public final ForgeConfigSpec.DoubleValue feetArmorOffset;

        public final ForgeConfigSpec.DoubleValue headThoughnessMultiplier;
        public final ForgeConfigSpec.DoubleValue chestThoughnessMultiplier;
        public final ForgeConfigSpec.DoubleValue legsThoughnessMultiplier;
        public final ForgeConfigSpec.DoubleValue feetThoughnessMultiplier;

        public final ForgeConfigSpec.DoubleValue headThoughnessOffset;
        public final ForgeConfigSpec.DoubleValue chestThoughnessOffset;
        public final ForgeConfigSpec.DoubleValue legsThoughnessOffset;
        public final ForgeConfigSpec.DoubleValue feetThoughnessOffset;

        public final IEEntry bandage;
        public final IEEntry plaster;

        public final ForgeConfigSpec.BooleanValue allowNaturalRegeneration;
        public final ForgeConfigSpec.BooleanValue allowOtherHealingItems;
        public final ForgeConfigSpec.DoubleValue sleepHealPercentage;
        public final ForgeConfigSpec.DoubleValue otherRegenMultiplier;
        public final ForgeConfigSpec.DoubleValue naturalRegenMultiplier;
        public final ForgeConfigSpec.EnumValue<FirstAid.NaturalRegenMode> naturalRegenMode;
        public final ForgeConfigSpec.EnumValue<FirstAid.NaturalRegenStrategy> naturalRegenStrategy;
        public final ForgeConfigSpec.IntValue resistanceReductionPercentPerLevel;

        public final ForgeConfigSpec.BooleanValue scaleMaxHealth;
        public final ForgeConfigSpec.BooleanValue capMaxHealth;
        public final ForgeConfigSpec.EnumValue<VanillaHealthCalculationMode> vanillaHealthCalculation;
        public final ForgeConfigSpec.BooleanValue useFriendlyRandomDistribution;
        public final ForgeConfigSpec.DoubleValue friendlyRandomDistributionChance;
        public final ForgeConfigSpec.EnumValue<FirstAid.MedicineEffectMode> medicineEffectMode;
        public final ForgeConfigSpec.DoubleValue medicineTimingMultiplier;
        public final ForgeConfigSpec.EnumValue<FirstAid.InjuryDebuffMode> injuryDebuffMode;
        public final ForgeConfigSpec.DoubleValue lowInjuryDebuffDamageScale;
        public final ForgeConfigSpec.DoubleValue lowInjuryDebuffAmplifierScale;
        public final ForgeConfigSpec.DoubleValue lowInjuryDebuffDurationScale;
        public final ForgeConfigSpec.EnumValue<ArmorEnchantmentMode> armorEnchantmentMode;
        public final ForgeConfigSpec.BooleanValue dynamicPainEnabled;
        public final ForgeConfigSpec.IntValue mildPainLevel;
        public final ForgeConfigSpec.BooleanValue enablePainVignette;
        public final ForgeConfigSpec.BooleanValue enablePainBlur;
        public final ForgeConfigSpec.BooleanValue enablePainFovCompression;
        public final ForgeConfigSpec.BooleanValue enablePainAudioEffects;
        public final ForgeConfigSpec.BooleanValue lowSuppressionEnabled;
        public final ForgeConfigSpec.BooleanValue projectileSuppressionEnabled;
        public final ForgeConfigSpec.DoubleValue lowSuppressionMultiplier;
        public final ForgeConfigSpec.DoubleValue suppressionGainMultiplier;
        public final ForgeConfigSpec.DoubleValue adrenalineReliefMultiplier;
        public final ForgeConfigSpec.DoubleValue encounterSightRange;
        public final ForgeConfigSpec.DoubleValue encounterThreatRange;
        public final ForgeConfigSpec.IntValue encounterRecentAttackerTicks;
        public final ForgeConfigSpec.BooleanValue adrenalineFatigueEnabled;
        public final ForgeConfigSpec.IntValue adrenalineFatigueThresholdSeconds;
        public final ForgeConfigSpec.DoubleValue adrenalineFatigueDurationRatio;
        public final ForgeConfigSpec.DoubleValue encounterBaseIntensity;
        public final ForgeConfigSpec.IntValue adrenalineMaxLevel;
        public final ForgeConfigSpec.DoubleValue adrenalineAttackGainMultiplier;
        public final ForgeConfigSpec.IntValue adrenalineAttackCooldownTicks;
        public final ForgeConfigSpec.IntValue adrenalineAttackHoldTicks;
        public final ForgeConfigSpec.BooleanValue rescueWakeUpEnabled;
        public final ForgeConfigSpec.DoubleValue rescueWakeUpDelaySeconds;
        public final ForgeConfigSpec.DoubleValue naturalRegenLimitRatio;
        public final ForgeConfigSpec.DoubleValue naturalRegenCriticalPriorityRatio;
        public final ForgeConfigSpec.DoubleValue morphineActivationDelaySeconds;
        public final ForgeConfigSpec.DoubleValue painkillerActivationDelaySeconds;
        public final ForgeConfigSpec.IntValue morphineUseDuration;
        public final ForgeConfigSpec.IntValue painkillersUseDuration;
        public final ForgeConfigSpec.IntValue adrenalineUseDuration;
        public final ForgeConfigSpec.IntValue morphineInjectorUseDuration;
        public final ForgeConfigSpec.BooleanValue criticalCrawlEnabled;
        public final ForgeConfigSpec.BooleanValue addictionEnabled;
        public final ForgeConfigSpec.DoubleValue morphineAddictionGain;
        public final ForgeConfigSpec.DoubleValue morphineInjectorAddictionGain;
        public final ForgeConfigSpec.IntValue bandageCraftYield;
        public final ForgeConfigSpec.IntValue plasterCraftYield;
        public final ForgeConfigSpec.IntValue painkillersCraftYield;
        public final ForgeConfigSpec.IntValue morphineCraftYield;
        public final ForgeConfigSpec.IntValue morphineInjectorCraftUses;
        public final ForgeConfigSpec.IntValue adrenalineInjectorCraftUses;
        public final ForgeConfigSpec.IntValue defibrillatorCraftUses;
        public final ForgeConfigSpec.ConfigValue<List<? extends String>> suppressionEntityBlacklist;
        public final ForgeConfigSpec.BooleanValue commandTipsEnabled;
        public final ForgeConfigSpec.EnumValue<FirstAid.KnockdownMode> knockdownMode;
        public final ForgeConfigSpec.DoubleValue knockdownOverflowCoefficient;

        public final ForgeConfigSpec.IntValue enchantmentMultiplier;
        public final ForgeConfigSpec.ConfigValue<List<? extends String>> enchMulOverrideResourceLocations;
        public final ForgeConfigSpec.ConfigValue<List<? extends Integer>> enchMulOverrideMultiplier;


        private static ForgeConfigSpec.IntValue healthEntry(ForgeConfigSpec.Builder builder, String name, int defaultVal) {
            String noSpaceName = name.replace(' ', '_');
            return builder.comment("Max health of the " + name).translation("firstaid.config.maxhealth." + noSpaceName.toLowerCase(Locale.ENGLISH)).defineInRange("maxHealth" + noSpaceName, defaultVal, 2, 12);
        }

        private static ForgeConfigSpec.DoubleValue multiplierEntry(ForgeConfigSpec.Builder builder, String name, double defaultVal) {
            return builder.comment("The multiplier for local armor for every armor of slot " + name).translation("firstaid.config.multiplier." + name.toLowerCase(Locale.ROOT)).defineInRange("multiplier" + name, defaultVal, 0D, 16D);
        }

        private static ForgeConfigSpec.DoubleValue offsetEntry(ForgeConfigSpec.Builder builder, String name, double defaultVal) {
            return builder.comment("The static offset applied to any armor piece with a value greater than zero of slot " + name).translation("firstaid.config.offset." + name.toLowerCase(Locale.ROOT)).defineInRange("offset" + name, defaultVal, 0D, 4D);
        }

        public static class IEEntry {

            public final ForgeConfigSpec.IntValue totalHeals;
            public final ForgeConfigSpec.IntValue secondsPerHeal;
            public final ForgeConfigSpec.IntValue applyTime;

            IEEntry(ForgeConfigSpec.Builder builder, String name, int initialTotalHeals, int initialSecondsPerHeal, int initialApplyTime) {
                builder.push(name);
                totalHeals = builder
                        .comment("The total heals this item does when applied. 1 heal = half a heart")
                        .translation("firstaid.config.totalheals")
                        .defineInRange("totalsHeals", initialTotalHeals, 1, Byte.MAX_VALUE);
                secondsPerHeal = builder
                        .comment("The time it takes for a single heal to trigger. Total time this item is active = this * totalHeals")
                        .translation("firstaid.config.secondsperheal")
                        .defineInRange("secondsPerHeal", initialSecondsPerHeal, 1, Short.MAX_VALUE);
                applyTime = builder
                        .comment("The time it takes in the GUI to apply the item in milliseconds")
                        .translation("firstaid.config.applytime")
                        .defineInRange("applyTime", initialApplyTime, 0, 16000);
                builder.pop();
            }
        }
    }

    public static class General {

        public General(ForgeConfigSpec.Builder builder) {
            builder.comment("Generic configuration settings");
            builder.push("misc");
            debug = builder
                    .comment("Enabled additional debug logs - May slow down the game and will increase log file size",
                            "Only enable for special purposes")
                    .translation("firstaid.config.debug")
                    .define("debug", false);
            builder.pop();
        }

        public final ForgeConfigSpec.BooleanValue debug;
    }

    public static class Client {

        public enum OverlayMode {
            OFF, NUMBERS, HEARTS, PLAYER_MODEL, PLAYER_MODEL_4_COLORS;

            public boolean isPlayerModel() {
                return this == PLAYER_MODEL || this == PLAYER_MODEL_4_COLORS;
            }
        }

        public enum Position {
            TOP_LEFT, TOP_RIGHT, BOTTOM_RIGHT, BOTTOM_LEFT
        }

        public enum TooltipMode {
            REPLACE, APPEND, NONE
        }

        public enum VanillaHealthbarMode {
            NORMAL, HIGHLIGHT_CRITICAL_PATH, HIDE
        }

        public final ForgeConfigSpec.EnumValue<VanillaHealthbarMode> vanillaHealthBarMode;
        public final ForgeConfigSpec.EnumValue<OverlayMode> overlayMode;
        public final ForgeConfigSpec.EnumValue<Position> pos;
        public final ForgeConfigSpec.EnumValue<TooltipMode> armorTooltipMode;
        public final ForgeConfigSpec.IntValue xOffset;
        public final ForgeConfigSpec.IntValue yOffset;
        public final ForgeConfigSpec.IntValue alpha;
        public final ForgeConfigSpec.BooleanValue enableSounds;
        public final ForgeConfigSpec.BooleanValue tinnitusEnabled;
        public final ForgeConfigSpec.IntValue tinnitusDurationPercent;
        public final ForgeConfigSpec.BooleanValue enableEasterEggs;
        public final ForgeConfigSpec.IntValue visibleDurationTicks;
        public final ForgeConfigSpec.BooleanValue flash;
        public final ForgeConfigSpec.BooleanValue hidePlayerModelIndicators;

        public Client(ForgeConfigSpec.Builder builder) {
            builder.comment("Client only configuration settings").push("Overlay");
            vanillaHealthBarMode = builder
                    .comment("How to show the vanilla hearts bar. Also available in game: /firstaid hud healthbar",
                            "NORMAL shows the vanilla hearts, calculated as set by vanillaHealthCalculation (server config)",
                            "HIGHLIGHT_CRITICAL_PATH shows the vanilla hearts and draws the health of the most damaged critical part (head or body by default) with hardcore-styled hearts",
                            "HIDE hides the hearts and only shows absorption hearts")
                    .translation("firstaid.config.vanillahealthbarmode")
                    .defineEnum("vanillaHealthBarMode", VanillaHealthbarMode.HIDE);

            overlayMode = builder
                    .comment("The design to use to visualize the health")
                    .defineEnum("overlayMode", OverlayMode.PLAYER_MODEL);

            pos = builder
                    .comment("The relative point of the overlay")
                    .translation("firstaid.config.position")
                    .defineEnum("overlayPosition", Position.TOP_LEFT);

            armorTooltipMode = builder
                    .comment("Determines how first aid should display armor on item tooltips.", "REPLACE replaces the vanilla description with the one fitting first aid\nAPPEND will add the first aid values at the bottom", "NONE will show the old vanilla values. Be advised this is purly visual, interally, the first aid value will always be used")
                    .defineEnum("armorTooltipMode", TooltipMode.REPLACE);

            xOffset = builder
                    .comment("The offset on the x axis")
                    .translation("firstaid.config.xoffset")
                    .defineInRange("xOffset", 0, Short.MIN_VALUE, Short.MAX_VALUE);

            yOffset = builder
                    .comment("The offset on the y axis")
                    .translation("firstaid.config.yoffset")
                    .defineInRange("yOffset", 1, Short.MIN_VALUE, Short.MAX_VALUE);

            alpha = builder
                    .comment("Determines the transparency of the overlay. 200 = Maximum transparency, 0 = Fully opaque")
                    .translation("firstaid.config.alpha")
                    .defineInRange("alpha", 50, 0 ,200);

            this.visibleDurationTicks = builder
                    .translation("firstaid.config.visibledurationticks")
                    .comment("Specifies how many ticks (20 ticks = 1 second) the overlay should be visible after health changed (healing/damaging)",
                            "If set to -1, the HUD is always visible")
                    .defineInRange("visibleDurationTicks", -1, -1, 600);

            this.flash = builder
                    .translation("firstaid.config.flash")
                    .comment("If set to true, the overlay will flash for a short moment if the health changed. Only affects PLAYER_MODEL overlay")
                    .define("flash", true);

            this.hidePlayerModelIndicators = builder
                    .comment("If true, hides status indicator lines under the player-model HUD. Default true.")
                    .define("hidePlayerModelIndicators", true);
            builder.pop();


            builder.push("Misc");
            tinnitusEnabled = builder
                    .comment("Enable tinnitus sounds from injuries and morphine. Suppression never triggers tinnitus.")
                    .translation("firstaid.config.tinnitusenabled")
                    .define("tinnitusEnabled", true);
            tinnitusDurationPercent = builder
                    .comment("Tinnitus duration as a percentage of the original clip (1-400). Values above 100 loop the clip.")
                    .translation("firstaid.config.tinnitusdurationpercent")
                    .defineInRange("tinnitusDurationPercent", 75, 1, 400);
            enableSounds = builder
                    .comment("Set to true to enable the debuff sounds. Only matters when debuffs are enabled")
                    .translation("firstaid.config.enablesoundsystem")
                    .define("enableSoundSystem", true);
            enableEasterEggs = builder
                    .comment("Disables the funny easter eggs on certain events if false")
                    .define("enableEasterEggs", true);
            builder.pop();
        }
    }

//    @Config.Comment("If true, all usages of setHealth from other mods will be captured. Should not cause any problems, but allow mods like scaling health bandages to apply")
//    @Config.LangKey("firstaid.config.sethealth")
//    @ExtraConfig.Advanced
    public static final boolean watchSetHealth = true; //If we need this at all, this is server as well
}
