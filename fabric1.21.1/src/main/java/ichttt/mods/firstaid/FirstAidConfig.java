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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

public final class FirstAidConfig {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_DIR = FabricLoader.getInstance().getConfigDir().resolve("firstaid");
    private static final int LEGACY_BANDAGE_APPLY_TIME = 2500;
    private static final int BANDAGE_APPLY_TIME = 3000;

    public static final Server SERVER = new Server();
    public static final General GENERAL = new General();
    public static final Client CLIENT = new Client();

    private FirstAidConfig() {
    }

    /** Last contents seen per config file, so edits made outside the game can be reloaded. */
    private static final Map<String, String> KNOWN_FILE_CONTENTS = new ConcurrentHashMap<>();

    /** Reloads firstaid-client.json if it was changed outside the game. Client thread only. */
    public static boolean reloadClientIfChanged() {
        return reloadIfChanged(CLIENT, "firstaid-client.json");
    }

    /** Reloads firstaid-server.json and firstaid-general.json if they were changed outside the game. Server thread only. */
    public static boolean reloadServerIfChanged() {
        boolean server = reloadIfChanged(SERVER, "firstaid-server.json");
        boolean general = reloadIfChanged(GENERAL, "firstaid-general.json");
        if (server) {
            migrateLegacyBandageApplyTime();
            applyCommandSettings();
        }
        return server || general;
    }

    private static boolean reloadIfChanged(FirstAidConfig.ConfigSection section, String fileName) {
        Path file = CONFIG_DIR.resolve(fileName);
        if (!Files.exists(file)) {
            return false;
        }
        String text;
        try {
            text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8); // malformed bytes become U+FFFD instead of failing every check
        } catch (IOException e) {
            FirstAid.LOGGER.warn("Failed checking config {}: {}", file, e.getMessage());
            return false;
        }
        // Compare contents, not modification times: two writes within one timestamp tick (about 15 ms on NTFS,
        // 2 s on FAT drives) share a time, so an edit right after a save would be missed.
        String known = KNOWN_FILE_CONTENTS.put(fileName, text);
        if (known == null || known.equals(text)) {
            return false;
        }
        JsonObject data;
        try {
            JsonElement element = JsonParser.parseString(text);
            if (element == null || !element.isJsonObject()) {
                throw new JsonParseException("not a JSON object");
            }
            data = element.getAsJsonObject();
        } catch (JsonParseException e) {
            // Probably saved halfway by an editor; keep the current values until the next valid save.
            FirstAid.LOGGER.warn("Ignoring edited config {} until it is valid JSON again: {}", file, e.getMessage());
            return false;
        }
        JsonObject before = section.write();
        section.read(data);
        boolean changed = !before.equals(section.write());
        if (changed) {
            FirstAid.LOGGER.info("Reloaded {} after it was edited", fileName);
        }
        return changed;
    }

    public static void loadServer() {
        loadSection(SERVER, "firstaid-server.json");
    }

    public static void loadGeneral() {
        loadSection(GENERAL, "firstaid-general.json");
    }

    public static void saveClient() {
        writeJson(CONFIG_DIR.resolve("firstaid-client.json"), CLIENT.write());
    }

    public static void loadClient() {
        loadSection(CLIENT, "firstaid-client.json");
    }

    public static JsonObject serializeServerBundle() {
        JsonObject root = new JsonObject();
        root.add("server", SERVER.write());
        root.add("general", GENERAL.write());
        return root;
    }

    public static void applyServerBundle(JsonObject bundle) {
        if (bundle == null) {
            return;
        }
        JsonObject server = bundle.has("server") && bundle.get("server").isJsonObject()
                ? bundle.getAsJsonObject("server")
                : new JsonObject();
        JsonObject general = bundle.has("general") && bundle.get("general").isJsonObject()
                ? bundle.getAsJsonObject("general")
                : new JsonObject();
        SERVER.read(server);
        GENERAL.read(general);
        applyCommandSettings();
    }

    public static void applyCommandSettings() {
        FirstAid.dynamicPainEnabled = SERVER.dynamicPainEnabled.get();
        FirstAid.mildPainLevel = SERVER.mildPainLevel.get();
        FirstAid.lowSuppressionEnabled = SERVER.lowSuppressionEnabled.get();
        FirstAid.projectileSuppressionEnabled = SERVER.projectileSuppressionEnabled.get();
        FirstAid.lowSuppressionMultiplier = SERVER.lowSuppressionMultiplier.get().floatValue();
        FirstAid.suppressionGainMultiplier = SERVER.suppressionGainMultiplier.get().floatValue();
        FirstAid.adrenalineReliefMultiplier = SERVER.adrenalineReliefMultiplier.get().floatValue();
        FirstAid.enablePainVignette = SERVER.enablePainVignette.get();
        FirstAid.enablePainBlur = SERVER.enablePainBlur.get();

        FirstAid.enablePainFovCompression = SERVER.enablePainFovCompression.get();
        FirstAid.enablePainAudioEffects = SERVER.enablePainAudioEffects.get();
        FirstAid.rescueWakeUpEnabled = SERVER.rescueWakeUpEnabled.get();
        FirstAid.rescueWakeUpDelaySeconds = SERVER.rescueWakeUpDelaySeconds.get();
        FirstAid.naturalRegenMode = SERVER.naturalRegenMode.get();
        FirstAid.naturalRegenStrategy = SERVER.naturalRegenStrategy.get();
        FirstAid.naturalRegenLimitRatio = SERVER.naturalRegenLimitRatio.get().floatValue();
        FirstAid.naturalRegenCriticalPriorityRatio = SERVER.naturalRegenCriticalPriorityRatio.get().floatValue();
        FirstAid.useFriendlyRandomDistribution = SERVER.useFriendlyRandomDistribution.get();
        FirstAid.friendlyRandomDistributionChance = SERVER.friendlyRandomDistributionChance.get().floatValue();
        FirstAid.medicineEffectMode = SERVER.medicineEffectMode.get();
        FirstAid.medicineTimingMultiplier = SERVER.medicineTimingMultiplier.get().floatValue();
        FirstAid.morphineActivationDelaySeconds = SERVER.morphineActivationDelaySeconds.get();
        FirstAid.painkillerActivationDelaySeconds = SERVER.painkillerActivationDelaySeconds.get();
        FirstAid.injuryDebuffMode = SERVER.injuryDebuffMode.get();
        FirstAid.knockdownMode = SERVER.knockdownMode.get();
        FirstAid.knockdownOverflowCoefficient = SERVER.knockdownOverflowCoefficient.get();
        FirstAid.lowInjuryDebuffDamageScale = SERVER.lowInjuryDebuffDamageScale.get().floatValue();
        FirstAid.lowInjuryDebuffAmplifierScale = SERVER.lowInjuryDebuffAmplifierScale.get().floatValue();
        FirstAid.lowInjuryDebuffDurationScale = SERVER.lowInjuryDebuffDurationScale.get().floatValue();
        FirstAid.injuryDebuffOverrides.clear();
        FirstAid.injuryDebuffOverrides.putAll(SERVER.injuryDebuffOverrides.get());
        FirstAid.setSuppressionEntityBlacklist(SERVER.suppressionEntityBlacklist.get());
    }

    public static ConfigValue<Integer> getPartMaxHealth(EnumPlayerPart part) {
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
        JsonObject previous = SERVER.write();
        SERVER.read(new JsonObject());
        if (!saveServer()) {
            SERVER.read(previous);
            throw new IllegalStateException("Failed saving First Aid defaults");
        }
        applyCommandSettings();
    }

    public static void persistCommandSettings() {
        SERVER.dynamicPainEnabled.set(FirstAid.dynamicPainEnabled);
        SERVER.mildPainLevel.set(FirstAid.mildPainLevel);
        SERVER.lowSuppressionEnabled.set(FirstAid.lowSuppressionEnabled);
        SERVER.projectileSuppressionEnabled.set(FirstAid.projectileSuppressionEnabled);
        SERVER.lowSuppressionMultiplier.set((double) FirstAid.lowSuppressionMultiplier);
        SERVER.suppressionGainMultiplier.set((double) FirstAid.suppressionGainMultiplier);
        SERVER.adrenalineReliefMultiplier.set((double) FirstAid.adrenalineReliefMultiplier);
        SERVER.enablePainVignette.set(FirstAid.enablePainVignette);
        SERVER.enablePainBlur.set(FirstAid.enablePainBlur);
        SERVER.enablePainFovCompression.set(FirstAid.enablePainFovCompression);
        SERVER.enablePainAudioEffects.set(FirstAid.enablePainAudioEffects);
        SERVER.rescueWakeUpEnabled.set(FirstAid.rescueWakeUpEnabled);
        SERVER.rescueWakeUpDelaySeconds.set(FirstAid.rescueWakeUpDelaySeconds);
        SERVER.naturalRegenMode.set(FirstAid.naturalRegenMode);
        SERVER.naturalRegenStrategy.set(FirstAid.naturalRegenStrategy);
        SERVER.naturalRegenLimitRatio.set((double) FirstAid.naturalRegenLimitRatio);
        SERVER.naturalRegenCriticalPriorityRatio.set((double) FirstAid.naturalRegenCriticalPriorityRatio);
        SERVER.allowNaturalRegeneration.set(FirstAid.naturalRegenMode != FirstAid.NaturalRegenMode.OFF);
        SERVER.useFriendlyRandomDistribution.set(FirstAid.useFriendlyRandomDistribution);
        SERVER.friendlyRandomDistributionChance.set((double) FirstAid.clampFriendlyRandomDistributionChance(FirstAid.friendlyRandomDistributionChance));
        SERVER.medicineEffectMode.set(FirstAid.medicineEffectMode);
        SERVER.medicineTimingMultiplier.set((double) FirstAid.medicineTimingMultiplier);
        SERVER.morphineActivationDelaySeconds.set(FirstAid.morphineActivationDelaySeconds);
        SERVER.painkillerActivationDelaySeconds.set(FirstAid.painkillerActivationDelaySeconds);
        SERVER.injuryDebuffMode.set(FirstAid.injuryDebuffMode);
        SERVER.knockdownMode.set(FirstAid.knockdownMode);
        SERVER.knockdownOverflowCoefficient.set(FirstAid.knockdownOverflowCoefficient);
        SERVER.lowInjuryDebuffDamageScale.set((double) FirstAid.lowInjuryDebuffDamageScale);
        SERVER.lowInjuryDebuffAmplifierScale.set((double) FirstAid.lowInjuryDebuffAmplifierScale);
        SERVER.lowInjuryDebuffDurationScale.set((double) FirstAid.lowInjuryDebuffDurationScale);
        SERVER.injuryDebuffOverrides.set(new LinkedHashMap<>(FirstAid.injuryDebuffOverrides));
        SERVER.suppressionEntityBlacklist.set(new ArrayList<>(FirstAid.suppressionEntityBlacklist));
        saveServer();
    }

    private static void loadSection(ConfigSection section, String fileName) {
        Objects.requireNonNull(section);
        Path file = CONFIG_DIR.resolve(fileName);
        JsonObject data = readJson(file);
        section.read(data);
        if (section == SERVER) {
            migrateLegacyBandageApplyTime();
        }
        writeJson(file, section.write());
    }

    private static void migrateLegacyBandageApplyTime() {
        if (SERVER.bandage.applyTime.get() == LEGACY_BANDAGE_APPLY_TIME) {
            SERVER.bandage.applyTime.set(BANDAGE_APPLY_TIME);
        }
    }

    private static JsonObject readJson(Path file) {
        try {
            if (!Files.exists(file)) {
                return new JsonObject();
            }
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            if (raw.isBlank()) {
                return new JsonObject();
            }
            JsonElement element = com.google.gson.JsonParser.parseString(raw);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
        } catch (IOException | JsonParseException e) {
            FirstAid.LOGGER.warn("Failed reading config {}: {}", file, e.getMessage());
            return new JsonObject();
        }
    }

    private static boolean writeJson(Path file, JsonObject data) {
        try {
            Files.createDirectories(CONFIG_DIR);
            String text = GSON.toJson(data);
            Files.writeString(file, text, StandardCharsets.UTF_8);
            KNOWN_FILE_CONTENTS.put(file.getFileName().toString(), text);
            return true;
        } catch (IOException e) {
            FirstAid.LOGGER.warn("Failed writing config {}: {}", file, e.getMessage());
            return false;
        }
    }

    private static boolean saveServer() {
        return writeJson(CONFIG_DIR.resolve("firstaid-server.json"), SERVER.write());
    }

    public static final class Server extends ConfigSection {

        public enum VanillaHealthCalculationMode {
            AVERAGE_ALL, AVERAGE_CRITICAL, MIN_CRITICAL, CRITICAL_50_PERCENT_OTHER_50_PERCENT
        }

        public enum ArmorEnchantmentMode {
            GLOBAL_ENCHANTMENTS, LOCAL_ENCHANTMENTS
        }

        public final ConfigValue<Integer> maxHealthHead;
        public final ConfigValue<Boolean> causeDeathHead;
        public final ConfigValue<Integer> maxHealthLeftArm;
        public final ConfigValue<Integer> maxHealthLeftLeg;
        public final ConfigValue<Integer> maxHealthLeftFoot;
        public final ConfigValue<Integer> maxHealthBody;
        public final ConfigValue<Boolean> causeDeathBody;
        public final ConfigValue<Integer> maxHealthRightArm;
        public final ConfigValue<Integer> maxHealthRightLeg;
        public final ConfigValue<Integer> maxHealthRightFoot;

        public final ConfigValue<Double> headArmorMultiplier;
        public final ConfigValue<Double> chestArmorMultiplier;
        public final ConfigValue<Double> legsArmorMultiplier;
        public final ConfigValue<Double> feetArmorMultiplier;

        public final ConfigValue<Double> headArmorOffset;
        public final ConfigValue<Double> chestArmorOffset;
        public final ConfigValue<Double> legsArmorOffset;
        public final ConfigValue<Double> feetArmorOffset;

        public final ConfigValue<Double> headThoughnessMultiplier;
        public final ConfigValue<Double> chestThoughnessMultiplier;
        public final ConfigValue<Double> legsThoughnessMultiplier;
        public final ConfigValue<Double> feetThoughnessMultiplier;

        public final ConfigValue<Double> headThoughnessOffset;
        public final ConfigValue<Double> chestThoughnessOffset;
        public final ConfigValue<Double> legsThoughnessOffset;
        public final ConfigValue<Double> feetThoughnessOffset;

        public final IEEntry bandage;
        public final IEEntry plaster;

        public final ConfigValue<Boolean> allowNaturalRegeneration;
        public final ConfigValue<Boolean> allowOtherHealingItems;
        public final ConfigValue<Double> sleepHealPercentage;
        public final ConfigValue<Double> otherRegenMultiplier;
        public final ConfigValue<Double> naturalRegenMultiplier;
        public final ConfigValue<FirstAid.NaturalRegenMode> naturalRegenMode;
        public final ConfigValue<FirstAid.NaturalRegenStrategy> naturalRegenStrategy;
        public final ConfigValue<Integer> resistanceReductionPercentPerLevel;

        public final ConfigValue<Boolean> scaleMaxHealth;
        public final ConfigValue<Boolean> capMaxHealth;
        public final ConfigValue<VanillaHealthCalculationMode> vanillaHealthCalculation;
        public final ConfigValue<Boolean> useFriendlyRandomDistribution;
        public final ConfigValue<Double> friendlyRandomDistributionChance;
        public final ConfigValue<ArmorEnchantmentMode> armorEnchantmentMode;

        public final ConfigValue<Integer> enchantmentMultiplier;
        public final ConfigValue<List<String>> enchMulOverrideIdentifiers;
        public final ConfigValue<List<Integer>> enchMulOverrideMultiplier;
        public final ConfigValue<Boolean> dynamicPainEnabled;
        public final ConfigValue<Integer> mildPainLevel;
        public final ConfigValue<Boolean> lowSuppressionEnabled;
        public final ConfigValue<Boolean> projectileSuppressionEnabled;
        public final ConfigValue<Double> lowSuppressionMultiplier;
        public final ConfigValue<Double> suppressionGainMultiplier;
        public final ConfigValue<Double> adrenalineReliefMultiplier;
        public final ConfigValue<Double> encounterSightRange;
        public final ConfigValue<Double> encounterThreatRange;
        public final ConfigValue<Integer> encounterRecentAttackerTicks;
        public final ConfigValue<Boolean> adrenalineFatigueEnabled;
        public final ConfigValue<Integer> adrenalineFatigueThresholdSeconds;
        public final ConfigValue<Double> adrenalineFatigueDurationRatio;
        public final ConfigValue<Double> encounterBaseIntensity;
        public final ConfigValue<Integer> adrenalineMaxLevel;
        public final ConfigValue<Double> adrenalineAttackGainMultiplier;
        public final ConfigValue<Integer> adrenalineAttackCooldownTicks;
        public final ConfigValue<Integer> adrenalineAttackHoldTicks;
        public final ConfigValue<Boolean> enablePainVignette;
        public final ConfigValue<Boolean> enablePainBlur;
        public final ConfigValue<Boolean> enablePainFovCompression;
        public final ConfigValue<Boolean> enablePainAudioEffects;
        public final ConfigValue<Boolean> rescueWakeUpEnabled;
        public final ConfigValue<Double> rescueWakeUpDelaySeconds;
        public final ConfigValue<Double> naturalRegenLimitRatio;
        public final ConfigValue<Double> naturalRegenCriticalPriorityRatio;
        public final ConfigValue<FirstAid.MedicineEffectMode> medicineEffectMode;
        public final ConfigValue<Double> medicineTimingMultiplier;
        public final ConfigValue<Double> morphineActivationDelaySeconds;
        public final ConfigValue<Double> painkillerActivationDelaySeconds;
        public final ConfigValue<Integer> morphineUseDuration;
        public final ConfigValue<Integer> painkillersUseDuration;
        public final ConfigValue<Integer> adrenalineUseDuration;
        public final ConfigValue<Integer> morphineInjectorUseDuration;
        public final ConfigValue<Boolean> criticalCrawlEnabled;
        public final ConfigValue<Boolean> addictionEnabled;
        public final FirstAidConfig.ConfigValue<Double> morphineAddictionGain;
        public final FirstAidConfig.ConfigValue<Double> morphineInjectorAddictionGain;
        public final FirstAidConfig.ConfigValue<Integer> bandageCraftYield;
        public final FirstAidConfig.ConfigValue<Integer> plasterCraftYield;
        public final FirstAidConfig.ConfigValue<Integer> painkillersCraftYield;
        public final FirstAidConfig.ConfigValue<Integer> morphineCraftYield;
        public final FirstAidConfig.ConfigValue<Integer> morphineInjectorCraftUses;
        public final FirstAidConfig.ConfigValue<Integer> adrenalineInjectorCraftUses;
        public final FirstAidConfig.ConfigValue<Integer> defibrillatorCraftUses;
        public final ConfigValue<FirstAid.InjuryDebuffMode> injuryDebuffMode;
        public final ConfigValue<Double> lowInjuryDebuffDamageScale;
        public final ConfigValue<Double> lowInjuryDebuffAmplifierScale;
        public final ConfigValue<Double> lowInjuryDebuffDurationScale;
        public final ConfigValue<Map<ResourceLocation, FirstAid.InjuryDebuffMode>> injuryDebuffOverrides;
        public final ConfigValue<List<ResourceLocation>> suppressionEntityBlacklist;
        public final ConfigValue<Boolean> commandTipsEnabled;
        public final ConfigValue<FirstAid.KnockdownMode> knockdownMode;
        public final ConfigValue<Double> knockdownOverflowCoefficient;

        public Server() {
            maxHealthHead = define(intValueMinOnly("maxHealthHead", 4, 2));
            maxHealthLeftArm = define(intValueMinOnly("maxHealthLeftArm", 4, 2));
            maxHealthLeftLeg = define(intValueMinOnly("maxHealthLeftLeg", 4, 2));
            maxHealthLeftFoot = define(intValueMinOnly("maxHealthLeftFoot", 4, 2));
            maxHealthBody = define(intValueMinOnly("maxHealthBody", 6, 2));
            maxHealthRightArm = define(intValueMinOnly("maxHealthRightArm", 4, 2));
            maxHealthRightLeg = define(intValueMinOnly("maxHealthRightLeg", 4, 2));
            maxHealthRightFoot = define(intValueMinOnly("maxHealthRightFoot", 4, 2));
            causeDeathHead = define(boolValue("causeDeathHead", true));
            causeDeathBody = define(boolValue("causeDeathBody", true));

            headArmorMultiplier = define(doubleValue("headArmorMultiplier", 6D, 0D, 16D));
            chestArmorMultiplier = define(doubleValue("chestArmorMultiplier", 2.5D, 0D, 16D));
            legsArmorMultiplier = define(doubleValue("legsArmorMultiplier", 3D, 0D, 16D));
            feetArmorMultiplier = define(doubleValue("feetArmorMultiplier", 6D, 0D, 16D));

            headArmorOffset = define(doubleValue("headArmorOffset", 1D, 0D, 4D));
            chestArmorOffset = define(doubleValue("chestArmorOffset", 0D, 0D, 4D));
            legsArmorOffset = define(doubleValue("legsArmorOffset", 0D, 0D, 4D));
            feetArmorOffset = define(doubleValue("feetArmorOffset", 0D, 0D, 4D));

            headThoughnessMultiplier = define(doubleValue("headThoughnessMultiplier", 4D, 0D, 16D));
            chestThoughnessMultiplier = define(doubleValue("chestThoughnessMultiplier", 3D, 0D, 16D));
            legsThoughnessMultiplier = define(doubleValue("legsThoughnessMultiplier", 3D, 0D, 16D));
            feetThoughnessMultiplier = define(doubleValue("feetThoughnessMultiplier", 3.5D, 0D, 16D));

            headThoughnessOffset = define(doubleValue("headThoughnessOffset", 0D, 0D, 4D));
            chestThoughnessOffset = define(doubleValue("chestThoughnessOffset", 0D, 0D, 4D));
            legsThoughnessOffset = define(doubleValue("legsThoughnessOffset", 0D, 0D, 4D));
            feetThoughnessOffset = define(doubleValue("feetThoughnessOffset", 0D, 0D, 4D));

            bandage = new IEEntry(this, "bandage", 4, 18, 3000);
            plaster = new IEEntry(this, "plaster", 2, 22, 3000);

            allowNaturalRegeneration = define(boolValue("allowNaturalRegeneration", false));
            allowOtherHealingItems = define(boolValue("allowOtherHealingItems", true));
            sleepHealPercentage = define(doubleValue("sleepHealPercentage", 0.07D, 0D, 1D));
            otherRegenMultiplier = define(doubleValue("otherRegenMultiplier", 0.75D, 0D, 20D));
            naturalRegenMultiplier = define(doubleValue("naturalRegenMultiplier", 0.5D, 0D, 20D));
            naturalRegenMode = define(enumValue("naturalRegenMode", FirstAid.NaturalRegenMode.LIMITED, FirstAid.NaturalRegenMode.class));
            naturalRegenStrategy = define(enumValue("naturalRegenStrategy", FirstAid.NaturalRegenStrategy.CRITICAL, FirstAid.NaturalRegenStrategy.class));
            resistanceReductionPercentPerLevel = define(intValue("resistanceReductionPercentPerLevel", 20, 1, 40));

            scaleMaxHealth = define(boolValue("scaleMaxHealth", true));
            capMaxHealth = define(boolValue("capMaxHealth", true));
            vanillaHealthCalculation = define(enumValue("vanillaHealthCalculation", VanillaHealthCalculationMode.AVERAGE_ALL, VanillaHealthCalculationMode.class));
            useFriendlyRandomDistribution = define(boolValue("useFriendlyRandomDistribution", true));
            friendlyRandomDistributionChance = define(doubleValue("friendlyRandomDistributionChance", FirstAid.DEFAULT_FRIENDLY_RANDOM_DISTRIBUTION_CHANCE, 0D, 1D));
            armorEnchantmentMode = define(enumValue("armorEnchantmentMode", ArmorEnchantmentMode.LOCAL_ENCHANTMENTS, ArmorEnchantmentMode.class));

            enchantmentMultiplier = define(intValue("enchantmentMultiplier", 4, 0, 4));
            enchMulOverrideIdentifiers = define(stringList("enchantmentOverrideIdentifiers", Collections.singletonList("minecraft:feather_falling"), value -> !value.isBlank()));
            enchMulOverrideMultiplier = define(intList("enchantmentOverrideMultiplier", Collections.singletonList(2), value -> value >= 0 && value <= 4));

            dynamicPainEnabled = define(boolValue("dynamicPainEnabled", true));
            mildPainLevel = define(intValue("mildPainLevel", 1, 1, 5));
            lowSuppressionEnabled = define(boolValue("lowSuppressionEnabled", false));
            projectileSuppressionEnabled = define(boolValue("projectileSuppressionEnabled", true));
            lowSuppressionMultiplier = define(doubleValue("lowSuppressionMultiplier", 0.4D, 0D, 1D));
            suppressionGainMultiplier = define(doubleValue("suppressionGainMultiplier", 0.15D, 0.01D, 1D));
            adrenalineReliefMultiplier = define(doubleValue("adrenalineReliefMultiplier", 1.7D, 0D, 2D));
            encounterSightRange = define(doubleValue("encounterSightRange", 16.0D, 1.0D, 128.0D));
            encounterThreatRange = define(doubleValue("encounterThreatRange", 12.0D, 1.0D, 128.0D));
            encounterRecentAttackerTicks = define(intValue("encounterRecentAttackerTicks", 600, 1, 72000));
            adrenalineFatigueEnabled = define(FirstAidConfig.boolValue("adrenalineFatigueEnabled", true));
            adrenalineFatigueThresholdSeconds = define(FirstAidConfig.intValue("adrenalineFatigueThresholdSeconds", 60, 1, 3600));
            adrenalineFatigueDurationRatio = define(FirstAidConfig.doubleValue("adrenalineFatigueDurationRatio", 0.10, 0.0, 1.0));
            encounterBaseIntensity = define(doubleValue("encounterBaseIntensity", 0.20D, 0.0D, 1.0D));
            adrenalineMaxLevel = define(intValue("adrenalineMaxLevel", 5, 0, 5));
            adrenalineAttackGainMultiplier = define(doubleValue("adrenalineAttackGainMultiplier", 1.0D, 0.0D, 2.0D));
            adrenalineAttackCooldownTicks = define(intValue("adrenalineAttackCooldownTicks", 0, 0, 200));
            adrenalineAttackHoldTicks = define(intValue("adrenalineAttackHoldTicks", 40, 0, 200));
            enablePainVignette = define(boolValue("enablePainVignette", true));
            enablePainBlur = define(boolValue("enablePainBlur", true));
            enablePainFovCompression = define(boolValue("enablePainFovCompression", true));
            enablePainAudioEffects = define(boolValue("enablePainAudioEffects", true));
            rescueWakeUpEnabled = define(boolValue("rescueWakeUpEnabled", true));
            rescueWakeUpDelaySeconds = define(doubleValue("rescueWakeUpDelaySeconds", FirstAid.DEFAULT_RESCUE_WAKE_UP_DELAY_SECONDS, 0D, 3600D));
            naturalRegenLimitRatio = define(doubleValue("naturalRegenLimitRatio", 0.85D, 0D, 1D));
            naturalRegenCriticalPriorityRatio = define(doubleValue("naturalRegenCriticalPriorityRatio", 0.85D, 0D, 1D));
            medicineEffectMode = define(enumValue("medicineEffectMode", FirstAid.MedicineEffectMode.REALISTIC, FirstAid.MedicineEffectMode.class));
            medicineTimingMultiplier = define(doubleValue("medicineTimingMultiplier", 1D, 0.01D, 20D));
            morphineActivationDelaySeconds = define(doubleValue("morphineActivationDelaySeconds", FirstAid.DEFAULT_MORPHINE_ACTIVATION_DELAY_SECONDS, 0D, 3600D));
            painkillerActivationDelaySeconds = define(doubleValue("painkillerActivationDelaySeconds", FirstAid.DEFAULT_PAINKILLER_ACTIVATION_DELAY_SECONDS, 0D, 3600D));
            morphineUseDuration = define(intValue("morphineUseDuration", 40, 1, 72000));
            painkillersUseDuration = define(intValue("painkillersUseDuration", 32, 1, 72000));
            adrenalineUseDuration = define(intValue("adrenalineUseDuration", 40, 1, 72000));
            morphineInjectorUseDuration = define(intValue("morphineInjectorUseDuration", 40, 1, 72000));
            criticalCrawlEnabled = define(boolValue("criticalCrawlEnabled", true));
            addictionEnabled = define(boolValue("addictionEnabled", true));
            morphineAddictionGain = define(FirstAidConfig.doubleValue("morphineAddictionGain", 7.8, 0, 100));
            morphineInjectorAddictionGain = define(FirstAidConfig.doubleValue("morphineInjectorAddictionGain", 20, 0, 100));
            bandageCraftYield = define(FirstAidConfig.intValue("bandageCraftYield", 4, 1, 16));
            plasterCraftYield = define(FirstAidConfig.intValue("plasterCraftYield", 4, 1, 16));
            painkillersCraftYield = define(FirstAidConfig.intValue("painkillersCraftYield", 2, 1, 16));
            morphineCraftYield = define(FirstAidConfig.intValue("morphineCraftYield", 1, 1, 16));
            morphineInjectorCraftUses = define(FirstAidConfig.intValue("morphineInjectorCraftUses", 2, 1, 1000));
            adrenalineInjectorCraftUses = define(FirstAidConfig.intValue("adrenalineInjectorCraftUses", 4, 1, 1000));
            defibrillatorCraftUses = define(FirstAidConfig.intValue("defibrillatorCraftUses", 3, 1, 1000));
            injuryDebuffMode = define(enumValue("injuryDebuffMode", FirstAid.InjuryDebuffMode.NORMAL, FirstAid.InjuryDebuffMode.class));
            lowInjuryDebuffDamageScale = define(doubleValue("lowInjuryDebuffDamageScale", 0.4D, 0D, 1D));
            lowInjuryDebuffAmplifierScale = define(doubleValue("lowInjuryDebuffAmplifierScale", 0.5D, 0D, 1D));
            lowInjuryDebuffDurationScale = define(doubleValue("lowInjuryDebuffDurationScale", 0.5D, 0D, 1D));
            injuryDebuffOverrides = define(injuryDebuffOverridesValue("injuryDebuffOverrides"));
            suppressionEntityBlacklist = define(resourceLocationListValue("suppressionEntityBlacklist", new ArrayList<>(FirstAid.getDefaultSuppressionEntityBlacklist())));
            commandTipsEnabled = define(boolValue("commandTipsEnabled", true));
            // always | chance | never; chance downs with probability exp(-knockdownOverflowCoefficient * overflow / partMaxHealth)
            knockdownMode = define(enumValue("knockdownMode", FirstAid.KnockdownMode.CHANCE, FirstAid.KnockdownMode.class));
            knockdownOverflowCoefficient = define(doubleValue("knockdownOverflowCoefficient", FirstAid.DEFAULT_KNOCKDOWN_OVERFLOW_COEFFICIENT, 0.0D, FirstAid.MAX_KNOCKDOWN_OVERFLOW_COEFFICIENT));
        }

        public static final class IEEntry {
            public final ConfigValue<Integer> totalHeals;
            public final ConfigValue<Integer> secondsPerHeal;
            public final ConfigValue<Integer> applyTime;

            IEEntry(Server owner, String name, int initialTotalHeals, int initialSecondsPerHeal, int initialApplyTime) {
                totalHeals = owner.define(intValue(name + "TotalHeals", initialTotalHeals, 1, Byte.MAX_VALUE));
                secondsPerHeal = owner.define(intValue(name + "SecondsPerHeal", initialSecondsPerHeal, 1, Short.MAX_VALUE));
                applyTime = owner.define(intValue(name + "ApplyTime", initialApplyTime, 0, 16000));
            }
        }
    }

    public static final class General extends ConfigSection {
        public final ConfigValue<Boolean> debug;

        public General() {
            debug = define(boolValue("debug", false));
        }
    }

    public static final class Client extends ConfigSection {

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

        /** Legacy setting: all values hide normal hearts and display only absorption. */
        public final ConfigValue<VanillaHealthbarMode> vanillaHealthBarMode;
        public final ConfigValue<OverlayMode> overlayMode;
        public final ConfigValue<Position> pos;
        public final ConfigValue<TooltipMode> armorTooltipMode;
        public final ConfigValue<Integer> xOffset;
        public final ConfigValue<Integer> yOffset;
        public final ConfigValue<Integer> alpha;
        public final ConfigValue<Boolean> enableSounds;
        public final ConfigValue<Boolean> tinnitusEnabled;
        public final ConfigValue<Integer> tinnitusDurationPercent;
        public final ConfigValue<Boolean> enableEasterEggs;
        public final ConfigValue<Integer> visibleDurationTicks;
        public final ConfigValue<Boolean> flash;
        public final ConfigValue<Boolean> hidePlayerModelIndicators;

        public Client() {
            vanillaHealthBarMode = define(enumValue("vanillaHealthBarMode", VanillaHealthbarMode.HIDE, VanillaHealthbarMode.class));
            overlayMode = define(enumValue("overlayMode", OverlayMode.PLAYER_MODEL, OverlayMode.class));
            pos = define(enumValue("overlayPosition", Position.TOP_LEFT, Position.class));
            armorTooltipMode = define(enumValue("armorTooltipMode", TooltipMode.REPLACE, TooltipMode.class));
            xOffset = define(intValue("xOffset", 0, Short.MIN_VALUE, Short.MAX_VALUE));
            yOffset = define(intValue("yOffset", 1, Short.MIN_VALUE, Short.MAX_VALUE));
            alpha = define(intValue("alpha", 50, 0, 200));
            visibleDurationTicks = define(intValue("visibleDurationTicks", -1, -1, 600));
            flash = define(boolValue("flash", true));
            hidePlayerModelIndicators = define(boolValue("hidePlayerModelIndicators", true));
            enableSounds = define(boolValue("enableSoundSystem", true));
            tinnitusEnabled = define(boolValue("tinnitusEnabled", true));
            tinnitusDurationPercent = define(intValue("tinnitusDurationPercent", 75, 1, 400));
            enableEasterEggs = define(boolValue("enableEasterEggs", true));
        }
    }

    public static final boolean watchSetHealth = true;

    private abstract static class ConfigSection {
        private final Map<String, ConfigValue<?>> values = new LinkedHashMap<>();

        protected final <T> ConfigValue<T> define(ConfigValue<T> value) {
            values.put(value.key, value);
            return value;
        }

        protected void read(JsonObject data) {
            for (ConfigValue<?> value : values.values()) {
                value.load(data);
            }
        }

        protected JsonObject write() {
            JsonObject root = new JsonObject();
            for (ConfigValue<?> value : values.values()) {
                value.write(root);
            }
            return root;
        }
    }

    public static final class ConfigValue<T> {
        private final String key;
        private final T defaultValue;
        private final Function<JsonElement, T> parser;
        private final Function<T, JsonElement> serializer;
        private final Predicate<T> validator;
        private T value;

        private ConfigValue(String key, T defaultValue, Function<JsonElement, T> parser, Function<T, JsonElement> serializer, Predicate<T> validator) {
            this.key = key;
            this.defaultValue = defaultValue;
            this.parser = parser;
            this.serializer = serializer;
            this.validator = validator;
            this.value = defaultValue;
        }

        public T getDefault() {
            return this.defaultValue;
        }

        public T get() {
            return value;
        }

        public void set(T value) {
            this.value = Objects.requireNonNull(value);
        }

        private void load(JsonObject data) {
            if (data == null || !data.has(key)) {
                value = defaultValue;
                return;
            }
            try {
                T parsed = parser.apply(data.get(key));
                if (validator != null && !validator.test(parsed)) {
                    FirstAid.LOGGER.warn("Config value {} out of range, resetting to default", key);
                    value = defaultValue;
                } else {
                    value = parsed;
                }
            } catch (Exception e) {
                FirstAid.LOGGER.warn("Failed parsing config value {}: {}", key, e.getMessage());
                value = defaultValue;
            }
        }

        private void write(JsonObject data) {
            data.add(key, serializer.apply(value));
        }
    }

    private static ConfigValue<Boolean> boolValue(String key, boolean def) {
        return new ConfigValue<>(key, def, JsonElement::getAsBoolean, value -> new com.google.gson.JsonPrimitive(value), null);
    }

    private static ConfigValue<Integer> intValue(String key, int def, int min, int max) {
        return new ConfigValue<>(key, def, JsonElement::getAsInt, value -> new com.google.gson.JsonPrimitive(value), value -> value >= min && value <= max);
    }

    private static ConfigValue<Integer> intValueMinOnly(String key, int def, int min) {
        return new ConfigValue<>(key, def, JsonElement::getAsInt, value -> new com.google.gson.JsonPrimitive(value), value -> value >= min);
    }

    private static ConfigValue<Double> doubleValue(String key, double def, double min, double max) {
        return new ConfigValue<>(key, def, JsonElement::getAsDouble, value -> new com.google.gson.JsonPrimitive(value), value -> value >= min && value <= max);
    }

    private static <T extends Enum<T>> ConfigValue<T> enumValue(String key, T def, Class<T> type) {
        return new ConfigValue<>(key, def, element -> {
            String name = element.getAsString();
            for (T val : type.getEnumConstants()) {
                if (val.name().equalsIgnoreCase(name)) {
                    return val;
                }
            }
            return def;
        }, value -> new com.google.gson.JsonPrimitive(value.name().toLowerCase(Locale.ROOT)), null);
    }

    private static ConfigValue<List<String>> stringList(String key, List<String> def, Predicate<String> validator) {
        return new ConfigValue<>(key, def, element -> {
            if (!element.isJsonArray()) {
                return def;
            }
            List<String> values = new ArrayList<>();
            JsonArray array = element.getAsJsonArray();
            for (JsonElement entry : array) {
                if (!entry.isJsonPrimitive()) {
                    continue;
                }
                String value = entry.getAsString();
                if (validator != null && !validator.test(value)) {
                    continue;
                }
                values.add(value);
            }
            return values.isEmpty() ? def : values;
        }, value -> {
            JsonArray array = new JsonArray();
            for (String entry : value) {
                array.add(entry);
            }
            return array;
        }, null);
    }

    private static ConfigValue<List<Integer>> intList(String key, List<Integer> def, Predicate<Integer> validator) {
        return new ConfigValue<>(key, def, element -> {
            if (!element.isJsonArray()) {
                return def;
            }
            List<Integer> values = new ArrayList<>();
            JsonArray array = element.getAsJsonArray();
            for (JsonElement entry : array) {
                if (!entry.isJsonPrimitive()) {
                    continue;
                }
                try {
                    int value = entry.getAsInt();
                    if (validator != null && !validator.test(value)) {
                        continue;
                    }
                    values.add(value);
                } catch (Exception ignored) {
                }
            }
            return values.isEmpty() ? def : values;
        }, value -> {
            JsonArray array = new JsonArray();
            for (Integer entry : value) {
                array.add(entry);
            }
            return array;
        }, null);
    }

    private static ConfigValue<Map<ResourceLocation, FirstAid.InjuryDebuffMode>> injuryDebuffOverridesValue(String key) {
        return new ConfigValue<>(key, new LinkedHashMap<>(), element -> {
            if (element == null || !element.isJsonObject()) {
                return new LinkedHashMap<>();
            }
            JsonObject object = element.getAsJsonObject();
            Map<ResourceLocation, FirstAid.InjuryDebuffMode> values = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                ResourceLocation id = ResourceLocation.tryParse(entry.getKey());
                if (id == null || !entry.getValue().isJsonPrimitive()) {
                    continue;
                }
                values.put(id, parseInjuryDebuffMode(entry.getValue().getAsString()));
            }
            return values;
        }, value -> {
            JsonObject object = new JsonObject();
            for (Map.Entry<ResourceLocation, FirstAid.InjuryDebuffMode> entry : value.entrySet()) {
                object.addProperty(entry.getKey().toString(), entry.getValue().name().toLowerCase(Locale.ROOT));
            }
            return object;
        }, null);
    }

    private static ConfigValue<List<ResourceLocation>> resourceLocationListValue(String key, List<ResourceLocation> def) {
        return new ConfigValue<>(key, def, element -> {
            if (element == null || !element.isJsonArray()) {
                return def;
            }
            List<ResourceLocation> values = new ArrayList<>();
            JsonArray array = element.getAsJsonArray();
            for (JsonElement entry : array) {
                if (!entry.isJsonPrimitive()) {
                    continue;
                }
                ResourceLocation id = ResourceLocation.tryParse(entry.getAsString());
                if (id == null) {
                    FirstAid.LOGGER.warn("Invalid suppression entity blacklist entry {}", entry.getAsString());
                    continue;
                }
                values.add(id);
            }
            return values;
        }, value -> {
            JsonArray array = new JsonArray();
            for (ResourceLocation entry : value) {
                array.add(entry.toString());
            }
            return array;
        }, null);
    }

    private static FirstAid.InjuryDebuffMode parseInjuryDebuffMode(String raw) {
        if (raw == null) {
            return FirstAid.InjuryDebuffMode.NORMAL;
        }
        for (FirstAid.InjuryDebuffMode mode : FirstAid.InjuryDebuffMode.values()) {
            if (mode.name().equalsIgnoreCase(raw)) {
                return mode;
            }
        }
        return FirstAid.InjuryDebuffMode.NORMAL;
    }
}
