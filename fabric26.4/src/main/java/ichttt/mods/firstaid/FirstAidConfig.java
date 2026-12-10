package ichttt.mods.firstaid;

import ichttt.mods.firstaid.api.enums.EnumPlayerPart;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map.Entry;
import java.util.function.Function;
import java.util.function.Predicate;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.resources.Identifier;

public final class FirstAidConfig {
   private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
   private static final Path CONFIG_DIR = FabricLoader.getInstance().getConfigDir().resolve("firstaid");
   private static final int LEGACY_BANDAGE_APPLY_TIME = 2500;
   private static final int BANDAGE_APPLY_TIME = 3000;
   public static final FirstAidConfig.Server SERVER = new FirstAidConfig.Server();
   public static final FirstAidConfig.General GENERAL = new FirstAidConfig.General();
   public static final FirstAidConfig.Client CLIENT = new FirstAidConfig.Client();
   public static final boolean watchSetHealth = true;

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
      if (bundle != null) {
         JsonObject server = bundle.has("server") && bundle.get("server").isJsonObject() ? bundle.getAsJsonObject("server") : new JsonObject();
         JsonObject general = bundle.has("general") && bundle.get("general").isJsonObject() ? bundle.getAsJsonObject("general") : new JsonObject();
         SERVER.read(server);
         GENERAL.read(general);
         applyCommandSettings();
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
      SERVER.enablePainVignette.set(FirstAid.enablePainVignette);
        SERVER.enablePainBlur.set(FirstAid.enablePainBlur);
      SERVER.enablePainFovCompression.set(FirstAid.enablePainFovCompression);
      SERVER.enablePainAudioEffects.set(FirstAid.enablePainAudioEffects);
      SERVER.lowSuppressionEnabled.set(FirstAid.lowSuppressionEnabled);
      SERVER.projectileSuppressionEnabled.set(FirstAid.projectileSuppressionEnabled);
      SERVER.lowSuppressionMultiplier.set((double)FirstAid.lowSuppressionMultiplier);
      SERVER.suppressionGainMultiplier.set((double) FirstAid.suppressionGainMultiplier);
      SERVER.adrenalineReliefMultiplier.set((double) FirstAid.adrenalineReliefMultiplier);
      SERVER.rescueWakeUpEnabled.set(FirstAid.rescueWakeUpEnabled);
      SERVER.rescueWakeUpDelaySeconds.set(FirstAid.rescueWakeUpDelaySeconds);
      SERVER.naturalRegenMode.set(FirstAid.naturalRegenMode);
      SERVER.naturalRegenStrategy.set(FirstAid.naturalRegenStrategy);
      SERVER.naturalRegenLimitRatio.set((double)FirstAid.naturalRegenLimitRatio);
      SERVER.naturalRegenCriticalPriorityRatio.set((double)FirstAid.naturalRegenCriticalPriorityRatio);
      SERVER.allowNaturalRegeneration.set(FirstAid.naturalRegenMode != FirstAid.NaturalRegenMode.OFF);
      SERVER.useFriendlyRandomDistribution.set(FirstAid.useFriendlyRandomDistribution);
      SERVER.friendlyRandomDistributionChance.set((double)FirstAid.clampFriendlyRandomDistributionChance(FirstAid.friendlyRandomDistributionChance));
      SERVER.medicineEffectMode.set(FirstAid.medicineEffectMode);
      SERVER.medicineTimingMultiplier.set((double)FirstAid.medicineTimingMultiplier);
      SERVER.morphineActivationDelaySeconds.set(FirstAid.morphineActivationDelaySeconds);
      SERVER.painkillerActivationDelaySeconds.set(FirstAid.painkillerActivationDelaySeconds);
      SERVER.injuryDebuffMode.set(FirstAid.injuryDebuffMode);
      SERVER.knockdownMode.set(FirstAid.knockdownMode);
      SERVER.knockdownOverflowCoefficient.set(FirstAid.knockdownOverflowCoefficient);
      SERVER.lowInjuryDebuffDamageScale.set((double)FirstAid.lowInjuryDebuffDamageScale);
      SERVER.lowInjuryDebuffAmplifierScale.set((double)FirstAid.lowInjuryDebuffAmplifierScale);
      SERVER.lowInjuryDebuffDurationScale.set((double)FirstAid.lowInjuryDebuffDurationScale);
      SERVER.injuryDebuffOverrides.set(new LinkedHashMap<>(FirstAid.injuryDebuffOverrides));
      SERVER.suppressionEntityBlacklist.set(new ArrayList<>(FirstAid.suppressionEntityBlacklist));
      saveServer();
   }

   private static void loadSection(FirstAidConfig.ConfigSection section, String fileName) {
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
         } else {
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            if (raw.isBlank()) {
               return new JsonObject();
            } else {
               JsonElement element = JsonParser.parseString(raw);
               return element != null && element.isJsonObject() ? element.getAsJsonObject() : new JsonObject();
            }
         }
      } catch (JsonParseException | IOException var3) {
         FirstAid.LOGGER.warn("Failed reading config {}: {}", file, var3.getMessage());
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
      } catch (IOException var3) {
         FirstAid.LOGGER.warn("Failed writing config {}: {}", file, var3.getMessage());
         return false;
      }
   }

   private static boolean saveServer() {
      return writeJson(CONFIG_DIR.resolve("firstaid-server.json"), SERVER.write());
   }

   private static FirstAidConfig.ConfigValue<Boolean> boolValue(String key, boolean def) {
      return new FirstAidConfig.ConfigValue<>(key, def, JsonElement::getAsBoolean, value -> new JsonPrimitive(value), null);
   }

   private static FirstAidConfig.ConfigValue<Integer> intValue(String key, int def, int min, int max) {
      return new FirstAidConfig.ConfigValue<>(key, def, JsonElement::getAsInt, value -> new JsonPrimitive(value), value -> value >= min && value <= max);
   }

   private static FirstAidConfig.ConfigValue<Integer> intValueMinOnly(String key, int def, int min) {
      return new FirstAidConfig.ConfigValue<>(key, def, JsonElement::getAsInt, value -> new JsonPrimitive(value), value -> value >= min);
   }

   private static FirstAidConfig.ConfigValue<Double> doubleValue(String key, double def, double min, double max) {
      return new FirstAidConfig.ConfigValue<>(key, def, JsonElement::getAsDouble, value -> new JsonPrimitive(value), value -> value >= min && value <= max);
   }

   private static <T extends Enum<T>> FirstAidConfig.ConfigValue<T> enumValue(String key, T def, Class<T> type) {
      return new FirstAidConfig.ConfigValue<>(key, def, element -> {
         String name = element.getAsString();

         for (T val : type.getEnumConstants()) {
            if (val.name().equalsIgnoreCase(name)) {
               return val;
            }
         }

         return def;
      }, value -> new JsonPrimitive(value.name().toLowerCase(Locale.ROOT)), null);
   }

   private static FirstAidConfig.ConfigValue<List<String>> stringList(String key, List<String> def, Predicate<String> validator) {
      return new FirstAidConfig.ConfigValue<>(key, def, element -> {
         if (!element.isJsonArray()) {
            return def;
         } else {
            List<String> values = new ArrayList<>();

            for (JsonElement entry : element.getAsJsonArray()) {
               if (entry.isJsonPrimitive()) {
                  String value = entry.getAsString();
                  if (validator == null || validator.test(value)) {
                     values.add(value);
                  }
               }
            }

            return values.isEmpty() ? def : values;
         }
      }, value -> {
         JsonArray array = new JsonArray();

         for (String entry : value) {
            array.add(entry);
         }

         return array;
      }, null);
   }

   private static FirstAidConfig.ConfigValue<List<Integer>> intList(String key, List<Integer> def, Predicate<Integer> validator) {
      return new FirstAidConfig.ConfigValue<>(key, def, element -> {
         if (!element.isJsonArray()) {
            return def;
         } else {
            List<Integer> values = new ArrayList<>();

            for (JsonElement entry : element.getAsJsonArray()) {
               if (entry.isJsonPrimitive()) {
                  try {
                     int value = entry.getAsInt();
                     if (validator == null || validator.test(value)) {
                        values.add(value);
                     }
                  } catch (Exception var8) {
                  }
               }
            }

            return values.isEmpty() ? def : values;
         }
      }, value -> {
         JsonArray array = new JsonArray();

         for (Integer entry : value) {
            array.add(entry);
         }

         return array;
      }, null);
   }

   private static FirstAidConfig.ConfigValue<Map<Identifier, FirstAid.InjuryDebuffMode>> injuryDebuffOverridesValue(String key) {
      return new FirstAidConfig.ConfigValue<>(key, new LinkedHashMap<>(), element -> {
         if (element != null && element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            Map<Identifier, FirstAid.InjuryDebuffMode> values = new LinkedHashMap<>();

            for (Entry<String, JsonElement> entry : object.entrySet()) {
               Identifier id = Identifier.tryParse(entry.getKey());
               if (id != null && entry.getValue().isJsonPrimitive()) {
                  values.put(id, parseInjuryDebuffMode(entry.getValue().getAsString()));
               }
            }

            return values;
         } else {
            return new LinkedHashMap<>();
         }
      }, value -> {
         JsonObject object = new JsonObject();

         for (Entry<Identifier, FirstAid.InjuryDebuffMode> entry : value.entrySet()) {
            object.addProperty(entry.getKey().toString(), entry.getValue().name().toLowerCase(Locale.ROOT));
         }

         return object;
      }, null);
   }

   private static FirstAidConfig.ConfigValue<List<Identifier>> resourceLocationListValue(String key, List<Identifier> def) {
      return new FirstAidConfig.ConfigValue<>(key, def, element -> {
         if (element != null && element.isJsonArray()) {
            List<Identifier> values = new ArrayList<>();

            for (JsonElement entry : element.getAsJsonArray()) {
               if (entry.isJsonPrimitive()) {
                  Identifier id = Identifier.tryParse(entry.getAsString());
                  if (id == null) {
                     FirstAid.LOGGER.warn("Invalid suppression entity blacklist entry {}", entry.getAsString());
                  } else {
                     values.add(id);
                  }
               }
            }

            return values;
         } else {
            return def;
         }
      }, value -> {
         JsonArray array = new JsonArray();

         for (Identifier entry : value) {
            array.add(entry.toString());
         }

         return array;
      }, null);
   }

   private static FirstAid.InjuryDebuffMode parseInjuryDebuffMode(String raw) {
      if (raw == null) {
         return FirstAid.InjuryDebuffMode.NORMAL;
      } else {
         for (FirstAid.InjuryDebuffMode mode : FirstAid.InjuryDebuffMode.values()) {
            if (mode.name().equalsIgnoreCase(raw)) {
               return mode;
            }
         }

         return FirstAid.InjuryDebuffMode.NORMAL;
      }
   }

   public static final class Client extends FirstAidConfig.ConfigSection {
      /** Legacy setting: all values hide normal hearts and display only absorption. */
      public final FirstAidConfig.ConfigValue<FirstAidConfig.Client.VanillaHealthbarMode> vanillaHealthBarMode = this.define(
         FirstAidConfig.enumValue("vanillaHealthBarMode", FirstAidConfig.Client.VanillaHealthbarMode.HIDE, FirstAidConfig.Client.VanillaHealthbarMode.class)
      );
      public final FirstAidConfig.ConfigValue<FirstAidConfig.Client.OverlayMode> overlayMode = this.define(
         FirstAidConfig.enumValue("overlayMode", FirstAidConfig.Client.OverlayMode.PLAYER_MODEL, FirstAidConfig.Client.OverlayMode.class)
      );
      public final FirstAidConfig.ConfigValue<FirstAidConfig.Client.Position> pos = this.define(
         FirstAidConfig.enumValue("overlayPosition", FirstAidConfig.Client.Position.TOP_LEFT, FirstAidConfig.Client.Position.class)
      );
      public final FirstAidConfig.ConfigValue<FirstAidConfig.Client.TooltipMode> armorTooltipMode = this.define(
         FirstAidConfig.enumValue("armorTooltipMode", FirstAidConfig.Client.TooltipMode.REPLACE, FirstAidConfig.Client.TooltipMode.class)
      );
      public final FirstAidConfig.ConfigValue<Integer> xOffset = this.define(FirstAidConfig.intValue("xOffset", 0, -32768, 32767));
      public final FirstAidConfig.ConfigValue<Integer> yOffset = this.define(FirstAidConfig.intValue("yOffset", 1, -32768, 32767));
      public final FirstAidConfig.ConfigValue<Integer> alpha = this.define(FirstAidConfig.intValue("alpha", 50, 0, 200));
      public final FirstAidConfig.ConfigValue<Boolean> enableSounds;
      public final FirstAidConfig.ConfigValue<Boolean> tinnitusEnabled;
      public final FirstAidConfig.ConfigValue<Integer> tinnitusDurationPercent;
      public final FirstAidConfig.ConfigValue<Boolean> enableEasterEggs;
      public final FirstAidConfig.ConfigValue<Integer> visibleDurationTicks = this.define(FirstAidConfig.intValue("visibleDurationTicks", -1, -1, 600));
      public final FirstAidConfig.ConfigValue<Boolean> flash = this.define(FirstAidConfig.boolValue("flash", true));
      public final FirstAidConfig.ConfigValue<Boolean> hidePlayerModelIndicators = this.define(FirstAidConfig.boolValue("hidePlayerModelIndicators", true));

      public Client() {
         this.enableSounds = this.define(FirstAidConfig.boolValue("enableSoundSystem", true));
         this.tinnitusEnabled = this.define(FirstAidConfig.boolValue("tinnitusEnabled", true));
         this.tinnitusDurationPercent = this.define(FirstAidConfig.intValue("tinnitusDurationPercent", 75, 1, 400));
         this.enableEasterEggs = this.define(FirstAidConfig.boolValue("enableEasterEggs", true));
      }

      public static enum OverlayMode {
         OFF,
         NUMBERS,
         HEARTS,
         PLAYER_MODEL,
         PLAYER_MODEL_4_COLORS;

         public boolean isPlayerModel() {
            return this == PLAYER_MODEL || this == PLAYER_MODEL_4_COLORS;
         }
      }

      public static enum Position {
         TOP_LEFT,
         TOP_RIGHT,
         BOTTOM_RIGHT,
         BOTTOM_LEFT;
      }

      public static enum TooltipMode {
         REPLACE,
         APPEND,
         NONE;
      }

      public static enum VanillaHealthbarMode {
         NORMAL,
         HIGHLIGHT_CRITICAL_PATH,
         HIDE;
      }
   }

   private abstract static class ConfigSection {
      private final Map<String, FirstAidConfig.ConfigValue<?>> values = new LinkedHashMap<>();

      protected final <T> FirstAidConfig.ConfigValue<T> define(FirstAidConfig.ConfigValue<T> value) {
         this.values.put(value.key, value);
         return value;
      }

      protected void read(JsonObject data) {
         for (FirstAidConfig.ConfigValue<?> value : this.values.values()) {
            value.load(data);
         }
      }

      protected JsonObject write() {
         JsonObject root = new JsonObject();

         for (FirstAidConfig.ConfigValue<?> value : this.values.values()) {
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

      public T get() {
         return this.value;
      }

      public T getDefault() {
         return this.defaultValue;
      }

      public void set(T value) {
         this.value = Objects.requireNonNull(value);
      }

      private void load(JsonObject data) {
         if (data != null && data.has(this.key)) {
            try {
               T parsed = this.parser.apply(data.get(this.key));
               if (this.validator != null && !this.validator.test(parsed)) {
                  FirstAid.LOGGER.warn("Config value {} out of range, resetting to default", this.key);
                  this.value = this.defaultValue;
               } else {
                  this.value = parsed;
               }
            } catch (Exception var3) {
               FirstAid.LOGGER.warn("Failed parsing config value {}: {}", this.key, var3.getMessage());
               this.value = this.defaultValue;
            }
         } else {
            this.value = this.defaultValue;
         }
      }

      private void write(JsonObject data) {
         data.add(this.key, this.serializer.apply(this.value));
      }
   }

   public static final class General extends FirstAidConfig.ConfigSection {
      public final FirstAidConfig.ConfigValue<Boolean> debug = this.define(FirstAidConfig.boolValue("debug", false));
   }

   public static final class Server extends FirstAidConfig.ConfigSection {
      public final FirstAidConfig.ConfigValue<Integer> maxHealthHead = this.define(FirstAidConfig.intValueMinOnly("maxHealthHead", 4, 2));
      public final FirstAidConfig.ConfigValue<Boolean> causeDeathHead;
      public final FirstAidConfig.ConfigValue<Integer> maxHealthLeftArm = this.define(FirstAidConfig.intValueMinOnly("maxHealthLeftArm", 4, 2));
      public final FirstAidConfig.ConfigValue<Integer> maxHealthLeftLeg = this.define(FirstAidConfig.intValueMinOnly("maxHealthLeftLeg", 4, 2));
      public final FirstAidConfig.ConfigValue<Integer> maxHealthLeftFoot = this.define(FirstAidConfig.intValueMinOnly("maxHealthLeftFoot", 4, 2));
      public final FirstAidConfig.ConfigValue<Integer> maxHealthBody = this.define(FirstAidConfig.intValueMinOnly("maxHealthBody", 6, 2));
      public final FirstAidConfig.ConfigValue<Boolean> causeDeathBody;
      public final FirstAidConfig.ConfigValue<Integer> maxHealthRightArm = this.define(FirstAidConfig.intValueMinOnly("maxHealthRightArm", 4, 2));
      public final FirstAidConfig.ConfigValue<Integer> maxHealthRightLeg = this.define(FirstAidConfig.intValueMinOnly("maxHealthRightLeg", 4, 2));
      public final FirstAidConfig.ConfigValue<Integer> maxHealthRightFoot = this.define(FirstAidConfig.intValueMinOnly("maxHealthRightFoot", 4, 2));
      public final FirstAidConfig.ConfigValue<Double> headArmorMultiplier;
      public final FirstAidConfig.ConfigValue<Double> chestArmorMultiplier;
      public final FirstAidConfig.ConfigValue<Double> legsArmorMultiplier;
      public final FirstAidConfig.ConfigValue<Double> feetArmorMultiplier;
      public final FirstAidConfig.ConfigValue<Double> headArmorOffset;
      public final FirstAidConfig.ConfigValue<Double> chestArmorOffset;
      public final FirstAidConfig.ConfigValue<Double> legsArmorOffset;
      public final FirstAidConfig.ConfigValue<Double> feetArmorOffset;
      public final FirstAidConfig.ConfigValue<Double> headThoughnessMultiplier;
      public final FirstAidConfig.ConfigValue<Double> chestThoughnessMultiplier;
      public final FirstAidConfig.ConfigValue<Double> legsThoughnessMultiplier;
      public final FirstAidConfig.ConfigValue<Double> feetThoughnessMultiplier;
      public final FirstAidConfig.ConfigValue<Double> headThoughnessOffset;
      public final FirstAidConfig.ConfigValue<Double> chestThoughnessOffset;
      public final FirstAidConfig.ConfigValue<Double> legsThoughnessOffset;
      public final FirstAidConfig.ConfigValue<Double> feetThoughnessOffset;
      public final FirstAidConfig.Server.IEEntry bandage;
      public final FirstAidConfig.Server.IEEntry plaster;
      public final FirstAidConfig.ConfigValue<Boolean> allowNaturalRegeneration;
      public final FirstAidConfig.ConfigValue<Boolean> allowOtherHealingItems;
      public final FirstAidConfig.ConfigValue<Double> sleepHealPercentage;
      public final FirstAidConfig.ConfigValue<Double> otherRegenMultiplier;
      public final FirstAidConfig.ConfigValue<Double> naturalRegenMultiplier;
      public final FirstAidConfig.ConfigValue<FirstAid.NaturalRegenMode> naturalRegenMode;
      public final FirstAidConfig.ConfigValue<FirstAid.NaturalRegenStrategy> naturalRegenStrategy;
      public final FirstAidConfig.ConfigValue<Integer> resistanceReductionPercentPerLevel;
      public final FirstAidConfig.ConfigValue<Boolean> scaleMaxHealth;
      public final FirstAidConfig.ConfigValue<Boolean> capMaxHealth;
      public final FirstAidConfig.ConfigValue<FirstAidConfig.Server.VanillaHealthCalculationMode> vanillaHealthCalculation;
      public final FirstAidConfig.ConfigValue<Boolean> useFriendlyRandomDistribution;
      public final FirstAidConfig.ConfigValue<Double> friendlyRandomDistributionChance;
      public final FirstAidConfig.ConfigValue<FirstAidConfig.Server.ArmorEnchantmentMode> armorEnchantmentMode;
      public final FirstAidConfig.ConfigValue<Integer> enchantmentMultiplier;
      public final FirstAidConfig.ConfigValue<List<String>> enchMulOverrideIdentifiers;
      public final FirstAidConfig.ConfigValue<List<Integer>> enchMulOverrideMultiplier;
      public final FirstAidConfig.ConfigValue<Boolean> dynamicPainEnabled;
      public final FirstAidConfig.ConfigValue<Integer> mildPainLevel;
      public final FirstAidConfig.ConfigValue<Boolean> enablePainVignette;
      public final FirstAidConfig.ConfigValue<Boolean> enablePainBlur;
      public final FirstAidConfig.ConfigValue<Boolean> enablePainFovCompression;
      public final FirstAidConfig.ConfigValue<Boolean> enablePainAudioEffects;
      public final FirstAidConfig.ConfigValue<Boolean> lowSuppressionEnabled;
      public final FirstAidConfig.ConfigValue<Boolean> projectileSuppressionEnabled;
      public final FirstAidConfig.ConfigValue<Double> lowSuppressionMultiplier;
      public final FirstAidConfig.ConfigValue<Double> suppressionGainMultiplier;
      public final FirstAidConfig.ConfigValue<Double> adrenalineReliefMultiplier;
      public final FirstAidConfig.ConfigValue<Double> encounterSightRange;
      public final FirstAidConfig.ConfigValue<Double> encounterThreatRange;
      public final FirstAidConfig.ConfigValue<Integer> encounterRecentAttackerTicks;
      public final FirstAidConfig.ConfigValue<Boolean> adrenalineFatigueEnabled;
      public final FirstAidConfig.ConfigValue<Integer> adrenalineFatigueThresholdSeconds;
      public final FirstAidConfig.ConfigValue<Double> adrenalineFatigueDurationRatio;
      public final FirstAidConfig.ConfigValue<Double> encounterBaseIntensity;
      public final FirstAidConfig.ConfigValue<Integer> adrenalineMaxLevel;
      public final FirstAidConfig.ConfigValue<Double> adrenalineAttackGainMultiplier;
      public final FirstAidConfig.ConfigValue<Integer> adrenalineAttackCooldownTicks;
      public final FirstAidConfig.ConfigValue<Integer> adrenalineAttackHoldTicks;
      public final FirstAidConfig.ConfigValue<Boolean> rescueWakeUpEnabled;
      public final FirstAidConfig.ConfigValue<Double> rescueWakeUpDelaySeconds;
      public final FirstAidConfig.ConfigValue<Integer> morphineUseDuration;
      public final FirstAidConfig.ConfigValue<Integer> painkillersUseDuration;
      public final FirstAidConfig.ConfigValue<Integer> adrenalineUseDuration;
      public final FirstAidConfig.ConfigValue<Integer> morphineInjectorUseDuration;
      public final FirstAidConfig.ConfigValue<Boolean> criticalCrawlEnabled;
      public final FirstAidConfig.ConfigValue<Boolean> addictionEnabled;
      public final FirstAidConfig.ConfigValue<Double> morphineAddictionGain;
      public final FirstAidConfig.ConfigValue<Double> morphineInjectorAddictionGain;
      public final FirstAidConfig.ConfigValue<Integer> bandageCraftYield;
      public final FirstAidConfig.ConfigValue<Integer> plasterCraftYield;
      public final FirstAidConfig.ConfigValue<Integer> painkillersCraftYield;
      public final FirstAidConfig.ConfigValue<Integer> morphineCraftYield;
      public final FirstAidConfig.ConfigValue<Integer> morphineInjectorCraftUses;
      public final FirstAidConfig.ConfigValue<Integer> adrenalineInjectorCraftUses;
      public final FirstAidConfig.ConfigValue<Integer> defibrillatorCraftUses;
      public final FirstAidConfig.ConfigValue<Double> naturalRegenLimitRatio;
      public final FirstAidConfig.ConfigValue<Double> naturalRegenCriticalPriorityRatio;
      public final FirstAidConfig.ConfigValue<FirstAid.MedicineEffectMode> medicineEffectMode;
      public final FirstAidConfig.ConfigValue<Double> medicineTimingMultiplier;
      public final FirstAidConfig.ConfigValue<Double> morphineActivationDelaySeconds;
      public final FirstAidConfig.ConfigValue<Double> painkillerActivationDelaySeconds;
      public final FirstAidConfig.ConfigValue<FirstAid.InjuryDebuffMode> injuryDebuffMode;
      public final FirstAidConfig.ConfigValue<Double> lowInjuryDebuffDamageScale;
      public final FirstAidConfig.ConfigValue<Double> lowInjuryDebuffAmplifierScale;
      public final FirstAidConfig.ConfigValue<Double> lowInjuryDebuffDurationScale;
      public final FirstAidConfig.ConfigValue<Map<Identifier, FirstAid.InjuryDebuffMode>> injuryDebuffOverrides;
      public final FirstAidConfig.ConfigValue<List<Identifier>> suppressionEntityBlacklist;
      public final FirstAidConfig.ConfigValue<Boolean> commandTipsEnabled;
      public final FirstAidConfig.ConfigValue<FirstAid.KnockdownMode> knockdownMode;
      public final FirstAidConfig.ConfigValue<Double> knockdownOverflowCoefficient;

      public Server() {
         this.causeDeathHead = this.define(FirstAidConfig.boolValue("causeDeathHead", true));
         this.causeDeathBody = this.define(FirstAidConfig.boolValue("causeDeathBody", true));
         this.headArmorMultiplier = this.define(FirstAidConfig.doubleValue("headArmorMultiplier", 6.0, 0.0, 16.0));
         this.chestArmorMultiplier = this.define(FirstAidConfig.doubleValue("chestArmorMultiplier", 2.5, 0.0, 16.0));
         this.legsArmorMultiplier = this.define(FirstAidConfig.doubleValue("legsArmorMultiplier", 3.0, 0.0, 16.0));
         this.feetArmorMultiplier = this.define(FirstAidConfig.doubleValue("feetArmorMultiplier", 6.0, 0.0, 16.0));
         this.headArmorOffset = this.define(FirstAidConfig.doubleValue("headArmorOffset", 1.0, 0.0, 4.0));
         this.chestArmorOffset = this.define(FirstAidConfig.doubleValue("chestArmorOffset", 0.0, 0.0, 4.0));
         this.legsArmorOffset = this.define(FirstAidConfig.doubleValue("legsArmorOffset", 0.0, 0.0, 4.0));
         this.feetArmorOffset = this.define(FirstAidConfig.doubleValue("feetArmorOffset", 0.0, 0.0, 4.0));
         this.headThoughnessMultiplier = this.define(FirstAidConfig.doubleValue("headThoughnessMultiplier", 4.0, 0.0, 16.0));
         this.chestThoughnessMultiplier = this.define(FirstAidConfig.doubleValue("chestThoughnessMultiplier", 3.0, 0.0, 16.0));
         this.legsThoughnessMultiplier = this.define(FirstAidConfig.doubleValue("legsThoughnessMultiplier", 3.0, 0.0, 16.0));
         this.feetThoughnessMultiplier = this.define(FirstAidConfig.doubleValue("feetThoughnessMultiplier", 3.5, 0.0, 16.0));
         this.headThoughnessOffset = this.define(FirstAidConfig.doubleValue("headThoughnessOffset", 0.0, 0.0, 4.0));
         this.chestThoughnessOffset = this.define(FirstAidConfig.doubleValue("chestThoughnessOffset", 0.0, 0.0, 4.0));
         this.legsThoughnessOffset = this.define(FirstAidConfig.doubleValue("legsThoughnessOffset", 0.0, 0.0, 4.0));
         this.feetThoughnessOffset = this.define(FirstAidConfig.doubleValue("feetThoughnessOffset", 0.0, 0.0, 4.0));
         this.bandage = new FirstAidConfig.Server.IEEntry(this, "bandage", 4, 18, 3000);
         this.plaster = new FirstAidConfig.Server.IEEntry(this, "plaster", 2, 22, 3000);
         this.allowNaturalRegeneration = this.define(FirstAidConfig.boolValue("allowNaturalRegeneration", false));
         this.allowOtherHealingItems = this.define(FirstAidConfig.boolValue("allowOtherHealingItems", true));
         this.sleepHealPercentage = this.define(FirstAidConfig.doubleValue("sleepHealPercentage", 0.07, 0.0, 1.0));
         this.otherRegenMultiplier = this.define(FirstAidConfig.doubleValue("otherRegenMultiplier", 0.75, 0.0, 20.0));
         this.naturalRegenMultiplier = this.define(FirstAidConfig.doubleValue("naturalRegenMultiplier", 0.5, 0.0, 20.0));
         this.naturalRegenMode = this.define(FirstAidConfig.enumValue("naturalRegenMode", FirstAid.NaturalRegenMode.LIMITED, FirstAid.NaturalRegenMode.class));
         this.naturalRegenStrategy = this.define(FirstAidConfig.enumValue("naturalRegenStrategy", FirstAid.NaturalRegenStrategy.CRITICAL, FirstAid.NaturalRegenStrategy.class));
         this.resistanceReductionPercentPerLevel = this.define(FirstAidConfig.intValue("resistanceReductionPercentPerLevel", 20, 1, 40));
         this.scaleMaxHealth = this.define(FirstAidConfig.boolValue("scaleMaxHealth", true));
         this.capMaxHealth = this.define(FirstAidConfig.boolValue("capMaxHealth", true));
         this.vanillaHealthCalculation = this.define(
            FirstAidConfig.enumValue(
               "vanillaHealthCalculation",
               FirstAidConfig.Server.VanillaHealthCalculationMode.AVERAGE_ALL,
               FirstAidConfig.Server.VanillaHealthCalculationMode.class
            )
         );
         this.useFriendlyRandomDistribution = this.define(FirstAidConfig.boolValue("useFriendlyRandomDistribution", true));
         this.friendlyRandomDistributionChance = this.define(FirstAidConfig.doubleValue("friendlyRandomDistributionChance", FirstAid.DEFAULT_FRIENDLY_RANDOM_DISTRIBUTION_CHANCE, 0.0D, 1.0D));
         this.armorEnchantmentMode = this.define(
            FirstAidConfig.enumValue(
               "armorEnchantmentMode", FirstAidConfig.Server.ArmorEnchantmentMode.LOCAL_ENCHANTMENTS, FirstAidConfig.Server.ArmorEnchantmentMode.class
            )
         );
         this.enchantmentMultiplier = this.define(FirstAidConfig.intValue("enchantmentMultiplier", 4, 0, 4));
         this.enchMulOverrideIdentifiers = this.define(
            FirstAidConfig.stringList("enchantmentOverrideIdentifiers", Collections.singletonList("minecraft:feather_falling"), value -> !value.isBlank())
         );
         this.enchMulOverrideMultiplier = this.define(
            FirstAidConfig.intList("enchantmentOverrideMultiplier", Collections.singletonList(2), value -> value >= 0 && value <= 4)
         );
         this.dynamicPainEnabled = this.define(FirstAidConfig.boolValue("dynamicPainEnabled", true));
         this.mildPainLevel = this.define(FirstAidConfig.intValue("mildPainLevel", 1, 1, 5));
         this.enablePainVignette = this.define(FirstAidConfig.boolValue("enablePainVignette", true));
         this.enablePainBlur = this.define(FirstAidConfig.boolValue("enablePainBlur", true));
         this.enablePainFovCompression = this.define(FirstAidConfig.boolValue("enablePainFovCompression", true));
         this.enablePainAudioEffects = this.define(FirstAidConfig.boolValue("enablePainAudioEffects", true));
         this.lowSuppressionEnabled = this.define(FirstAidConfig.boolValue("lowSuppressionEnabled", false));
         this.projectileSuppressionEnabled = this.define(FirstAidConfig.boolValue("projectileSuppressionEnabled", true));
         this.lowSuppressionMultiplier = this.define(FirstAidConfig.doubleValue("lowSuppressionMultiplier", 0.4, 0.0, 1.0));
         this.suppressionGainMultiplier = this.define(FirstAidConfig.doubleValue("suppressionGainMultiplier", 0.15, 0.01, 1.0));
         this.adrenalineReliefMultiplier = this.define(FirstAidConfig.doubleValue("adrenalineReliefMultiplier", 1.7D, 0D, 2D));
         this.encounterSightRange = this.define(FirstAidConfig.doubleValue("encounterSightRange", 16.0, 1.0, 128.0));
         this.encounterThreatRange = this.define(FirstAidConfig.doubleValue("encounterThreatRange", 12.0, 1.0, 128.0));
         this.encounterRecentAttackerTicks = this.define(FirstAidConfig.intValue("encounterRecentAttackerTicks", 600, 1, 72000));
         this.adrenalineFatigueEnabled = this.define(FirstAidConfig.boolValue("adrenalineFatigueEnabled", true));
         this.adrenalineFatigueThresholdSeconds = this.define(FirstAidConfig.intValue("adrenalineFatigueThresholdSeconds", 60, 1, 3600));
         this.adrenalineFatigueDurationRatio = this.define(FirstAidConfig.doubleValue("adrenalineFatigueDurationRatio", 0.10, 0.0, 1.0));
         this.encounterBaseIntensity = this.define(FirstAidConfig.doubleValue("encounterBaseIntensity", 0.20, 0.0, 1.0));
         this.adrenalineMaxLevel = this.define(FirstAidConfig.intValue("adrenalineMaxLevel", 5, 0, 5));
         this.adrenalineAttackGainMultiplier = this.define(FirstAidConfig.doubleValue("adrenalineAttackGainMultiplier", 1.0, 0.0, 2.0));
         this.adrenalineAttackCooldownTicks = this.define(FirstAidConfig.intValue("adrenalineAttackCooldownTicks", 0, 0, 200));
         this.adrenalineAttackHoldTicks = this.define(FirstAidConfig.intValue("adrenalineAttackHoldTicks", 40, 0, 200));
         this.rescueWakeUpEnabled = this.define(FirstAidConfig.boolValue("rescueWakeUpEnabled", true));
         this.rescueWakeUpDelaySeconds = this.define(
            FirstAidConfig.doubleValue("rescueWakeUpDelaySeconds", FirstAid.DEFAULT_RESCUE_WAKE_UP_DELAY_SECONDS, 0.0, 3600.0)
         );
         this.morphineUseDuration = this.define(FirstAidConfig.intValue("morphineUseDuration", 40, 1, 72000));
         this.painkillersUseDuration = this.define(FirstAidConfig.intValue("painkillersUseDuration", 32, 1, 72000));
         this.adrenalineUseDuration = this.define(FirstAidConfig.intValue("adrenalineUseDuration", 40, 1, 72000));
         this.morphineInjectorUseDuration = this.define(FirstAidConfig.intValue("morphineInjectorUseDuration", 40, 1, 72000));
         this.criticalCrawlEnabled = this.define(FirstAidConfig.boolValue("criticalCrawlEnabled", true));
         this.addictionEnabled = this.define(FirstAidConfig.boolValue("addictionEnabled", true));
         this.morphineAddictionGain = this.define(FirstAidConfig.doubleValue("morphineAddictionGain", 7.8, 0, 100));
         this.morphineInjectorAddictionGain = this.define(FirstAidConfig.doubleValue("morphineInjectorAddictionGain", 20, 0, 100));
         this.bandageCraftYield = this.define(FirstAidConfig.intValue("bandageCraftYield", 4, 1, 16));
         this.plasterCraftYield = this.define(FirstAidConfig.intValue("plasterCraftYield", 4, 1, 16));
         this.painkillersCraftYield = this.define(FirstAidConfig.intValue("painkillersCraftYield", 2, 1, 16));
         this.morphineCraftYield = this.define(FirstAidConfig.intValue("morphineCraftYield", 1, 1, 16));
         this.morphineInjectorCraftUses = this.define(FirstAidConfig.intValue("morphineInjectorCraftUses", 2, 1, 1000));
         this.adrenalineInjectorCraftUses = this.define(FirstAidConfig.intValue("adrenalineInjectorCraftUses", 4, 1, 1000));
         this.defibrillatorCraftUses = this.define(FirstAidConfig.intValue("defibrillatorCraftUses", 3, 1, 1000));
         this.naturalRegenLimitRatio = this.define(FirstAidConfig.doubleValue("naturalRegenLimitRatio", 0.85, 0.0, 1.0));
         this.naturalRegenCriticalPriorityRatio = this.define(FirstAidConfig.doubleValue("naturalRegenCriticalPriorityRatio", 0.85, 0.0, 1.0));
         this.medicineEffectMode = this.define(
            FirstAidConfig.enumValue("medicineEffectMode", FirstAid.MedicineEffectMode.REALISTIC, FirstAid.MedicineEffectMode.class)
         );
         this.medicineTimingMultiplier = this.define(FirstAidConfig.doubleValue("medicineTimingMultiplier", 1.0, 0.01, 20.0));
         this.morphineActivationDelaySeconds = this.define(
            FirstAidConfig.doubleValue("morphineActivationDelaySeconds", FirstAid.DEFAULT_MORPHINE_ACTIVATION_DELAY_SECONDS, 0.0, 3600.0)
         );
         this.painkillerActivationDelaySeconds = this.define(
            FirstAidConfig.doubleValue("painkillerActivationDelaySeconds", FirstAid.DEFAULT_PAINKILLER_ACTIVATION_DELAY_SECONDS, 0.0, 3600.0)
         );
         this.injuryDebuffMode = this.define(FirstAidConfig.enumValue("injuryDebuffMode", FirstAid.InjuryDebuffMode.NORMAL, FirstAid.InjuryDebuffMode.class));
         this.lowInjuryDebuffDamageScale = this.define(FirstAidConfig.doubleValue("lowInjuryDebuffDamageScale", 0.4, 0.0, 1.0));
         this.lowInjuryDebuffAmplifierScale = this.define(FirstAidConfig.doubleValue("lowInjuryDebuffAmplifierScale", 0.5, 0.0, 1.0));
         this.lowInjuryDebuffDurationScale = this.define(FirstAidConfig.doubleValue("lowInjuryDebuffDurationScale", 0.5, 0.0, 1.0));
         this.injuryDebuffOverrides = this.define(FirstAidConfig.injuryDebuffOverridesValue("injuryDebuffOverrides"));
         this.suppressionEntityBlacklist = this.define(
            FirstAidConfig.resourceLocationListValue("suppressionEntityBlacklist", new ArrayList<>(FirstAid.getDefaultSuppressionEntityBlacklist()))
         );
         this.commandTipsEnabled = this.define(FirstAidConfig.boolValue("commandTipsEnabled", true));
         // always | chance | never; chance downs with probability exp(-knockdownOverflowCoefficient * overflow / partMaxHealth)
         this.knockdownMode = this.define(FirstAidConfig.enumValue("knockdownMode", FirstAid.KnockdownMode.CHANCE, FirstAid.KnockdownMode.class));
         this.knockdownOverflowCoefficient = this.define(FirstAidConfig.doubleValue("knockdownOverflowCoefficient", FirstAid.DEFAULT_KNOCKDOWN_OVERFLOW_COEFFICIENT, 0.0D, FirstAid.MAX_KNOCKDOWN_OVERFLOW_COEFFICIENT));
      }

      public static enum ArmorEnchantmentMode {
         GLOBAL_ENCHANTMENTS,
         LOCAL_ENCHANTMENTS;
      }

      public static final class IEEntry {
         public final FirstAidConfig.ConfigValue<Integer> totalHeals;
         public final FirstAidConfig.ConfigValue<Integer> secondsPerHeal;
         public final FirstAidConfig.ConfigValue<Integer> applyTime;

         IEEntry(FirstAidConfig.Server owner, String name, int initialTotalHeals, int initialSecondsPerHeal, int initialApplyTime) {
            this.totalHeals = owner.define(FirstAidConfig.intValue(name + "TotalHeals", initialTotalHeals, 1, 127));
            this.secondsPerHeal = owner.define(FirstAidConfig.intValue(name + "SecondsPerHeal", initialSecondsPerHeal, 1, 32767));
            this.applyTime = owner.define(FirstAidConfig.intValue(name + "ApplyTime", initialApplyTime, 0, 16000));
         }
      }

      public static enum VanillaHealthCalculationMode {
         AVERAGE_ALL,
         AVERAGE_CRITICAL,
         MIN_CRITICAL,
         CRITICAL_50_PERCENT_OTHER_50_PERCENT;
      }
   }
}
