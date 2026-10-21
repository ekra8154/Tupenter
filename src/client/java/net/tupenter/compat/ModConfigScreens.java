package net.tupenter.compat;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.minecraft.client.gui.screens.Screen;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every mod's config screen, the way Mod Menu finds them: from the "modmenu"
 * entrypoints, each mod's own factory plus any it provides for other mods.
 *
 * <p>Only Mod Menu's public API, so a Mod Menu update can't break this, and
 * only ever loaded through {@link ConfigScreenAccess} once Mod Menu is known to
 * be installed: like ModMenuIntegration, this class can't load without it.
 */
final class ModConfigScreens {

    private static Map<String, ConfigScreenFactory<?>> factories;

    private ModConfigScreens() {
    }

    /** Mod id to screen factory, collected on first use (entrypoints don't change while running). */
    private static Map<String, ConfigScreenFactory<?>> factories() {
        if (factories == null) {
            Map<String, ConfigScreenFactory<?>> own = new LinkedHashMap<>();
            Map<String, ConfigScreenFactory<?>> provided = new LinkedHashMap<>();
            for (EntrypointContainer<ModMenuApi> container
                    : FabricLoader.getInstance().getEntrypointContainers("modmenu", ModMenuApi.class)) {
                String id = container.getProvider().getMetadata().getId();
                try {
                    ModMenuApi api = container.getEntrypoint();
                    ConfigScreenFactory<?> factory = api.getModConfigScreenFactory();
                    if (factory != null) {
                        own.put(id, factory);
                    }
                    Map<String, ConfigScreenFactory<?>> others = api.getProvidedConfigScreenFactories();
                    if (others != null) {
                        others.forEach(provided::putIfAbsent);
                    }
                } catch (Throwable broken) {
                    // one mod's broken entrypoint shouldn't hide everyone else's screens
                }
            }
            provided.forEach(own::putIfAbsent); // a mod's own factory wins over one provided for it
            factories = own;
        }
        return factories;
    }

    /** Ids of the mods with a config screen, sorted. */
    static List<String> modIds() {
        List<String> ids = new ArrayList<>(factories().keySet());
        Collections.sort(ids);
        return ids;
    }

    static boolean has(String modId) {
        return factories().containsKey(modId);
    }

    /**
     * That mod's config screen, or null when its factory makes none (Mod Menu's
     * default factory, for mods that register only an update checker). May
     * throw: the factory is the mod's own code.
     */
    static Screen create(String modId, Screen parent) {
        ConfigScreenFactory<?> factory = factories().get(modId);
        return factory == null ? null : factory.create(parent);
    }
}
