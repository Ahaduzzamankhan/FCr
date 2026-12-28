package dev.fcr.integration.fabric;

import dev.fcr.compatibility.fallback.FcrRuntime;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FcrMod implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("FCR");

    @Override
    public void onInitializeClient() {
        FabricBootstrap.bootstrap(LOGGER::info);
        ClientTickEvents.END_CLIENT_TICK.register(FcrBridge::onClientTick);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> FcrCommands.register(dispatcher));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> FcrBridge.onClientStopping());
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> FcrBridge.onWorldChanged());
        LOGGER.info("[FCR] Fast Chunk Renderer ready. Settings: Sodium Options > FCR | native: {}",
                dev.fcr.compatibility.nativebridge.NativeEngine.describe());
    }
}
