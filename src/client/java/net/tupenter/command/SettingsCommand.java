package net.tupenter.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.tupenter.TupenterModClient;
import net.tupenter.config.ResendSpeed;
import net.tupenter.config.Settings;
import net.tupenter.config.TupenterConfig;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

/**
 * /tupenter settings: every setting from chat, no screen needed (and no
 * Cloth Config either).
 *
 * <pre>
 * /tupenter settings                     all of them, by tab, click one to change it
 * /tupenter settings &lt;name&gt;              its value, default, what it takes and does
 * /tupenter settings &lt;name&gt; &lt;value&gt;      change it (saved straight away)
 * /tupenter settings &lt;name&gt; reset        back to the default
 * </pre>
 *
 * Each setting is its own literal, so Tab completes the names and then that
 * setting's values, and the usage line shows what it takes. What a setting
 * is lives in {@link Settings}; this is only the chat side.
 */
public final class SettingsCommand {

    private static final String ROOT = "/tupenter settings";

    private SettingsCommand() {
    }

    public static LiteralArgumentBuilder<FabricClientCommandSource> node() {
        LiteralArgumentBuilder<FabricClientCommandSource> root = literal("settings")
                .executes(SettingsCommand::list);
        for (Settings.Setting setting : Settings.all()) {
            root.then(literal(setting.name())
                    .executes(context -> show(setting))
                    .then(literal("reset")
                            .executes(context -> change(context, setting, setting.defaultValue())))
                    .then(argument(setting.usage(), StringArgumentType.greedyString())
                            .suggests((context, builder) -> suggestValues(setting, builder))
                            .executes(context -> change(context, setting,
                                    StringArgumentType.getString(context, setting.usage())))));
        }
        return root;
    }

    /** The values, filtered by what's typed, with the current one and the default marked. */
    private static CompletableFuture<Suggestions> suggestValues(Settings.Setting setting, SuggestionsBuilder builder) {
        String typed = builder.getRemaining().toLowerCase(Locale.ROOT);
        String current = setting.get(TupenterConfig.INSTANCE);
        String fallback = setting.defaultValue();
        for (String value : setting.suggestions()) {
            if (!value.startsWith(typed)) {
                continue;
            }
            String note = value.equals(current) && value.equals(fallback) ? "current, default"
                    : value.equals(current) ? "current"
                    : value.equals(fallback) ? "default"
                    : null;
            if (setting.kind() == Settings.Kind.SPEED) {
                Integer speed = ResendSpeed.parse(value);
                String rate = speed == null ? "" : ResendSpeed.rate(speed);
                note = note == null ? rate : rate + ", " + note;
            }
            if (note == null) {
                builder.suggest(value);
            } else {
                builder.suggest(value, Component.literal(note));
            }
        }
        return builder.buildFuture();
    }

    // ---- pages ----

    /** Every setting, tab by tab, each line clickable to change it. */
    private static int list(CommandContext<FabricClientCommandSource> context) {
        TupenterModClient.beginHelpPage();
        TupenterModClient.helpLine(Component.literal("Tupenter settings: click one to change it, or ")
                .withStyle(ChatFormatting.AQUA)
                .append(Component.literal(ROOT + " <name> <value>").withStyle(ChatFormatting.WHITE)));
        Settings.Section section = null;
        for (Settings.Setting setting : Settings.all()) {
            if (setting.section() != section) {
                section = setting.section();
                TupenterModClient.helpLine(heading(section));
            }
            TupenterModClient.helpLine(row(setting));
        }
        TupenterModClient.helpLine(Component.literal("Details on one: " + ROOT + " <name> · help: /tupenter help settings")
                .withStyle(ChatFormatting.DARK_GRAY));
        TupenterModClient.endHelpPage();
        return 1;
    }

    /** One setting: value, default, what it takes, what it does. */
    public static int show(Settings.Setting setting) {
        String current = setting.get(TupenterConfig.INSTANCE);
        TupenterModClient.beginHelpPage();
        TupenterModClient.helpLine(Component.translatable(setting.labelKey()).withStyle(ChatFormatting.AQUA)
                .append(Component.literal(" (" + setting.name() + ")").withStyle(ChatFormatting.GRAY)));
        TupenterModClient.helpLine(Component.literal(" Now: ").withStyle(ChatFormatting.GRAY)
                .append(value(setting, current))
                .append(Component.literal("   Default: ").withStyle(ChatFormatting.GRAY))
                .append(value(setting, setting.defaultValue())));
        TupenterModClient.helpLine(Component.literal(" Takes: ").withStyle(ChatFormatting.GRAY)
                .append(Component.literal(setting.allowed()).withStyle(ChatFormatting.WHITE)));
        TupenterModClient.helpLine(Component.literal(" ").append(
                Component.translatable(setting.tooltipKey()).withStyle(ChatFormatting.GRAY)));
        MutableComponent links = Component.literal(" ")
                .append(link("[change]", "Put " + ROOT + " " + setting.name() + " in your chat bar",
                        new ClickEvent.SuggestCommand(ROOT + " " + setting.name() + " ")));
        if (!current.equals(setting.defaultValue())) {
            links.append(" ").append(link("[reset]", "Back to " + setting.defaultValue(),
                    new ClickEvent.RunCommand(ROOT + " " + setting.name() + " reset")));
        }
        links.append(" ").append(menuLink(setting.section()))
                .append(" ").append(link("[all settings]", ROOT, new ClickEvent.RunCommand(ROOT)));
        TupenterModClient.helpLine(links);
        TupenterModClient.endHelpPage();
        return 1;
    }

    private static int change(CommandContext<FabricClientCommandSource> context, Settings.Setting setting, String input) {
        String canonical;
        try {
            canonical = setting.parse(input);
        } catch (IllegalArgumentException e) {
            context.getSource().sendError(Component.literal(e.getMessage()));
            return 0;
        }
        String before = setting.get(TupenterConfig.INSTANCE);
        MutableComponent label = Component.translatable(setting.labelKey()).withStyle(ChatFormatting.AQUA)
                .append(Component.literal(": ").withStyle(ChatFormatting.GRAY));
        if (canonical.equals(before)) {
            context.getSource().sendFeedback(label.append(value(setting, canonical))
                    .append(Component.literal(" already").withStyle(ChatFormatting.GRAY)));
            return 1;
        }
        setting.set(TupenterConfig.INSTANCE, canonical);
        TupenterConfig.save();
        context.getSource().sendFeedback(label.append(value(setting, before))
                .append(Component.literal(" → ").withStyle(ChatFormatting.GRAY))
                .append(value(setting, canonical)));
        return 1;
    }

    // ---- pieces ----

    /** "General", or "General › Advanced Settings", with a link to open that tab. */
    private static Component heading(Settings.Section section) {
        MutableComponent title = Component.translatable(section.tabKey).withStyle(ChatFormatting.YELLOW);
        if (section.sectionKey != null) {
            title.append(Component.literal(" › ").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.translatable(section.sectionKey).withStyle(ChatFormatting.YELLOW));
        }
        return title.append(" ").append(menuLink(section));
    }

    /** " Resend Mode: press_and_hold (default ...)", hover for the description, click to change. */
    private static Component row(Settings.Setting setting) {
        String current = setting.get(TupenterConfig.INSTANCE);
        String fallback = setting.defaultValue();
        MutableComponent line = Component.literal(" ")
                .append(Component.translatable(setting.labelKey()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(": ").withStyle(ChatFormatting.GRAY))
                .append(value(setting, current));
        if (!current.equals(fallback)) {
            line.append(Component.literal(" (default " + fallback + ")").withStyle(ChatFormatting.DARK_GRAY));
        }
        Component hover = Component.literal(setting.name()).withStyle(ChatFormatting.YELLOW)
                .append(Component.literal("\n"))
                .append(Component.translatable(setting.tooltipKey()).withStyle(ChatFormatting.GRAY))
                .append(Component.literal("\n\nClick to change it (takes " + setting.allowed() + ")")
                        .withStyle(ChatFormatting.DARK_GRAY));
        return line.withStyle(style -> style
                .withClickEvent(new ClickEvent.SuggestCommand(ROOT + " " + setting.name() + " "))
                .withHoverEvent(new HoverEvent.ShowText(hover)));
    }

    /** A value in its colour: green/red for on/off, aqua for anything else, a speed with its rate. */
    private static Component value(Settings.Setting setting, String value) {
        if (setting.kind() == Settings.Kind.BOOLEAN) {
            return Component.literal(value).withStyle(value.equals("true") ? ChatFormatting.GREEN : ChatFormatting.RED);
        }
        MutableComponent shown = Component.literal(value).withStyle(ChatFormatting.AQUA);
        if (setting.kind() == Settings.Kind.SPEED) {
            Integer speed = ResendSpeed.parse(value);
            if (speed != null) {
                shown.append(Component.literal(" (" + ResendSpeed.rate(speed) + ")").withStyle(ChatFormatting.DARK_AQUA));
            }
        }
        return shown;
    }

    private static Component menuLink(Settings.Section section) {
        String command = section.menuArg.isEmpty() ? "/tupenter menu" : "/tupenter menu " + section.menuArg;
        return link("[open menu]", "Open this tab of the settings screen", new ClickEvent.RunCommand(command));
    }

    private static Component link(String label, String hover, ClickEvent click) {
        return Component.literal(label).withStyle(style -> style
                .withColor(ChatFormatting.DARK_AQUA)
                .withClickEvent(click)
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(hover))));
    }
}
