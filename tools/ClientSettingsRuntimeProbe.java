import com.sun.tools.attach.VirtualMachine;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Attach to a First Aid dev client that is joining a singleplayer world and check, through the real game:
 * one death message per death, /firstaid hud and /firstaid sounds typed through the client's command path (with the
 * heart bar read back from screenshots), the armor tooltip modes on a real item tooltip, and config files edited on
 * disk while the game runs (client and server).
 *
 * Options: result file|client config|server config|join. join is "sp:world" when the probe must open the world
 * itself, empty when quick play already does.
 */
public class ClientSettingsRuntimeProbe {
    private static Instrumentation instrumentation;
    private static Object client;
    private static Class<?> minecraftClass;
    private static Object server;
    private static final List<String> results = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        VirtualMachine vm = VirtualMachine.attach(args[0]);
        try { vm.loadAgent(args[1], args[2]); } finally { vm.detach(); }
    }

    public static void agentmain(String options, Instrumentation inst) {
        instrumentation = inst;
        String[] parts = options.split("\\|", -1);
        String resultFile = parts[0];
        Path clientConfig = Path.of(parts[1]);
        Path serverConfig = Path.of(parts[2]);
        String join = parts.length > 3 ? parts[3] : "";
        Thread worker = new Thread(() -> {
            boolean ok = false;
            try {
                minecraftClass = loaded("net.minecraft.client.Minecraft");
                client = minecraftClass.getMethod("getInstance").invoke(null);
                if (!join.isEmpty()) join(join);
                waitFor("player joined the world", 240, () -> field(client, "player") != null && field(client, "level") != null);
                onMain(() -> {
                    try { field(client, "options").getClass().getField("pauseOnLostFocus").setBoolean(field(client, "options"), false); }
                    catch (ReflectiveOperationException ignored) { }
                    return null;
                });
                server = call(client, "getSingleplayerServer");
                dismissKnockdownNotice();
                scenarios(clientConfig, serverConfig);
                ok = true;
            } catch (Throwable error) {
                results.add("FAIL " + error + "\n" + stack(error));
            } finally {
                try {
                    Files.writeString(Path.of(resultFile), (ok ? "PASS" : "FAIL") + "\n" + String.join("\n", results) + "\n");
                } catch (Exception e) {
                    e.printStackTrace();
                }
                try { onMain(() -> { minecraftClass.getMethod("stop").invoke(client); return null; }); } catch (Throwable ignored) { }
            }
        }, "firstaid-settings-probe");
        worker.setDaemon(true);
        worker.start();
    }

    // ---------------------------------------------------------------- scenarios

    private static void scenarios(Path clientConfig, Path serverConfig) throws Exception {
        command("firstaid reset");
        dismissKnockdownNotice(5_000);
        String name = onServer(() -> (String) call(call(player(), "getName"), "getString"));
        opPlayer();
        command("gamemode survival @a");
        command("difficulty easy");
        command("time set noon");
        command("weather clear");
        command("kill @e[type=!minecraft:player]");
        command("gamerule naturalRegeneration false");
        command("gamerule natural_health_regeneration false");
        command("effect clear @a");
        command("execute as @p at @s run tp @s ~ ~ ~ -90 30");
        deaths(name);
        commandsThroughChat();
        heartBar(name);
        armorTooltip();
        clientConfigFile(clientConfig);
        serverConfigFile(serverConfig);
        // Leave the dev run as it was: the launcher restores both files, but the live client config is saved on exit.
        chat("firstaid hud reset");
        chat("firstaid sounds on");
    }

    /** One death message per death: lethal damage, /kill and a second life, with knockdown off. */
    private static void deaths(String name) throws Exception {
        command("firstaid knockdown never");
        dismissKnockdownNotice(5_000);
        healAll();
        String[][] cases = {
                {"damage " + name + " 1000 minecraft:generic", "lethal /damage"},
                {"kill " + name, "/kill"},
                {"damage " + name + " 1000 minecraft:fall", "lethal fall damage after respawning"},
        };
        for (String[] kill : cases) {
            clearChat();
            Object before = onServer(ClientSettingsRuntimeProbe::player);
            command(kill[0]);
            waitUntil("death of " + kill[1], 20, () -> onServer(() -> (Boolean) call(before, "isDeadOrDying")));
            sleep(2500);
            List<String> messages = chatMessages(false);
            // death messages are told apart by their "death.*" translation key, whatever the client language
            List<String> deaths = chatMessages(true);
            results.add("DATA " + kill[1] + ": chat " + messages);
            check(deaths.size() == 1, kill[1] + " shows exactly one death message (" + deaths + ")");
            boolean deathScreen = onMain(() -> screen() != null && screen().getClass().getSimpleName().equals("DeathScreen"));
            check(deathScreen, kill[1] + " opens the death screen");
            respawn(before);
        }
        command("firstaid knockdown chance");
        dismissKnockdownNotice(5_000);
    }

    /** Client branches run on the client, every other /firstaid branch still reaches the server. */
    private static void commandsThroughChat() throws Exception {
        chat("firstaid hud healthbar normal");
        check(clientValue("vanillaHealthBarMode").toString().equals("NORMAL"), "/firstaid hud healthbar normal typed in chat applies");
        chat("firstaid sounds off");
        check(!(Boolean) clientValue("enableSounds"), "/firstaid sounds off typed in chat applies");
        chat("firstaid sounds on");
        check((Boolean) clientValue("enableSounds"), "/firstaid sounds on typed in chat applies");
        chat("firstaid tinnitus duration 80");
        check(((Number) clientValue("tinnitusDurationPercent")).intValue() == 80, "/firstaid tinnitus still runs on the client");
        chat("firstaid tinnitus duration 100");
        chat("firstaid adrenaline maxlevel 4");
        check(onServer(() -> ((Number) serverValue("adrenalineMaxLevel")).intValue()) == 4, "/firstaid adrenaline typed in chat still reaches the server");
        chat("firstaid adrenaline maxlevel 5");
        for (String[] step : new String[][] {
                {"overlay numbers", "overlayMode", "NUMBERS"}, {"position bottom_right", "pos", "BOTTOM_RIGHT"},
                {"offset 4 -3", "xOffset", "4"}, {"alpha 120", "alpha", "120"}, {"duration 200", "visibleDurationTicks", "200"},
                {"flash off", "flash", "false"}, {"indicators on", "hidePlayerModelIndicators", "false"}, {"eastereggs off", "enableEasterEggs", "false"}}) {
            chat("firstaid hud " + step[0]);
            check(String.valueOf(clientValue(step[1])).equals(step[2]), "/firstaid hud " + step[0] + " applies");
        }
        chat("firstaid hud reset");
        check(clientValue("overlayMode").toString().equals(clientDefault("overlayMode").toString()) && ((Number) clientValue("alpha")).intValue() == 50
                && (Boolean) clientValue("flash") && clientValue("vanillaHealthBarMode").toString().equals("HIDE"), "/firstaid hud reset restores the defaults");
    }

    /** The vanilla heart bar follows /firstaid hud healthbar on the next frame. */
    private static void heartBar(String name) throws Exception {
        healAll();
        command("execute as " + name + " run damagePart LEFT_LEG 3 nodebuff");
        sleep(3000);
        int critical = onMain(() -> {
            Object player = field(client, "player");
            Method method = loaded("ichttt.mods.firstaid.client.gui.VanillaHealthBarRenderer")
                    .getDeclaredMethod("criticalHalfHearts", loaded("net.minecraft.world.entity.player.Player"), float.class, int.class);
            method.setAccessible(true);
            float max = ((Number) call(player, "getMaxHealth")).floatValue();
            int health = (int) Math.ceil(((Number) call(player, "getHealth")).floatValue());
            results.add("DATA vanilla health " + health + "/" + max);
            return (Integer) method.invoke(null, player, max, health);
        });
        check(critical > 0, "the weakest critical part marks " + critical + " half hearts as the critical path");

        chat("firstaid hud healthbar normal");
        Hearts normal = hearts("healthbar-normal");
        chat("firstaid hud healthbar highlight_critical_path");
        Hearts highlight = hearts("healthbar-highlight");
        chat("firstaid hud healthbar normal");
        Hearts normalAgain = hearts("healthbar-normal-again");
        chat("firstaid hud healthbar hide");
        Hearts hidden = hearts("healthbar-hide");
        results.add("DATA red heart pixels: normal " + normal.red + ", highlight " + highlight.red + ", normal again " + normalAgain.red + ", hide " + hidden.red);
        int stable = normal.diff(normalAgain), changed = normal.diff(highlight);
        results.add("DATA red mask difference: normal/normal " + stable + ", normal/highlight " + changed);
        check(normal.red > 60, "normal mode draws the vanilla hearts");
        check(hidden.red * 20 < normal.red, "hide mode removes the vanilla hearts");
        check(highlight.red > 60 && changed > Math.max(10, stable * 3), "highlight mode redraws the critical hearts in their own style");

        command("effect give " + name + " minecraft:absorption 60 1");
        sleep(1500);
        Hearts gold = hearts("healthbar-hide-absorption");
        results.add("DATA gold heart pixels with absorption in hide mode: " + gold.gold + " (red " + gold.red + ")");
        check(gold.gold > 30 && gold.red * 20 < normal.red, "hide mode still shows absorption as gold hearts");
        command("effect clear " + name);
        healAll();
    }

    /** /firstaid hud armortooltip switches the First Aid armor lines on a real item tooltip. */
    private static void armorTooltip() throws Exception {
        Map<String, List<String>> keys = new LinkedHashMap<>();
        for (String mode : new String[] {"replace", "append", "none"}) {
            chat("firstaid hud armortooltip " + mode);
            keys.put(mode, onMain(ClientSettingsRuntimeProbe::chestplateTooltipKeys));
        }
        results.add("DATA tooltip keys " + keys);
        check(keys.get("replace").contains("firstaid.specificarmor") && !hasVanillaArmorLine(keys.get("replace")), "replace swaps the vanilla armor line");
        check(keys.get("append").contains("firstaid.specificarmor") && hasVanillaArmorLine(keys.get("append")), "append keeps the vanilla armor line");
        check(!keys.get("none").contains("firstaid.specificarmor") && hasVanillaArmorLine(keys.get("none")), "none leaves the vanilla tooltip");
        chat("firstaid hud armortooltip replace");
    }

    /** Editing the client config on disk applies without a restart. */
    private static void clientConfigFile(Path config) throws Exception {
        check(Files.exists(config), "client config at " + config);
        check(setting(config, "vanillaHealthBarMode").equalsIgnoreCase("HIDE"), "the hud command saved the client config");
        String text = Files.readString(config);
        editSetting(config, "vanillaHealthBarMode", "NORMAL");
        editSetting(config, "alpha", "77");
        try {
            waitUntil("client config reload", 20, () -> onMain(() -> clientValue("vanillaHealthBarMode").toString().equals("NORMAL")
                    && ((Number) clientValue("alpha")).intValue() == 77));
        } catch (AssertionError e) {
            results.add("DATA after timeout: file vanillaHealthBarMode=" + setting(config, "vanillaHealthBarMode") + " alpha=" + setting(config, "alpha")
                    + ", game " + onMain(() -> clientValue("vanillaHealthBarMode") + " alpha=" + clientValue("alpha")));
            throw e;
        }
        check(true, "client config edited on disk applies while playing");
        command("execute as @p run damagePart HEAD 1 nodebuff");
        sleep(2500);
        Hearts hearts = hearts("healthbar-file-normal");
        check(hearts.red > 60, "the edited heart bar mode shows on screen");
        Files.writeString(config, text);
        waitUntil("client config restore", 20, () -> onMain(() -> clientValue("vanillaHealthBarMode").toString().equals("HIDE")));
        healAll();
    }

    /** Editing the server config on disk applies to the running server and its mirrored settings. */
    private static void serverConfigFile(Path config) throws Exception {
        check(Files.exists(config), "server config at " + config);
        boolean blur = onServer(() -> staticBoolean("enablePainBlur"));
        int delay = onServer(() -> ((Number) serverValue("rescueWakeUpDelaySeconds")).intValue());
        String text = Files.readString(config);
        editSetting(config, "enablePainBlur", String.valueOf(!blur));
        editSetting(config, "rescueWakeUpDelaySeconds", (delay + 7) + ".0");
        waitUntil("server config reload", 30, () -> onServer(() -> staticBoolean("enablePainBlur") != blur
                && staticInt("rescueWakeUpDelaySeconds") == delay + 7 && (Boolean) serverValue("enablePainBlur") != blur));
        check(true, "server config edited on disk updates the live First Aid settings (pain blur, rescue delay)");
        chat("firstaid adrenaline maxlevel 3");
        check(onServer(() -> ((Number) serverValue("adrenalineMaxLevel")).intValue()) == 3
                && setting(config, "enablePainBlur").equals(String.valueOf(!blur)), "a later command keeps the file edit");
        sleep(2000); // let the command's own save land before the file is put back
        Files.writeString(config, text);
        waitUntil("server config restore", 30, () -> onServer(() -> staticBoolean("enablePainBlur") == blur
                && staticInt("rescueWakeUpDelaySeconds") == delay));
        command("firstaid reset");
        dismissKnockdownNotice(5_000);
    }

    // ---------------------------------------------------------------- game access

    private static void chat(String command) throws Exception {
        onMain(() -> {
            Object connection = field(field(client, "player"), "connection");
            try { call(connection, "sendCommand", command); }
            catch (NoSuchMethodException e) { call(connection, "sendUnsignedCommand", command); }
            return null;
        });
        results.add("CHAT /" + command);
        sleep(700);
    }

    private static void command(String command) throws Exception {
        onServer(() -> { run(command); return null; }, true);
        results.add("RUN /" + command);
    }

    private static void run(String command) throws Exception {
        call(call(server, "getCommands"), "performPrefixedCommand", call(server, "createCommandSourceStack"), command);
    }

    /** /op exists only on dedicated servers; the player list does the same for the singleplayer owner. */
    private static void opPlayer() throws Exception {
        onServer(() -> {
            Object list = call(server, "getPlayerList");
            Object player = player();
            for (String identity : new String[] {"getGameProfile", "nameAndId"}) {
                try {
                    call(list, "op", call(player, identity));
                    return null;
                } catch (NoSuchMethodException ignored) {
                }
            }
            throw new IllegalStateException("PlayerList.op not found");
        }, true);
        results.add("RUN opped the singleplayer owner");
    }

    private static void healAll() throws Exception {
        command("execute as @p run damagePart ALL -100 nodebuff");
        sleep(500);
    }

    private static Object player() throws Exception {
        return ((List<?>) call(call(server, "getPlayerList"), "getPlayers")).get(0);
    }

    private static void respawn(Object dead) throws Exception {
        onMain(() -> {
            Object player = field(client, "player");
            call(player, "respawn");
            try { call(client, "setScreen", (Object) null); }
            catch (NoSuchMethodException e) { call(field(client, "gui"), "setScreen", (Object) null); }
            return null;
        });
        waitUntil("respawn", 30, () -> onServer(() -> {
            Object now = player();
            return now != dead && !(Boolean) call(now, "isDeadOrDying");
        }) && onMain(() -> field(client, "player") != null && !(Boolean) call(field(client, "player"), "isDeadOrDying") && screen() == null));
        results.add("RUN respawned");
        // 1.20.1 and 1.21.1 ignore most damage for 60 ticks after a respawn (ServerPlayer.spawnInvulnerableTime)
        sleep(4000);
    }

    private static Object chatComponent() throws Exception {
        Object gui = field(client, "gui");
        try { return call(gui, "getChat"); } catch (NoSuchMethodException ignored) { }
        for (Field field : allFields(gui.getClass())) {
            field.setAccessible(true);
            Object value = field.get(gui);
            if (value == null) continue;
            if (value.getClass().getSimpleName().equals("ChatComponent")) return value;
            try { return call(value, "getChat"); } catch (NoSuchMethodException ignored) { }
        }
        throw new IllegalStateException("no ChatComponent on " + gui.getClass().getName());
    }

    private static void clearChat() throws Exception {
        onMain(() -> { call(chatComponent(), "clearMessages", false); return null; });
    }

    private static List<String> chatMessages(boolean deathsOnly) throws Exception {
        return onMain(() -> {
            Object chat = chatComponent();
            for (Field field : allFields(chat.getClass())) {
                if (!List.class.isAssignableFrom(field.getType()) || !field.getName().equals("allMessages")) continue;
                field.setAccessible(true);
                List<String> messages = new ArrayList<>();
                for (Object message : (List<?>) field.get(chat)) {
                    Object content = call(message, "content");
                    Object contents = call(content, "getContents");
                    boolean death = contents.getClass().getSimpleName().equals("TranslatableContents")
                            && ((String) call(contents, "getKey")).startsWith("death.");
                    if (!deathsOnly || death) messages.add(0, (String) call(content, "getString"));
                }
                return messages;
            }
            throw new IllegalStateException("ChatComponent.allMessages not found");
        });
    }

    private static List<String> chestplateTooltipKeys() throws Exception {
        Object item = loaded("net.minecraft.world.item.Items").getField("DIAMOND_CHESTPLATE").get(null);
        Class<?> stackType = loaded("net.minecraft.world.item.ItemStack");
        Object stack = null;
        for (Constructor<?> constructor : stackType.getConstructors()) {
            if (constructor.getParameterCount() == 1 && constructor.getParameterTypes()[0].isInstance(item)) stack = constructor.newInstance(item);
        }
        Object player = field(client, "player");
        Object flag = loaded("net.minecraft.world.item.TooltipFlag").getField("NORMAL").get(null);
        for (Method method : stackType.getMethods()) {
            if (!method.getName().equals("getTooltipLines")) continue;
            Object[] args = new Object[method.getParameterCount()];
            Class<?>[] types = method.getParameterTypes();
            for (int i = 0; i < args.length; i++) {
                if (types[i].isInstance(player)) args[i] = player;
                else if (types[i].isInstance(flag)) args[i] = flag;
                else if (types[i].getSimpleName().equals("TooltipContext")) args[i] = contextFor(types[i]);
            }
            List<String> keys = new ArrayList<>();
            for (Object line : (List<?>) method.invoke(stack, args)) {
                Object contents = call(line, "getContents");
                keys.add(contents.getClass().getSimpleName().equals("TranslatableContents") ? (String) call(contents, "getKey") : "#" + call(line, "getString"));
            }
            return keys;
        }
        throw new IllegalStateException("ItemStack.getTooltipLines not found");
    }

    private static Object contextFor(Class<?> type) throws Exception {
        Object level = field(client, "level");
        for (Method method : type.getMethods()) {
            if (Modifier.isStatic(method.getModifiers()) && method.getName().equals("of") && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isInstance(level)) {
                return method.invoke(null, level);
            }
        }
        throw new IllegalStateException("no TooltipContext.of(Level)");
    }

    private static boolean hasVanillaArmorLine(List<String> keys) {
        // NeoForge replaces the vanilla modifier lines with its own "neoforge.modifier.*" lines
        for (String key : keys) if (key.startsWith("attribute.modifier.plus") || key.startsWith("neoforge.modifier.plus")) return true;
        return false;
    }

    // ---------------------------------------------------------------- config access

    private static Object clientValue(String key) throws Exception {
        Object config = loaded("ichttt.mods.firstaid.FirstAidConfig").getField("CLIENT").get(null);
        return call(config.getClass().getField(key).get(config), "get");
    }

    private static Object clientDefault(String key) throws Exception {
        Object config = loaded("ichttt.mods.firstaid.FirstAidConfig").getField("CLIENT").get(null);
        return call(config.getClass().getField(key).get(config), "getDefault");
    }

    private static Object serverValue(String key) throws Exception {
        Object config = loaded("ichttt.mods.firstaid.FirstAidConfig").getField("SERVER").get(null);
        return call(config.getClass().getField(key).get(config), "get");
    }

    private static boolean staticBoolean(String name) throws Exception {
        return loaded("ichttt.mods.firstaid.FirstAid").getField(name).getBoolean(null);
    }

    private static int staticInt(String name) throws Exception {
        return ((Number) loaded("ichttt.mods.firstaid.FirstAid").getField(name).get(null)).intValue();
    }

    private static Pattern settingPattern(String key) {
        return Pattern.compile("(?<![A-Za-z0-9_])(\"?" + key + "\"?\\s*[:=]\\s*)(\"?)([A-Za-z0-9_.\\-]+)(\"?)");
    }

    private static String setting(Path config, String key) throws Exception {
        Matcher matcher = settingPattern(key).matcher(Files.readString(config));
        if (!matcher.find()) throw new AssertionError(key + " not in " + config);
        return matcher.group(3);
    }

    private static void editSetting(Path config, String key, String value) throws Exception {
        String text = Files.readString(config);
        Matcher matcher = settingPattern(key).matcher(text);
        if (!matcher.find()) throw new AssertionError(key + " not in " + config);
        // Keep the file's own spelling: Fabric writes enum names in lower case, the TOML configs in upper case.
        String old = matcher.group(3);
        if (old.equals(old.toLowerCase(Locale.ROOT)) && !old.equals(old.toUpperCase(Locale.ROOT))) value = value.toLowerCase(Locale.ROOT);
        text = text.substring(0, matcher.start()) + matcher.group(1) + matcher.group(2) + value + matcher.group(4) + text.substring(matcher.end());
        Files.writeString(config, text, StandardCharsets.UTF_8);
        results.add("EDIT " + config.getFileName() + ": " + key + " = " + value);
    }

    // ---------------------------------------------------------------- heart bar pixels

    private record Hearts(int red, int gold, boolean[] mask) {
        int diff(Hearts other) {
            int count = 0;
            for (int i = 0; i < Math.min(mask.length, other.mask.length); i++) if (mask[i] != other.mask[i]) count++;
            return count;
        }
    }

    private static Hearts hearts(String tag) throws Exception {
        sleep(1200);
        int[] gui = onMain(() -> {
            Object window = call(client, "getWindow");
            return new int[] {((Number) call(window, "getGuiScaledWidth")).intValue(), ((Number) call(window, "getGuiScaledHeight")).intValue()};
        });
        Path file = screenshot(tag);
        BufferedImage image = null;
        long end = System.currentTimeMillis() + 10_000;
        while (image == null && System.currentTimeMillis() < end) {
            try { if (Files.size(file) > 0) image = ImageIO.read(file.toFile()); } catch (Exception notYet) { }
            if (image == null) Thread.sleep(250);
        }
        if (image == null) throw new AssertionError("screenshot " + file + " was not written");
        double scale = image.getWidth() / (double) gui[0];
        // Vanilla's first heart row: x = width / 2 - 91, y = height - 39, 10 hearts 8 px apart, with room for the bounce.
        int x0 = (int) Math.floor((gui[0] / 2 - 91) * scale), x1 = (int) Math.ceil((gui[0] / 2 - 91 + 81) * scale);
        int y0 = (int) Math.floor((gui[1] - 39 - 3) * scale), y1 = (int) Math.ceil((gui[1] - 39 + 10) * scale);
        boolean[] mask = new boolean[(x1 - x0) * (y1 - y0)];
        int red = 0, gold = 0, index = 0;
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++, index++) {
                int rgb = image.getRGB(Math.min(x, image.getWidth() - 1), Math.min(y, image.getHeight() - 1));
                int r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                boolean isRed = r > 120 && r > g * 2 && r > b * 2;
                boolean isGold = r > 180 && g > 120 && b < 90 && !isRed;
                mask[index] = isRed;
                if (isRed) red++;
                if (isGold) gold++;
            }
        }
        return new Hearts(red, gold, mask);
    }

    private static Path screenshot(String tag) throws Exception {
        File directory = (File) field(client, "gameDirectory");
        Path file = directory.toPath().resolve("screenshots").resolve("settings-" + tag + ".png");
        Files.deleteIfExists(file);
        onMain(() -> {
            Class<?> screenshot = loaded("net.minecraft.client.Screenshot");
            for (Method method : screenshot.getMethods()) {
                Class<?>[] types = method.getParameterTypes();
                if (method.getName().equals("grab") && types.length >= 4 && types[0] == File.class && types[1] == String.class) {
                    Object[] args = new Object[types.length];
                    args[0] = directory;
                    args[1] = file.getFileName().toString();
                    args[2] = renderTarget(types[2]);
                    for (int i = 3; i < types.length; i++) {
                        args[i] = types[i] == int.class ? (Object) 1 : (java.util.function.Consumer<Object>) message -> { };
                    }
                    method.invoke(null, args);
                    return null;
                }
            }
            throw new IllegalStateException("no Screenshot.grab overload");
        });
        results.add("SHOT settings-" + tag);
        return file;
    }

    private static Object renderTarget(Class<?> type) throws Exception {
        for (Object owner : new Object[] {client, field(client, "gameRenderer")}) {
            for (Method method : allMethods(owner.getClass())) {
                if (method.getParameterCount() == 0 && type.isAssignableFrom(method.getReturnType())
                        && !Modifier.isStatic(method.getModifiers())) {
                    method.setAccessible(true);
                    Object target = method.invoke(owner);
                    if (target != null) return target;
                }
            }
        }
        throw new IllegalStateException("no " + type.getName() + " on Minecraft or GameRenderer");
    }

    // ---------------------------------------------------------------- screens

    private static void dismissKnockdownNotice() throws Exception {
        dismissKnockdownNotice(20_000);
    }

    private static void dismissKnockdownNotice(long timeoutMillis) throws Exception {
        long end = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < end) {
            if (onMain(() -> { Object s = screen(); return s != null && s.getClass().getName().endsWith("KnockdownNoticeScreen"); })) {
                onMain(() -> {
                    for (Object child : (List<?>) call(screen(), "children")) {
                        if (hasSuperclass(child.getClass(), "AbstractButton")) {
                            for (Method method : allMethods(child.getClass())) {
                                if (method.getName().equals("onPress")) {
                                    method.setAccessible(true);
                                    method.invoke(child, new Object[method.getParameterCount()]);
                                    return null;
                                }
                            }
                        }
                    }
                    return null;
                });
                results.add("RUN confirmed the knockdown notice");
                sleep(1000);
                return;
            }
            Thread.sleep(250);
        }
    }

    private static void join(String target) throws Exception {
        waitFor("title screen ready", 240, () -> {
            Object screen = screen();
            return overlay() == null && screen != null && screen.getClass().getName().endsWith("TitleScreen");
        });
        onMain(() -> {
            Object title = screen();
            Object flows = call(client, "createWorldOpenFlows");
            try {
                call(flows, "openWorld", target.substring(3), (Runnable) () -> { });
            } catch (NoSuchMethodException e) {
                call(flows, "loadLevel", title, target.substring(3));
            }
            return null;
        });
        results.add("RUN join " + target);
    }

    private static Object overlay() {
        try {
            try { return call(client, "getOverlay"); }
            catch (NoSuchMethodException e) { return call(minecraftClass.getField("gui").get(client), "overlay"); }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object screen() {
        try {
            try { return minecraftClass.getField("screen").get(client); }
            catch (NoSuchFieldException e) { return call(minecraftClass.getField("gui").get(client), "screen"); }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- helpers

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        results.add("PASS " + message);
    }

    private static void waitFor(String what, int seconds, BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            Boolean ok = onMain(condition::getAsBoolean);
            if (ok) return;
            Thread.sleep(250);
        }
        throw new AssertionError("timed out waiting for " + what);
    }

    private static <T> T onMain(Callable<T> action) throws Exception {
        CompletableFuture<T> future = new CompletableFuture<>();
        minecraftClass.getMethod("execute", Runnable.class).invoke(client, (Runnable) () -> {
            try { future.complete(action.call()); } catch (Throwable error) { future.completeExceptionally(error); }
        });
        return future.get(30, TimeUnit.SECONDS);
    }

    private static <T> T onServer(Callable<T> action) throws Exception {
        return onServer(action, false);
    }

    private static <T> T onServer(Callable<T> action, boolean allowNull) throws Exception {
        CompletableFuture<T> future = new CompletableFuture<>();
        call(server, "execute", (Runnable) () -> {
            try { future.complete(action.call()); } catch (Throwable error) { future.completeExceptionally(error); }
        });
        T value = future.get(30, TimeUnit.SECONDS);
        if (value == null && !allowNull) throw new IllegalStateException("server task returned no value");
        return value;
    }

    /** Polls on the probe thread; the condition hops to the client or server thread itself. */
    private static void waitUntil(String what, int seconds, Callable<Boolean> condition) throws Exception {
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (System.currentTimeMillis() < end) {
            if (condition.call()) return;
            Thread.sleep(250);
        }
        throw new AssertionError("timed out waiting for " + what);
    }

    private static Class<?> loaded(String name) {
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (type.getName().equals(name)) return type;
        }
        try { return client.getClass().getClassLoader().loadClass(name); }
        catch (ClassNotFoundException e) { throw new IllegalStateException(name + " is not loaded", e); }
    }

    private static Object field(Object target, String name) {
        try { return target.getClass().getField(name).get(target); }
        catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    private static Object call(Object target, String name, Object... args) throws Exception {
        for (Method method : allMethods(target.getClass())) {
            if (method.getName().equals(name) && method.getParameterCount() == args.length && accepts(method, args)) {
                method.setAccessible(true);
                try { return method.invoke(target, args); }
                catch (InvocationTargetException e) { throw e.getCause() instanceof Exception cause ? cause : e; }
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name + "/" + args.length);
    }

    private static boolean accepts(Method method, Object[] args) {
        Class<?>[] types = method.getParameterTypes();
        for (int i = 0; i < args.length; i++) {
            if (args[i] != null && !wrap(types[i]).isInstance(args[i])) return false;
        }
        return true;
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) return type;
        return type == boolean.class ? Boolean.class : type == int.class ? Integer.class : type == float.class ? Float.class
                : type == double.class ? Double.class : type == long.class ? Long.class : Object.class;
    }

    private static List<Method> allMethods(Class<?> type) {
        List<Method> methods = new ArrayList<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            methods.addAll(Arrays.asList(current.getDeclaredMethods()));
            for (Class<?> iface : current.getInterfaces()) methods.addAll(Arrays.asList(iface.getMethods()));
        }
        return methods;
    }

    private static List<Field> allFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) fields.addAll(Arrays.asList(current.getDeclaredFields()));
        return fields;
    }

    private static boolean hasSuperclass(Class<?> type, String simpleName) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getSimpleName().equals(simpleName)) return true;
        }
        return false;
    }

    private static void sleep(long millis) throws InterruptedException {
        Thread.sleep(millis);
    }

    private static String stack(Throwable error) {
        StringBuilder builder = new StringBuilder();
        for (StackTraceElement element : error.getStackTrace()) builder.append("  at ").append(element).append('\n');
        if (error.getCause() != null) builder.append("caused by ").append(error.getCause()).append('\n').append(stack(error.getCause()));
        return builder.toString();
    }
}
