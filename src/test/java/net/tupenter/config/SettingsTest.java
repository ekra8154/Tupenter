package net.tupenter.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * /tupenter settings reads and writes the config through {@link Settings}, so
 * these hold the registry to the config: every field is either a setting or
 * listed as deliberately not one, every value the command offers really
 * stores and survives a save and load, and every setting has its words.
 */
class SettingsTest {

    private TupenterConfig saved;
    private Runnable savedReset;

    @BeforeEach
    void isolate(@TempDir Path directory) {
        saved = TupenterConfig.INSTANCE;
        savedReset = Settings.historyReset;
        TupenterConfig.configDirectory = directory;
        TupenterConfig.INSTANCE = new TupenterConfig();
    }

    @AfterEach
    void restore() {
        TupenterConfig.INSTANCE = saved;
        TupenterConfig.configDirectory = null;
        Settings.historyReset = savedReset;
    }

    @Test
    void everyConfigFieldIsASettingOrSaysWhyNot() {
        Set<String> covered = new HashSet<>();
        for (Settings.Setting setting : Settings.all()) {
            for (String field : setting.fields()) {
                assertTrue(covered.add(field), field + " belongs to two settings");
                assertFalse(Settings.NOT_SETTINGS.containsKey(field), field + " is a setting AND listed as not one");
            }
        }
        Set<String> fields = new HashSet<>();
        for (Field field : TupenterConfig.class.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || !Modifier.isPublic(field.getModifiers())) {
                continue;
            }
            fields.add(field.getName());
            assertTrue(covered.contains(field.getName()) || Settings.NOT_SETTINGS.containsKey(field.getName()),
                    "config field " + field.getName() + " is neither a /tupenter settings entry nor in "
                            + "Settings.NOT_SETTINGS: add it to one of them");
        }
        for (String name : covered) {
            assertTrue(fields.contains(name), "a setting points at " + name + ", which isn't a config field");
        }
        for (String name : Settings.NOT_SETTINGS.keySet()) {
            assertTrue(fields.contains(name), "NOT_SETTINGS lists " + name + ", which isn't a config field");
        }
    }

    @Test
    void everySettingHasALabelAndADescription() throws Exception {
        JsonObject lang;
        try (InputStreamReader reader = new InputStreamReader(
                SettingsTest.class.getResourceAsStream("/assets/tupenter/lang/en_us.json"), StandardCharsets.UTF_8)) {
            lang = JsonParser.parseReader(reader).getAsJsonObject();
        }
        for (Settings.Setting setting : Settings.all()) {
            assertTrue(lang.has(setting.labelKey()), "no " + setting.labelKey() + " in en_us.json");
            assertTrue(lang.has(setting.tooltipKey()), "no " + setting.tooltipKey() + " in en_us.json");
        }
        for (Settings.Section section : Settings.Section.values()) {
            assertTrue(lang.has(section.tabKey), section.tabKey);
            if (section.sectionKey != null) {
                assertTrue(lang.has(section.sectionKey), section.sectionKey);
            }
        }
    }

    @Test
    void namesAreTheirOwnCommandWords() {
        for (Settings.Setting setting : Settings.all()) {
            assertTrue(setting.name().matches("[a-z][a-z0-9_]*"), setting.name());
            assertEquals(setting, Settings.byName(setting.name().toUpperCase()), "names are case-insensitive");
        }
        assertEquals(null, Settings.byName("no_such_setting"));
    }

    /** Every value Tab offers is accepted, stored, read back the same and still there after a save and load. */
    @Test
    void everyOfferedValueStoresAndSurvivesAReload() {
        for (Settings.Setting setting : Settings.all()) {
            assertEquals(setting.defaultValue(), setting.parse(setting.defaultValue()),
                    setting.name() + ": the default reads back as itself");
            for (String value : setting.suggestions()) {
                TupenterConfig.INSTANCE = new TupenterConfig();
                String canonical = setting.parse(value);
                assertEquals(value, canonical, setting.name() + " offers " + value + " in its own spelling");
                setting.set(TupenterConfig.INSTANCE, canonical);
                assertEquals(value, setting.get(TupenterConfig.INSTANCE), setting.name() + " = " + value);
                TupenterConfig.save();
                TupenterConfig.INSTANCE = new TupenterConfig();
                TupenterConfig.load();
                assertEquals(value, setting.get(TupenterConfig.INSTANCE),
                        setting.name() + " = " + value + " survives a reload (load() must not clamp it away)");
            }
        }
    }

    @Test
    void valuesAreReadForgivingly() {
        Settings.Setting brackets = Settings.byName("auto_close_brackets");
        assertEquals("true", brackets.parse("ON"));
        assertEquals("false", brackets.parse(" no "));
        assertEquals("toggle", Settings.byName("resend_mode").parse("TOGGLE"));
        assertEquals("3/tick", Settings.byName("resend_speed").parse("3 / ticks"));
        assertEquals("1/4ticks", Settings.byName("resend_speed").parse("1/4tick"));
        assertEquals("1/tick", Settings.byName("resend_speed").parse("1/1ticks"));
        assertEquals("1/7ticks", Settings.byName("resend_speed").parse("1/7ticks"), "between slider stops is fine");
    }

    @Test
    void badValuesSayWhatTheSettingTakes() {
        IllegalArgumentException bool = assertThrows(IllegalArgumentException.class,
                () -> Settings.byName("chat_selection").parse("maybe"));
        assertTrue(bool.getMessage().contains("true or false"), bool.getMessage());

        IllegalArgumentException range = assertThrows(IllegalArgumentException.class,
                () -> Settings.byName("chat_input_length").parse("100"));
        assertTrue(range.getMessage().contains("256 to 32766"), range.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Settings.byName("chat_input_length").parse("lots"));

        IllegalArgumentException choice = assertThrows(IllegalArgumentException.class,
                () -> Settings.byName("resend_mode").parse("sometimes"));
        assertTrue(choice.getMessage().contains("press_and_hold, toggle, off"), choice.getMessage());

        IllegalArgumentException speed = assertThrows(IllegalArgumentException.class,
                () -> Settings.byName("resend_speed").parse("fast"));
        assertTrue(speed.getMessage().contains("3/tick"), speed.getMessage());
        assertThrows(IllegalArgumentException.class, () -> Settings.byName("resend_speed").parse("21/tick"), "past the slider");
        assertThrows(IllegalArgumentException.class, () -> Settings.byName("resend_speed").parse("1/201ticks"));
        assertThrows(IllegalArgumentException.class, () -> Settings.byName("resend_speed").parse("0/tick"));
    }

    @Test
    void defaultsAreTheConfigsOwn() {
        assertEquals("press_and_hold", Settings.byName("resend_mode").defaultValue());
        assertEquals("1/tick", Settings.byName("resend_speed").defaultValue(), "an unset speed runs once a tick");
        assertEquals("48", Settings.byName("max_commands_per_tick").defaultValue());
        assertEquals("1000", Settings.byName("chat_input_length").defaultValue());
        assertEquals("false", Settings.byName("tick_scripts_enabled").defaultValue(), "tick scripts stay opt-in");
    }

    @Test
    void pauseTrackingIsTheInverseOfWhatsStored() {
        Settings.Setting pause = Settings.byName("pause_tracking");
        pause.set(TupenterConfig.INSTANCE, "false");
        assertTrue(TupenterConfig.INSTANCE.updateInToggle);
        pause.set(TupenterConfig.INSTANCE, "true");
        assertFalse(TupenterConfig.INSTANCE.updateInToggle);
        assertEquals("true", pause.get(TupenterConfig.INSTANCE));
    }

    @Test
    void historyIsThrownAwayExactlyWhenTheScreenOrKeybindWould() {
        int[] resets = {0};
        Settings.historyReset = () -> resets[0]++;
        Settings.Setting filter = Settings.byName("resend_filter");

        filter.set(TupenterConfig.INSTANCE, "both"); // unchanged
        assertEquals(0, resets[0]);
        filter.set(TupenterConfig.INSTANCE, "chat_only"); // one history kind to another
        assertEquals(1, resets[0]);
        filter.set(TupenterConfig.INSTANCE, "permanent_messages"); // presets keep no history
        filter.set(TupenterConfig.INSTANCE, "commands_only");
        assertEquals(1, resets[0], "to and from the presets leaves history alone, as the screen does");

        Settings.Setting tracking = Settings.byName("record_history");
        tracking.set(TupenterConfig.INSTANCE, "false");
        assertEquals(1, resets[0], "switching off keeps the history");
        tracking.set(TupenterConfig.INSTANCE, "true");
        assertEquals(2, resets[0], "switching back on starts fresh, as the keybind does");
    }

    @Test
    void sectionsComeInScreenOrder() {
        List<Settings.Setting> all = Settings.all();
        int last = -1;
        for (Settings.Setting setting : all) {
            assertTrue(setting.section().ordinal() >= last, setting.name() + " is listed out of its tab's order");
            last = setting.section().ordinal();
            assertNotNull(setting.section().menuArg);
        }
    }
}
