package net.tupenter.compat;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.achievement.StatsScreen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.List;

/**
 * Minecraft's own menus for /tupenter menu minecraft &lt;screen&gt;.
 *
 * <p>Options sub-screens open by pressing the Options screen's own button for
 * them, not by building the screen here. Mods swap those screens out at the
 * button (Sodium's video settings, Controlling's key binds), so pressing it
 * gets whatever you'd get by clicking through; building vanilla's directly
 * would skip their replacement. Done then leads back to Options, as usual.
 */
public final class VanillaScreens {

    /** A menu by its command name, with what it is (the Tab hint). */
    public record Entry(String name, String description) {
    }

    public static final List<Entry> ALL = List.of(
            new Entry("options", "the Options screen"),
            new Entry("video", "Video Settings"),
            new Entry("controls", "Controls"),
            new Entry("keybinds", "Key Binds"),
            new Entry("mouse", "Mouse Settings"),
            new Entry("sound", "Music & Sounds"),
            new Entry("chat", "Chat Settings"),
            new Entry("accessibility", "Accessibility Settings"),
            new Entry("language", "Language"),
            new Entry("skin", "Skin Customization"),
            new Entry("resourcepacks", "Resource Packs"),
            new Entry("online", "Online Options"),
            new Entry("advancements", "Advancements (in a world)"),
            new Entry("statistics", "Statistics (in a world)"));

    private VanillaScreens() {
    }

    public static boolean has(String name) {
        return ALL.stream().anyMatch(entry -> entry.name().equals(name));
    }

    /** Open that menu now. Null when it opened, otherwise why it didn't. */
    public static String open(String name) {
        Minecraft client = Minecraft.getInstance();
        switch (name) {
            case "options" -> client.gui.setScreen(new OptionsScreen(null, client.options, client.level != null));
            case "video" -> {
                return viaOptions("options.video");
            }
            case "controls" -> {
                return viaOptions("options.controls");
            }
            case "keybinds" -> {
                return viaControls("controls.keybinds");
            }
            case "mouse" -> {
                return viaControls("options.mouse_settings");
            }
            case "sound" -> {
                return viaOptions("options.sounds");
            }
            case "chat" -> {
                return viaOptions("options.chat");
            }
            case "accessibility" -> {
                return viaOptions("options.accessibility");
            }
            case "language" -> {
                return viaOptions("options.language");
            }
            case "skin" -> {
                return viaOptions("options.skinCustomisation");
            }
            case "resourcepacks" -> {
                return viaOptions("options.resourcepack");
            }
            case "online" -> {
                return viaOptions("options.online");
            }
            case "advancements" -> {
                if (client.player == null) {
                    return "Advancements only open in a world.";
                }
                client.gui.setScreen(new AdvancementsScreen(client.player.connection.getAdvancements()));
            }
            case "statistics" -> {
                if (client.player == null) {
                    return "Statistics only open in a world.";
                }
                client.gui.setScreen(new StatsScreen(null, client.player.getStats()));
            }
            default -> {
                return "Minecraft has no menu called " + name + ".";
            }
        }
        return null;
    }

    /** Open Options, then press its button labelled {@code key}. */
    private static String viaOptions(String key) {
        Minecraft client = Minecraft.getInstance();
        OptionsScreen options = new OptionsScreen(null, client.options, client.level != null);
        client.gui.setScreen(options); // setScreen runs init, which builds the buttons
        return press(options, key) ? null : "The Options screen has no button for that here.";
    }

    /** Open Controls (through Options), then press its button labelled {@code key}. */
    private static String viaControls(String key) {
        String failed = viaOptions("options.controls");
        if (failed != null) {
            return failed;
        }
        Screen controls = Minecraft.getInstance().gui.screen();
        return controls != null && press(controls, key) ? null : "The Controls screen has no button for that here.";
    }

    private static boolean press(Screen screen, String key) {
        Button button = find(screen.children(), key, 0);
        if (button == null || !button.active) {
            return false;
        }
        button.onPress(NO_MODIFIERS);
        return true;
    }

    /** The button whose label is the translation {@code key}, searching into nested containers. */
    private static Button find(List<? extends GuiEventListener> children, String key, int depth) {
        if (depth > 8) {
            return null;
        }
        for (GuiEventListener child : children) {
            if (child instanceof Button button
                    && button.getMessage().getContents() instanceof TranslatableContents label
                    && label.getKey().equals(key)) {
                return button;
            }
            if (child instanceof ContainerEventHandler container) {
                Button nested = find(container.children(), key, depth + 1);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return null;
    }

    /** A plain press: no Shift, no Ctrl. */
    private static final InputWithModifiers NO_MODIFIERS = new InputWithModifiers() {
        @Override
        public int input() {
            return 0;
        }

        @Override
        public int modifiers() {
            return 0;
        }
    };
}
