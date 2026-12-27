package dev.fcr.integration.fabric;

import com.mojang.blaze3d.platform.InputConstants;
import dev.fcr.compatibility.fallback.FcrRuntime;
import dev.fcr.integration.fabric.gui.FcrConfigScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FcrMod implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("FCR");
    private static KeyMapping openConfigKey;

    @Override
    public void onInitializeClient() {
        FabricBootstrap.bootstrap(LOGGER::info);
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("fcr", "main"));
        openConfigKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.fcr.open_config", InputConstants.Type.KEYBOARD, InputConstants.KEY_F8, category));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            FcrBridge.onClientTick(client);
            handleOpenConfigKey(client);
        });
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> FcrCommands.register(dispatcher));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> FcrBridge.onClientStopping());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> FcrBridge.onWorldChanged());
        LOGGER.info("[FCR] Fast Chunk Renderer ready. Config: {} | native: {}",
                FcrRuntime.config().path(), dev.fcr.compatibility.nativebridge.NativeEngine.describe());
    }

    private static void handleOpenConfigKey(Minecraft client) {
        if (openConfigKey == null) {
            return;
        }
        while (openConfigKey.consumeClick()) {
            if (client.gui.screen() == null) {
                client.gui.setScreen(new FcrConfigScreen(null));
            }
            break;
        }
    }
}
