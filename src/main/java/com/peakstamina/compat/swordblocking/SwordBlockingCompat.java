package com.peakstamina.compat.swordblocking;

import com.mojang.logging.LogUtils;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.fml.ModList;
import org.slf4j.Logger;

import java.lang.reflect.Method;

public class SwordBlockingCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean isLoaded = false;

    private static Method isActiveItemStackBlockingMethod = null;
    private static Method getParryStrengthScaleMethod = null;
    private static Method canBlockDamageSourceMethod = null;

    public static void init() {
        if (ModList.get().isLoaded("swordblockingmechanics")) {
            try {
                LOGGER.info("Peak Stamina: Attempting to reflect Sword Blocking Mechanics handler...");
                Class<?> handlerClass = Class.forName("fuzs.swordblockingmechanics.handler.SwordBlockingHandler");

                isActiveItemStackBlockingMethod = handlerClass.getMethod("isActiveItemStackBlocking", Player.class);
                getParryStrengthScaleMethod = handlerClass.getMethod("getParryStrengthScale", Player.class);

                canBlockDamageSourceMethod = handlerClass.getDeclaredMethod("canBlockDamageSource", Player.class, DamageSource.class);
                canBlockDamageSourceMethod.setAccessible(true);

                isLoaded = true;
                LOGGER.info("Peak Stamina: Successfully hooked into Sword Blocking Mechanics.");
            } catch (Exception e) {
                LOGGER.warn("Peak Stamina: Failed to initialize Sword Blocking Mechanics compat reflection.", e);
                isLoaded = false;
            }
        }
    }

    public static boolean isLoaded() {
        return isLoaded;
    }

    public static boolean isSwordBlocking(Player player) {
        if (!isLoaded || isActiveItemStackBlockingMethod == null) return false;
        try {
            return (boolean) isActiveItemStackBlockingMethod.invoke(null, player);
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean isParrying(Player player) {
        if (!isLoaded || getParryStrengthScaleMethod == null) return false;
        try {
            double scale = (double) getParryStrengthScaleMethod.invoke(null, player);
            return scale > 0.0;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static boolean canBlockDamage(Player player, DamageSource source) {
        if (!isLoaded || canBlockDamageSourceMethod == null) return false;
        try {
            return (boolean) canBlockDamageSourceMethod.invoke(null, player, source);
        } catch (Exception ignored) {
            return false;
        }
    }
}