package dev.fcr.integration.mixin;

import dev.fcr.integration.fabric.gui.FcrConfigScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Adds the FCR Settings button to the bottom of the pause menu. Always applied (UI only). */
@Mixin(PauseScreen.class)
public abstract class PauseScreenMixin extends Screen {
    protected PauseScreenMixin(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void fcr$addConfigButton(CallbackInfo ci) {
        this.addRenderableWidget(Button.builder(Component.translatable("fcr.gui.open"), button ->
                        this.minecraft.gui.setScreen(new FcrConfigScreen(this)))
                .bounds(this.width / 2 - 100, this.height - 30, 200, 20)
                .tooltip(Tooltip.create(Component.translatable("fcr.gui.open.tooltip")))
                .build());
    }
}
