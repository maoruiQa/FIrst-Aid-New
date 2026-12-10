"""Health-bar modes, /firstaid hud and sounds commands (real Brigadier), duplicate-death guard and config reload wiring:
python tools/check_client_settings.py."""
from pathlib import Path
import json
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
MODULES = ("forge1.20.1", "fabric1.21.1", "neoforge1.21.1", "fabric26.2",
           "neoforge26.2", "fabric26.3", "neoforge26.3",
           "fabric26.4", "neoforge26.4")
SHARED = ("client/gui/HealthBarLayout.java", "client/ClientSettingsCommands.java", "client/util/ArmorTooltipHelper.java")


def client_root(module):
    return ROOT / module / ("src/client/java" if module.startswith("fabric") else "src/main/java") / "ichttt/mods/firstaid"


def main_root(module):
    return ROOT / module / "src/main/java/ichttt/mods/firstaid"


def body(source):
    # License headers differ per loader line; the code itself must not.
    return source[source.index("package "):].replace("\r\n", "\n")


def method(source, signature):
    start = source.index(signature)
    end = source.index("{", start) + 1
    depth = 1
    while depth:
        depth += (source[end] == "{") - (source[end] == "}")
        end += 1
    return source[start:end]


def read(path):
    return path.read_text(encoding="utf-8")


reference = {}
lang_keys = set()
for module in MODULES:
    client, common = client_root(module), main_root(module)
    for name in SHARED:
        code = body(read(client / name))
        assert reference.setdefault(name, code) == code, f"{module}: {name} drifted from {MODULES[0]}"
    commands = read(client / "client/ClientSettingsCommands.java")
    lang_keys |= set(re.findall(r'"(firstaid\.[a-z_.]+)"', commands))

    mixins = json.loads(read(ROOT / module / "src/main/resources/firstaid.mixins.json"))
    assert "ServerPlayerDeathMixin" in mixins["mixins"], module
    death = read(common / "mixin/ServerPlayerDeathMixin.java")
    assert '@Inject(method = "die", at = @At("HEAD"), cancellable = true)' in death, module
    guard = method(death, "private void firstaid$preventDuplicateDeath(")
    assert "isDeadOrDying()" in guard and guard.index("ci.cancel();") < guard.index("= true;"), module
    reset = method(death, "private void firstaid$resetDeathState(")
    assert '@Inject(method = "tick", at = @At("HEAD"))' in death and "!((ServerPlayer)(Object)this).isDeadOrDying()" in reset.replace(" ", ""), module
    assert "= false;" in reset, module

    tinnitus = read(client / "client/TinnitusCommands.java")
    assert "ClientSettingsCommands.hud(" in tinnitus and "ClientSettingsCommands.sounds(" in tinnitus, module
    handler = read(client / "client/ClientEventHandler.java")
    assert '"firstaid.login.hud"' in handler and "ArmorTooltipHelper.apply(" in handler, module
    if module.startswith("fabric"):
        assert "ClientSettingsCommands.BRANCHES" in tinnitus and "isClientBranch(remaining)" in tinnitus, module
        assert "client.GuiMixin" in mixins["client"], module
        config = read(common / "FirstAidConfig.java")
        assert "public static boolean reloadClientIfChanged()" in config and "public static boolean reloadServerIfChanged()" in config, module
        assert "FirstAidConfig.reloadClientIfChanged()" in handler, module
        events = read(common / "common/EventHandler.java")
        check = method(events, "private static void checkConfigFiles(")
        assert "ServerTickEvents.END_SERVER_TICK.register(EventHandler::checkConfigFiles)" in events and "FirstAidConfig.reloadServerIfChanged()" in check, module
        refresh = method(events, "private static void onServerConfigFileChanged(")
        assert "FirstAidNetworking.sendServerConfig(" in refresh and "refreshMaxHealth(" in refresh, module
    else:
        assert "client.HudHeartsMixin" in mixins["client"], module
        config = read(common / "FirstAidConfig.java")
        tick = method(config, "public static boolean tickServerConfig()")
        assert "applyCommandSettings();" in tick, module
        events = read(common / "common/EventHandler.java")
        assert "FirstAidConfig.tickServerConfig()" in events and "onServerConfigReloaded(" in events, module
        refresh = method(events, "private static void onServerConfigReloaded(")
        assert "syncDamageModel(" in refresh and "refreshMaxHealth(" in refresh, module
        assert ("MessageSyncCommandSettings.current()" in refresh) or ("syncCommandSettings(" in refresh), module

lang_keys |= {"firstaid.login.hud", "firstaid.command.tinnitus.on", "firstaid.command.tinnitus.off"}
for module in MODULES:
    for lang in ("en_us", "zh_cn"):
        table = json.loads(read(ROOT / module / f"src/main/resources/assets/firstaid/lang/{lang}.json"))
        missing = sorted(key for key in lang_keys if key not in table)
        assert not missing, f"{module} {lang}: missing {missing}"
print(f"PASS static: shared sources identical, death guard, hud/sounds commands, HUD mixins, config reload and {len(lang_keys)} lang keys in {len(MODULES)} modules")


def strip(source, cls):
    source = body(source)
    return source[source.index(f"public final class {cls}"):].replace(f"public final class {cls}", f"static final class {cls}", 1)


STUBS = r"""
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    enum ChatFormatting { GOLD, AQUA, GREEN, GRAY }
    static final class TinnitusSoundController { static int clears; static void clear() { clears++; } }
    static final class Component {
        final String key; final Object[] args;
        Component(String key, Object[] args) { this.key = key; this.args = args; }
        static Component translatable(String key, Object... args) { return new Component(key, args); }
        static Component literal(String text) { return new Component("#" + text, new Object[0]); }
        Component withStyle(ChatFormatting style) { return this; }
    }
    static final class FirstAidConfig {
        static int saves;
        static Client CLIENT = new Client();
        static void saveClient() { saves++; }
        static final class ConfigValue<T> {
            T value; final T def;
            ConfigValue(T def) { this.value = def; this.def = def; }
            T get() { return value; } void set(T value) { this.value = value; } T getDefault() { return def; }
        }
        static final class Client {
            enum VanillaHealthbarMode { NORMAL, HIGHLIGHT_CRITICAL_PATH, HIDE }
            enum OverlayMode { OFF, NUMBERS, HEARTS, PLAYER_MODEL, PLAYER_MODEL_4_COLORS }
            enum Position { TOP_LEFT, TOP_RIGHT, BOTTOM_RIGHT, BOTTOM_LEFT }
            enum TooltipMode { REPLACE, APPEND, NONE }
            final ConfigValue<VanillaHealthbarMode> vanillaHealthBarMode = new ConfigValue<>(VanillaHealthbarMode.HIDE);
            final ConfigValue<OverlayMode> overlayMode = new ConfigValue<>(OverlayMode.PLAYER_MODEL);
            final ConfigValue<Position> pos = new ConfigValue<>(Position.TOP_LEFT);
            final ConfigValue<TooltipMode> armorTooltipMode = new ConfigValue<>(TooltipMode.REPLACE);
            final ConfigValue<Integer> xOffset = new ConfigValue<>(0), yOffset = new ConfigValue<>(1), alpha = new ConfigValue<>(50);
            final ConfigValue<Integer> visibleDurationTicks = new ConfigValue<>(-1);
            final ConfigValue<Boolean> flash = new ConfigValue<>(true), hidePlayerModelIndicators = new ConfigValue<>(true);
            final ConfigValue<Boolean> enableEasterEggs = new ConfigValue<>(true), enableSounds = new ConfigValue<>(true);
        }
    }
"""

TESTS = r"""
    CommandDispatcher<List<Component>> dispatcher = new CommandDispatcher<>();
    dispatcher.register(LiteralArgumentBuilder.<List<Component>>literal("firstaid")
            .then(ClientSettingsCommands.hud(List::add)).then(ClientSettingsCommands.sounds(List::add)));
    FirstAidConfig.Client c = FirstAidConfig.CLIENT;
    List<Component> out = new ArrayList<>();
    dispatcher.execute("firstaid hud", out);
    check(out.size() == 6 && out.get(0).key.equals("firstaid.command.hud.header") && FirstAidConfig.saves == 0);
    check(out.get(1).key.equals("firstaid.command.hud.healthbar") && ((Component) out.get(1).args[0]).key.equals("#hide"));
    String[][] modes = {{"normal", "NORMAL"}, {"highlight_critical_path", "HIGHLIGHT_CRITICAL_PATH"}, {"hide", "HIDE"}};
    int saves = 0;
    for (String[] mode : modes) {
        out.clear();
        dispatcher.execute("firstaid hud healthbar " + mode[0], out);
        check(c.vanillaHealthBarMode.get().name().equals(mode[1]) && FirstAidConfig.saves == ++saves && out.size() == 6);
    }
    dispatcher.execute("firstaid hud overlay player_model_4_colors", out);
    dispatcher.execute("firstaid hud position bottom_left", out);
    dispatcher.execute("firstaid hud armortooltip append", out);
    dispatcher.execute("firstaid hud offset -5 12", out);
    dispatcher.execute("firstaid hud alpha 150", out);
    dispatcher.execute("firstaid hud duration 600", out);
    dispatcher.execute("firstaid hud flash off", out);
    dispatcher.execute("firstaid hud indicators on", out);
    dispatcher.execute("firstaid hud eastereggs off", out);
    dispatcher.execute("firstaid sounds off", out);
    check(c.overlayMode.get() == FirstAidConfig.Client.OverlayMode.PLAYER_MODEL_4_COLORS && c.pos.get() == FirstAidConfig.Client.Position.BOTTOM_LEFT);
    check(c.armorTooltipMode.get() == FirstAidConfig.Client.TooltipMode.APPEND && c.xOffset.get() == -5 && c.yOffset.get() == 12);
    check(c.alpha.get() == 150 && c.visibleDurationTicks.get() == 600 && !c.flash.get() && !c.hidePlayerModelIndicators.get());
    check(!c.enableEasterEggs.get() && !c.enableSounds.get() && TinnitusSoundController.clears == 1 && FirstAidConfig.saves == saves + 10);
    for (String bad : new String[]{"firstaid hud alpha 201", "firstaid hud duration -2", "firstaid hud healthbar bogus", "firstaid hud offset 1", "firstaid hud flash maybe"}) {
        try { dispatcher.execute(bad, out); throw new AssertionError(bad); } catch (CommandSyntaxException expected) { }
    }
    out.clear();
    dispatcher.execute("firstaid hud reset", out);
    check(out.get(0).key.equals("firstaid.command.hud.reset") && out.size() == 7);
    check(c.vanillaHealthBarMode.get() == c.vanillaHealthBarMode.getDefault() && c.overlayMode.get() == c.overlayMode.getDefault() && c.pos.get() == c.pos.getDefault());
    check(c.armorTooltipMode.get() == c.armorTooltipMode.getDefault() && c.xOffset.get() == 0 && c.yOffset.get() == 1 && c.alpha.get() == 50);
    check(c.visibleDurationTicks.get() == -1 && c.flash.get() && c.hidePlayerModelIndicators.get() && c.enableEasterEggs.get() && !c.enableSounds.get());
    System.out.println("PASS commands: show, every healthbar/overlay/position/tooltip value, offset, ranges, toggles, sounds, reset and saves");

    // Vanilla layout: 20 max, 13 health, 3 absorption -> 12 containers, 2 gold (last half), 7 red (last half).
    List<HealthBarLayout.Heart> hearts = HealthBarLayout.layout(10, 100, 10, -1, 20, 13, 13, 3, false, 0, () -> 1);
    check(hearts.size() == 21 && count(hearts, HealthBarLayout.Kind.CONTAINER) == 12 && count(hearts, HealthBarLayout.Kind.ABSORBING) == 2);
    check(count(hearts, HealthBarLayout.Kind.HEALTH) == 7 && hearts.stream().noneMatch(HealthBarLayout.Heart::critical));
    HealthBarLayout.Heart firstGold = hearts.get(1), lastRed = find(hearts, HealthBarLayout.Kind.HEALTH, 58, 100);
    check(firstGold.kind() == HealthBarLayout.Kind.ABSORBING && firstGold.half() && firstGold.x() == 18 && firstGold.y() == 90);
    check(lastRed.half() && lastRed.x() == 58 && lastRed.y() == 100);
    // Low health jitters every heart; the regenerating heart is lifted by two pixels.
    hearts = HealthBarLayout.layout(10, 100, 10, 2, 20, 3, 3, 0, false, 0, () -> 1);
    for (HealthBarLayout.Heart heart : hearts) {
        check(heart.y() == 101 - (heart.x() == 26 ? 2 : 0));
    }
    // Critical path: the hearts covering the weakest critical part are flagged, blinking hearts too.
    hearts = HealthBarLayout.layout(0, 0, 10, -1, 20, 13, 15, 0, true, 5, () -> 0);
    check(count(hearts, HealthBarLayout.Kind.BLINKING_HEALTH) == 8 && find(hearts, HealthBarLayout.Kind.BLINKING_HEALTH, 56, 0).half());
    for (HealthBarLayout.Heart heart : hearts) {
        boolean red = heart.kind() == HealthBarLayout.Kind.HEALTH || heart.kind() == HealthBarLayout.Kind.BLINKING_HEALTH;
        check(heart.critical() == (red && heart.x() / 8 < 3));
    }
    check(HealthBarLayout.criticalHalfHearts(2, 20, 20, 13) == 2 && HealthBarLayout.criticalHalfHearts(1.5F, 20, 40, 30) == 3);
    check(HealthBarLayout.criticalHalfHearts(30, 20, 20, 13) == 13 && HealthBarLayout.criticalHalfHearts(-1, 20, 20, 13) == 0);
    check(HealthBarLayout.criticalHalfHearts(Float.POSITIVE_INFINITY, 20, 20, 13) == 0 && HealthBarLayout.criticalHalfHearts(2, 0, 20, 13) == 0);
    // Rows stack upwards by rowHeight.
    hearts = HealthBarLayout.layout(0, 50, 7, -1, 40, 40, 40, 0, false, 0, () -> 0);
    check(find(hearts, HealthBarLayout.Kind.HEALTH, 72, 43) != null && find(hearts, HealthBarLayout.Kind.HEALTH, 0, 50) != null);
    System.out.println("PASS health bar layout: vanilla containers/gold/red hearts, halves, jitter, regen lift, rows and critical-path flags");
"""

HELPERS = r"""
    static long count(List<HealthBarLayout.Heart> hearts, HealthBarLayout.Kind kind) {
        return hearts.stream().filter(h -> h.kind() == kind).count();
    }
    static HealthBarLayout.Heart find(List<HealthBarLayout.Heart> hearts, HealthBarLayout.Kind kind, int x, int y) {
        return hearts.stream().filter(h -> h.kind() == kind && h.x() == x && h.y() == y).findFirst().orElseThrow();
    }
"""

gradle_homes = [Path.home() / ".gradle", Path("D:/Android/gradle-home")]
brigadier = next(jar for home in gradle_homes for jar in (home / "caches/modules-2/files-2.1/com.mojang/brigadier").rglob("brigadier-1.3.1*.jar")
                 if "sources" not in jar.name)
first = MODULES[0]
classes = strip(read(client_root(first) / "client/gui/HealthBarLayout.java"), "HealthBarLayout")
classes += strip(read(client_root(first) / "client/ClientSettingsCommands.java"), "ClientSettingsCommands")
source = ("import java.util.*; import java.util.function.*; import com.mojang.brigadier.*; import com.mojang.brigadier.arguments.*;"
          " import com.mojang.brigadier.builder.*; import com.mojang.brigadier.context.*; import com.mojang.brigadier.exceptions.*;"
          " public class ClientSettingsCheck {" + STUBS + classes + HELPERS
          + "public static void main(String[] args) throws Exception {" + TESTS + "}}")
with tempfile.TemporaryDirectory(prefix="firstaid-client-settings-") as directory:
    path = Path(directory) / "ClientSettingsCheck.java"
    path.write_text(source, encoding="utf-8")
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", str(brigadier), "-d", directory, str(path)], check=True)
    subprocess.run(["java", "-cp", directory + ";" + str(brigadier), "ClientSettingsCheck"], check=True)
