package com.peakstamina.compat.dualwielding;

import com.peakstamina.config.StaminaConfig;
import com.peakstamina.network.StaminaNetwork;
import com.peakstamina.network.packets.PacketMissedAttack;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.DiggerItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;

public class DualWieldingClientCompat {

    private static boolean isLoaded = false;
    private static boolean wasOffhandSwinging = false;
    private static int lastSwingTime = 0;

    public static void init() {
        if (ModList.get().isLoaded("dualwielding")) {
            isLoaded = true;
            MinecraftForge.EVENT_BUS.register(DualWieldingClientCompat.class);
        }
    }

    public static boolean isLoaded() {
        return isLoaded;
    }

    private static boolean isMeleeWeapon(ItemStack stack) {
        if (stack.isEmpty()) return false;
        return stack.getItem() instanceof SwordItem || stack.getItem() instanceof DiggerItem;
    }

    private static boolean isDualWielding(LocalPlayer player) {
        return isMeleeWeapon(player.getMainHandItem()) && isMeleeWeapon(player.getOffhandItem());
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (!isLoaded || event.phase != TickEvent.Phase.END) return;

        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || !StaminaConfig.COMMON.enableStamina.get()) return;
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) return;
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) return;

        boolean isSwingingOffhand = player.swinging && player.swingingArm == InteractionHand.OFF_HAND;
        int currentSwingTime = player.swingTime;

        if (isSwingingOffhand) {
            if (!wasOffhandSwinging || currentSwingTime < lastSwingTime || currentSwingTime <= 0) {
                if (isDualWielding(player)) {
                    boolean isHittingEntity = mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.ENTITY;
                    if (!isHittingEntity) {
                        StaminaNetwork.CHANNEL.sendToServer(new PacketMissedAttack(true));
                    }
                }
            }
        }

        wasOffhandSwinging = isSwingingOffhand;
        lastSwingTime = currentSwingTime;
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onMouseClick(InputEvent.MouseButton.Pre event) {
        if (!isLoaded || event.getAction() != org.lwjgl.glfw.GLFW.GLFW_PRESS) return;

        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.screen != null) return;

        if (mc.options.keyUse.matchesMouse(event.getButton())) {
            if (isDualWielding(player)) {
                ItemStack offhandStack = player.getOffhandItem();
                if (player.getCooldowns().isOnCooldown(offhandStack.getItem())) {
                    event.setCanceled(true);
                    while (mc.options.keyUse.consumeClick()) {
                        // Empty the buffer
                    }
                }
            }
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onKeyInput(InputEvent.Key event) {
        if (!isLoaded || event.getAction() != org.lwjgl.glfw.GLFW.GLFW_PRESS) return;

        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || mc.screen != null) return;

        if (mc.options.keyUse.matches(event.getKey(), event.getScanCode())) {
            if (isDualWielding(player)) {
                ItemStack offhandStack = player.getOffhandItem();
                if (player.getCooldowns().isOnCooldown(offhandStack.getItem())) {
                    while (mc.options.keyUse.consumeClick()) {
                        // Consume the input so the game and mods ignore it
                    }
                }
            }
        }
    }
}