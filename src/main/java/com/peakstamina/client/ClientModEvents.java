package com.peakstamina.client;

import com.peakstamina.peakStaminaMod;
import com.peakstamina.client.hud.LayoutReloader;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;

@EventBusSubscriber(modid = peakStaminaMod.MODID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public class ClientModEvents {
    
    @SubscribeEvent
    public static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(new LayoutReloader());
    }

    @SubscribeEvent
    public static void onRegisterGuiLayers(net.neoforged.neoforge.client.event.RegisterGuiLayersEvent event) {
        event.registerAboveAll(
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(peakStaminaMod.MODID, "stamina_hud"),
            (guiGraphics, deltaTracker) -> {
                if (com.peakstamina.config.StaminaConfig.COMMON.enableStamina.get()) {
                    com.peakstamina.client.events.ClientStaminaEvents.renderStaminaHUD(guiGraphics);
                }
            }
        );
    }
}