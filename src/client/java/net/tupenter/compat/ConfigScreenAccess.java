package net.tupenter.compat;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;

/**
 * The one door to the config screen, for the keybind and /tupenter menu.
 *
 * <p>Cloth Config is a <em>suggested</em> dependency, not a required one, so
 * {@link TupenterConfigScreen} may be unloadable at runtime. This class holds no
 * Cloth types anywhere in its signatures or fields, and only names the screen
 * class inside a branch guarded by {@link #isAvailable()} — class references in
 * a method body resolve when that code RUNS, so a client without Cloth gets the
 * message instead of a NoClassDefFoundError. That crash was previously live: the
 * Open Config keybind called straight through with no check.
 */
public final class ConfigScreenAccess {

    /**
     * Tab indices, in the getOrCreateCategory order TupenterConfigScreen builds
     * them. They live here rather than on the screen so a command can name a tab
     * without pulling Cloth onto the classpath (these are compile-time
     * constants, so reading one loads nothing at all).
     */
    public static final int TAB_GENERAL = 0;
    public static final int TAB_SCRIPTING = 1;
    public static final int TAB_ALIASES = 2;
    public static final int TAB_SCRIPTS = 3;

    private ConfigScreenAccess() {
    }

    /** Is the settings screen openable on this client? */
    public static boolean isAvailable() {
        return FabricLoader.getInstance().isModLoaded("cloth-config");
    }

    /** -1 when nothing is waiting; a tab index when an open is pending. */
    private static int pendingTab = -1;
    private static String pendingScriptId;
    private static String pendingCommand;

    /** Open the Scripts tab on the row of the script with this id. */
    public static boolean openAtScript(String id) {
        if (!open(TAB_SCRIPTS)) {
            return false;
        }
        pendingScriptId = id;
        return true;
    }

    /** Open the Custom Commands tab on the row defining this command. */
    public static boolean openAtCommand(String name) {
        if (!open(TAB_ALIASES)) {
            return false;
        }
        pendingCommand = name;
        return true;
    }

    /**
     * Ask for the settings on {@code tabIndex}; false if Cloth is missing.
     *
     * <p>The open has to happen on a LATER tick. A client command runs inside
     * ChatScreen's Enter handling, which calls setScreen(null) right afterwards
     * — so opening during the command puts up a screen that chat immediately
     * closes, and the command silently appears to do nothing.
     *
     * <p>{@code Minecraft.execute} does not defer this. Its scheduling test is
     * {@code runningTask() || !isSameThread()}, and during command dispatch on
     * the render thread both are false, so the task runs INLINE — which is what
     * made /tupenter menu and the Open Config keybind no-ops. The flag below is
     * picked up from the client tick instead, which is genuinely later.
     */
    public static boolean open(int tabIndex) {
        if (!isAvailable()) {
            return false;
        }
        pendingTab = tabIndex;
        pendingScriptId = null;
        pendingCommand = null;
        return true;
    }

    // ---- other mods' config screens, through Mod Menu ----

    /** A mod whose config screen should open on the next tick, or null. */
    private static String pendingModId;

    /** Can other mods' config screens be found? Only through Mod Menu, which is optional. */
    public static boolean modMenuAvailable() {
        return FabricLoader.getInstance().isModLoaded("modmenu");
    }

    /** Ids of the mods with a config screen (empty without Mod Menu). */
    public static java.util.List<String> modsWithConfigScreens() {
        return modMenuAvailable() ? ModConfigScreens.modIds() : java.util.List.of();
    }

    public static boolean hasConfigScreen(String modId) {
        return modMenuAvailable() && ModConfigScreens.has(modId);
    }

    /** Open that mod's config screen on the next tick (see {@link #open} for why not now). */
    public static void openModLater(String modId) {
        pendingModId = modId;
    }

    /** A Minecraft menu (VanillaScreens) waiting for the next tick, or null. */
    private static String pendingVanilla;

    /** Open that Minecraft menu on the next tick, for the same reason as {@link #open}. */
    public static void openVanillaLater(String name) {
        pendingVanilla = name;
    }

    /** Client start-up: hooks that only make sense with Cloth present. */
    public static void install() {
        if (isAvailable()) {
            TupenterConfigScreen.installEscapeHandler();
        }
    }

    /** Called once per client tick; opens a screen that {@link #open} asked for. */
    public static void tickPendingOpen() {
        if (pendingModId != null) {
            String modId = pendingModId;
            pendingModId = null;
            openModNow(modId);
        }
        if (pendingVanilla != null) {
            String name = pendingVanilla;
            pendingVanilla = null;
            String failed = VanillaScreens.open(name);
            if (failed != null) {
                tell(Minecraft.getInstance(), failed);
            }
        }
        if (pendingTab < 0) {
            return;
        }
        int tab = pendingTab;
        String scriptId = pendingScriptId;
        String command = pendingCommand;
        pendingTab = -1;
        pendingScriptId = null;
        pendingCommand = null;
        if (isAvailable()) {
            TupenterConfigScreen.openAtTab(tab);
            if (scriptId != null || command != null) {
                TupenterConfigScreen.focusRow(scriptId, command);
            }
        }
    }

    /**
     * The mod's own factory builds the screen, so it can fail or make nothing;
     * either way say so in chat rather than let a mod's bug take the game down.
     * Closing the screen comes back to the game (no parent).
     */
    private static void openModNow(String modId) {
        Minecraft client = Minecraft.getInstance();
        String name = FabricLoader.getInstance().getModContainer(modId)
                .map(mod -> mod.getMetadata().getName()).orElse(modId);
        net.minecraft.client.gui.screens.Screen screen;
        try {
            screen = ModConfigScreens.create(modId, null);
        } catch (Throwable failure) {
            tell(client, name + "'s config screen failed to open: " + failure);
            return;
        }
        if (screen == null) {
            tell(client, name + " has no config screen to open.");
            return;
        }
        client.setScreen(screen);
    }

    private static void tell(Minecraft client, String message) {
        if (client.player != null) {
            client.player.displayClientMessage(net.minecraft.network.chat.Component.literal(message)
                    .withStyle(net.minecraft.ChatFormatting.RED), false);
        }
    }
}
