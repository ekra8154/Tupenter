package net.tupenter.config;

import net.tupenter.script.NumberMathMode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Every Tupenter setting /tupenter settings can read and change: its name,
 * what values it takes, and where it lives on the settings screen.
 *
 * <p>A setting's name is its lang key suffix (option.tupenter.&lt;name&gt; is
 * the label, tooltip.tupenter.&lt;name&gt; the description), so the command
 * shows exactly the words the screen does. Limits match the screen's.
 *
 * <p>Values go in and out as text in one canonical spelling: true/false,
 * an option name in lower case, a whole number, or a Resend Speed like
 * 3/tick. No Minecraft classes, so all of it can be tested directly.
 */
public final class Settings {

    /** Where a setting sits on the screen: a tab, and maybe a section inside it. */
    public enum Section {
        GENERAL("category.tupenter.general", null, ""),
        BEHAVIOR("category.tupenter.general", "subcategory.tupenter.behavior", ""),
        ADVANCED("category.tupenter.general", "subcategory.tupenter.advanced", ""),
        PRESETS("category.tupenter.general", "subcategory.tupenter.preset_commands", ""),
        SCRIPTING("category.tupenter.scripting", null, "scripting"),
        LIMITS("category.tupenter.scripting", "subcategory.tupenter.script_limits", "scripting"),
        SCRIPTS("category.tupenter.scripts", null, "scripts");

        public final String tabKey;
        /** The collapsible section inside the tab, or null for the tab's own top level. */
        public final String sectionKey;
        /** What /tupenter menu takes to open this tab ("" = the first one). */
        public final String menuArg;

        Section(String tabKey, String sectionKey, String menuArg) {
            this.tabKey = tabKey;
            this.sectionKey = sectionKey;
            this.menuArg = menuArg;
        }
    }

    public enum Kind { BOOLEAN, NUMBER, CHOICE, SPEED }

    public static final class Setting {
        private final String name;
        private final Section section;
        private final Kind kind;
        private final List<String> fields;
        private final int min;
        private final int max;
        private final List<String> choices;
        private final Function<TupenterConfig, String> reader;
        private final BiConsumer<TupenterConfig, String> writer;

        private Setting(String name, Section section, Kind kind, List<String> fields, int min, int max,
                        List<String> choices, Function<TupenterConfig, String> reader,
                        BiConsumer<TupenterConfig, String> writer) {
            this.name = name;
            this.section = section;
            this.kind = kind;
            this.fields = fields;
            this.min = min;
            this.max = max;
            this.choices = choices;
            this.reader = reader;
            this.writer = writer;
        }

        public String name() {
            return name;
        }

        public Section section() {
            return section;
        }

        public Kind kind() {
            return kind;
        }

        /** The TupenterConfig fields this setting reads and writes. */
        public List<String> fields() {
            return fields;
        }

        public String labelKey() {
            return "option.tupenter." + name;
        }

        public String tooltipKey() {
            return "tooltip.tupenter." + name;
        }

        public String get(TupenterConfig config) {
            return reader.apply(config);
        }

        public String defaultValue() {
            return reader.apply(new TupenterConfig());
        }

        /**
         * {@code input} in the canonical spelling, or an IllegalArgumentException
         * whose message says what this setting takes.
         */
        public String parse(String input) {
            String s = input.trim().toLowerCase(Locale.ROOT);
            switch (kind) {
                case BOOLEAN -> {
                    switch (s) {
                        case "true", "on", "yes" -> {
                            return "true";
                        }
                        case "false", "off", "no" -> {
                            return "false";
                        }
                        default -> throw new IllegalArgumentException(name + " is true or false");
                    }
                }
                case NUMBER -> {
                    int value;
                    try {
                        value = Integer.parseInt(s);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException(name + " is a whole number, " + allowed());
                    }
                    if (value < min || value > max) {
                        throw new IllegalArgumentException(name + " goes from " + allowed());
                    }
                    return String.valueOf(value);
                }
                case CHOICE -> {
                    if (choices.contains(s)) {
                        return s;
                    }
                    throw new IllegalArgumentException(name + " is one of: " + allowed());
                }
                case SPEED -> {
                    Integer speed = ResendSpeed.parse(s);
                    if (speed == null) {
                        throw new IllegalArgumentException(name + " is written like 3/tick (3 per tick) or "
                                + "1/4ticks (1 every 4 ticks), from " + allowed());
                    }
                    return ResendSpeed.text(speed);
                }
                default -> throw new IllegalStateException(kind.toString());
            }
        }

        /** Store {@code canonical} (from {@link #parse}) into {@code config}. */
        public void set(TupenterConfig config, String canonical) {
            writer.accept(config, canonical);
        }

        /** What Tab offers after the name, in a sensible order (the slider's, for speeds). */
        public List<String> suggestions() {
            return switch (kind) {
                case BOOLEAN -> List.of("true", "false");
                case CHOICE -> choices;
                case SPEED -> {
                    List<String> out = new ArrayList<>();
                    for (int step : ResendSpeed.STEPS) {
                        out.add(ResendSpeed.text(step));
                    }
                    yield out;
                }
                case NUMBER -> {
                    List<String> out = new ArrayList<>(List.of(String.valueOf(min), defaultValue(), String.valueOf(max)));
                    yield out.stream().distinct().toList();
                }
            };
        }

        /** The values in words: "true or false", "256 to 32766", "off, on, dynamic". */
        public String allowed() {
            return switch (kind) {
                case BOOLEAN -> "true or false";
                case NUMBER -> min + " to " + max;
                case CHOICE -> String.join(", ", choices);
                case SPEED -> ResendSpeed.text(ResendSpeed.SLOWEST) + " to " + ResendSpeed.text(ResendSpeed.FASTEST);
            };
        }

        /** A short shape for the command's usage line: "true|false", "256..32766", "value". */
        public String usage() {
            return switch (kind) {
                case BOOLEAN -> "true|false";
                case NUMBER -> min + ".." + max;
                case CHOICE -> "option";
                case SPEED -> "speed";
            };
        }
    }

    /**
     * Runs when a change throws the recorded resend history away (the screen
     * does the same for Resend Filter, the keybind for Message Tracking).
     * The client points it at its history; tests leave it a no-op.
     */
    public static Runnable historyReset = () -> { };

    private static final Map<String, Setting> BY_NAME = new LinkedHashMap<>();

    static {
        // in screen order, tab by tab
        choice("resend_mode", Section.GENERAL, "resendMode", TupenterConfig.ResendMode.class,
                c -> c.resendMode, (c, v) -> c.resendMode = v);
        add(new Setting("resend_filter", Section.GENERAL, Kind.CHOICE, List.of("resendFilter"), 0, 0,
                names(TupenterConfig.ResendFilter.class),
                c -> lower(c.resendFilter),
                (c, v) -> {
                    TupenterConfig.ResendFilter next = TupenterConfig.ResendFilter.valueOf(v.toUpperCase(Locale.ROOT));
                    // switching between two history-based filters starts the history over
                    boolean wasHistory = c.resendFilter != TupenterConfig.ResendFilter.PERMANENT_MESSAGES;
                    boolean isHistory = next != TupenterConfig.ResendFilter.PERMANENT_MESSAGES;
                    if (wasHistory && isHistory && next != c.resendFilter) {
                        historyReset.run();
                    }
                    c.resendFilter = next;
                }));
        bool("chat_selection", Section.GENERAL, "chatSelectionEnabled",
                c -> c.chatSelectionEnabled, (c, v) -> c.chatSelectionEnabled = v);
        bool("down_arrow_keeps_text", Section.GENERAL, "downArrowKeepsText",
                c -> c.downArrowKeepsText, (c, v) -> c.downArrowKeepsText = v);
        bool("ctrl_scroll_history", Section.GENERAL, "ctrlScrollHistory",
                c -> c.ctrlScrollHistory, (c, v) -> c.ctrlScrollHistory = v);
        bool("save_directive_history", Section.GENERAL, "saveDirectiveHistory",
                c -> c.saveDirectiveHistory, (c, v) -> c.saveDirectiveHistory = v);
        bool("ctrl_space_send", Section.GENERAL, "ctrlSpaceSend",
                c -> c.ctrlSpaceSend, (c, v) -> c.ctrlSpaceSend = v);
        number("chat_input_length", Section.GENERAL, "chatInputLength", 256, 32766,
                c -> c.chatInputLength, (c, v) -> c.chatInputLength = v);
        // not on the screen: its keybind (Toggle Message Tracking) was the only way to it
        add(new Setting("record_history", Section.GENERAL, Kind.BOOLEAN, List.of("recordHistory"), 0, 0, List.of(),
                c -> String.valueOf(c.recordHistory),
                (c, v) -> {
                    boolean on = Boolean.parseBoolean(v);
                    if (on && !c.recordHistory) {
                        historyReset.run(); // as the keybind does: tracking restarts fresh
                    }
                    c.recordHistory = on;
                }));

        bool("reset_on_new_session", Section.BEHAVIOR, "resetOnNewSession",
                c -> c.resetOnNewSession, (c, v) -> c.resetOnNewSession = v);
        number("rapid_resend_delay", Section.BEHAVIOR, "rapidResendDelay", 0, 100,
                c -> c.rapidResendDelay, (c, v) -> c.rapidResendDelay = v);
        number("message_delay", Section.BEHAVIOR, "messageDelay", 0, 72000,
                c -> c.messageDelay, (c, v) -> c.messageDelay = v);
        choice("suppress_feedback", Section.BEHAVIOR, "suppressFeedback", TupenterConfig.FeedbackSuppressionMode.class,
                c -> c.suppressFeedback, (c, v) -> c.suppressFeedback = v);
        // the screen shows "pause tracking", the inverse of what's stored
        bool("pause_tracking", Section.BEHAVIOR, "updateInToggle",
                c -> !c.updateInToggle, (c, v) -> c.updateInToggle = !v);

        number("history_depth", Section.ADVANCED, "historyDepth", 1, 32,
                c -> c.historyDepth, (c, v) -> c.historyDepth = v);
        add(new Setting("resend_speed", Section.ADVANCED, Kind.SPEED, List.of("resendSpeed"), 0, 0, List.of(),
                c -> ResendSpeed.text(c.resendSpeed),
                (c, v) -> c.resendSpeed = ResendSpeed.parse(v)));
        choice("batch_mode", Section.ADVANCED, "batchMode", TupenterConfig.BatchMode.class,
                c -> c.batchMode, (c, v) -> c.batchMode = v);
        choice("resend_order", Section.ADVANCED, "resendOrder", TupenterConfig.ResendOrder.class,
                c -> c.resendOrder, (c, v) -> c.resendOrder = v);

        number("import_count", Section.PRESETS, "importHistoryCount", 1, 50,
                c -> c.importHistoryCount, (c, v) -> c.importHistoryCount = v);

        bool("enhanced_command_parsing", Section.SCRIPTING, "enhancedCommandParsingEnabled",
                c -> c.enhancedCommandParsingEnabled, (c, v) -> c.enhancedCommandParsingEnabled = v);
        bool("chat_highlighting", Section.SCRIPTING, "chatHighlightingEnabled",
                c -> c.chatHighlightingEnabled, (c, v) -> c.chatHighlightingEnabled = v);
        bool("auto_close_brackets", Section.SCRIPTING, "autoCloseBrackets",
                c -> c.autoCloseBrackets, (c, v) -> c.autoCloseBrackets = v);
        choice("number_math", Section.SCRIPTING, "numberMathMode", NumberMathMode.class,
                c -> c.numberMathMode, (c, v) -> c.numberMathMode = v);

        number("max_commands_per_tick", Section.LIMITS, "maxCommandsPerTick", 1, 128,
                c -> c.maxCommandsPerTick, (c, v) -> c.maxCommandsPerTick = v);
        number("max_commands_per_script", Section.LIMITS, "maxCommandsPerScript", 1, 100000,
                c -> c.maxCommandsPerScript, (c, v) -> c.maxCommandsPerScript = v);
        number("max_concurrent_scripts", Section.LIMITS, "maxConcurrentScripts", 1, 64,
                c -> c.maxConcurrentScripts, (c, v) -> c.maxConcurrentScripts = v);
        number("max_loop_iterations", Section.LIMITS, "maxLoopIterations", 1, 100000,
                c -> c.maxLoopIterations, (c, v) -> c.maxLoopIterations = v);

        bool("tick_scripts_enabled", Section.SCRIPTS, "tickScriptsEnabled",
                c -> c.tickScriptsEnabled, (c, v) -> c.tickScriptsEnabled = v);
    }

    /**
     * Config fields that are deliberately NOT settings here, each with why.
     * A field in neither this nor a setting fails SettingsTest, so a new
     * config field has to pick a side.
     */
    public static final Map<String, String> NOT_SETTINGS = Map.ofEntries(
            Map.entry("resendDelay", "legacy, folded into resend_speed"),
            Map.entry("resendAmount", "legacy, folded into resend_speed"),
            Map.entry("commandChainingEnabled", "folded into enhanced_command_parsing"),
            Map.entry("silentDirectiveEnabled", "folded into enhanced_command_parsing"),
            Map.entry("variablesEnabled", "folded into enhanced_command_parsing"),
            Map.entry("loopsEnabled", "folded into enhanced_command_parsing"),
            Map.entry("conditionalsEnabled", "folded into enhanced_command_parsing"),
            Map.entry("lazyExecutionEnabled", "folded into enhanced_command_parsing"),
            Map.entry("scriptsHelpState", "screen state"),
            Map.entry("editorHeights", "screen state"),
            Map.entry("tickScriptsMigrationNoticePending", "one-time notice"),
            Map.entry("tickScripts", "legacy, migrated to globalScripts"),
            Map.entry("globalScripts", "the Scripts tab and /tupenter scripts"),
            Map.entry("worldScripts", "the Scripts tab and /tupenter scripts"),
            Map.entry("persistentVariables", "/tupenter var save|delete"),
            Map.entry("aliases", "/customcommand"),
            Map.entry("functions", "/customfunction"),
            Map.entry("permanentMessages", "the Preset Commands editor"));

    private Settings() {
    }

    public static List<Setting> all() {
        return Collections.unmodifiableList(new ArrayList<>(BY_NAME.values()));
    }

    /** By name, case-insensitive; null when there's no such setting. */
    public static Setting byName(String name) {
        return BY_NAME.get(name.toLowerCase(Locale.ROOT));
    }

    private static void add(Setting setting) {
        if (BY_NAME.put(setting.name, setting) != null) {
            throw new IllegalStateException("two settings named " + setting.name);
        }
    }

    private static void bool(String name, Section section, String field,
                             Function<TupenterConfig, Boolean> get, BiConsumer<TupenterConfig, Boolean> set) {
        add(new Setting(name, section, Kind.BOOLEAN, List.of(field), 0, 0, List.of(),
                c -> String.valueOf(get.apply(c)), (c, v) -> set.accept(c, Boolean.parseBoolean(v))));
    }

    private static void number(String name, Section section, String field, int min, int max,
                               Function<TupenterConfig, Integer> get, BiConsumer<TupenterConfig, Integer> set) {
        add(new Setting(name, section, Kind.NUMBER, List.of(field), min, max, List.of(),
                c -> String.valueOf(get.apply(c)), (c, v) -> set.accept(c, Integer.parseInt(v))));
    }

    private static <E extends Enum<E>> void choice(String name, Section section, String field, Class<E> type,
                                                   Function<TupenterConfig, E> get, BiConsumer<TupenterConfig, E> set) {
        add(new Setting(name, section, Kind.CHOICE, List.of(field), 0, 0, names(type),
                c -> lower(get.apply(c)),
                (c, v) -> set.accept(c, Enum.valueOf(type, v.toUpperCase(Locale.ROOT)))));
    }

    private static List<String> names(Class<? extends Enum<?>> type) {
        List<String> out = new ArrayList<>();
        for (Enum<?> constant : type.getEnumConstants()) {
            out.add(lower(constant));
        }
        return List.copyOf(out);
    }

    private static String lower(Enum<?> value) {
        return value == null ? "" : value.name().toLowerCase(Locale.ROOT);
    }
}
