package dev.fcr.integration.fabric.gui;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * ModMenu entrypoint: registers {@link FcrConfigScreen} as FCR's config screen in the ModMenu
 * mod list, next to Sodium and the other performance mods. This class is only loaded by ModMenu
 * itself (via the {@code modmenu} entrypoint key), so the compile-only ModMenu API reference is
 * never touched when ModMenu is absent; the same screen still opens from F8 and the pause menu.
 */
public final class FcrModMenuApi implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return FcrConfigScreen::new;
    }
}
