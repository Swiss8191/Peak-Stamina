package com.peakstamina.compat.swordblocking;

import java.lang.reflect.Method;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.Tags;

public class SwordBlockingCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean isLoaded = false;

    public static final TagKey<Item> CAN_PERFORM_SWORD_BLOCKING = TagKey.create(
            Registries.ITEM, ResourceLocation.fromNamespaceAndPath("swordblockingmechanics", "can_perform_sword_blocking")
    );

    private static Method isActiveItemStackBlockingMethod = null;
    private static Method getParryStrengthScaleMethod = null;
    private static Method canBlockDamageSourceMethod = null;

    public static void init() {
        if (ModList.get().isLoaded("swordblockingmechanics")) {
            isLoaded = true;
            try {
                Class<?> handlerClass = Class.forName("fuzs.swordblockingmechanics.handler.SwordBlockingHandler");
                isActiveItemStackBlockingMethod = handlerClass.getMethod("isActiveItemStackBlocking", Player.class);
                getParryStrengthScaleMethod = handlerClass.getMethod("getParryStrengthScale", Player.class);
                canBlockDamageSourceMethod = handlerClass.getDeclaredMethod("canBlockDamageSource", Player.class, DamageSource.class);
                canBlockDamageSourceMethod.setAccessible(true);
                LOGGER.info("Peak Stamina: Successfully hooked into Sword Blocking Mechanics.");
            } catch (Exception e) {
                LOGGER.warn("Peak Stamina: Using fallback logic for Sword Blocking Mechanics: " + e.getMessage());
            }
        }
    }

    public static boolean isLoaded() {
        return isLoaded;
    }

    public static boolean isSwordBlocking(Player player) {
        if (!isLoaded || !player.isUsingItem()) return false;
        if (isActiveItemStackBlockingMethod != null) {
            try {
                return (boolean) isActiveItemStackBlockingMethod.invoke(null, player);
            } catch (Exception ignored) {}
        }
        return player.getUseItem().is(CAN_PERFORM_SWORD_BLOCKING) ||
               (player.getUseItem().getUseAnimation() == UseAnim.BLOCK && !player.getUseItem().is(Tags.Items.TOOLS_SHIELD));
    }

    public static boolean isParrying(Player player) {
        if (!isSwordBlocking(player)) return false;
        if (getParryStrengthScaleMethod != null) {
            try {
                double scale = (double) getParryStrengthScaleMethod.invoke(null, player);
                return scale > 0.0;
            } catch (Exception ignored) {}
        }
        int ticksUsed = 72000 - player.getUseItemRemainingTicks();
        return ticksUsed >= 0 && ticksUsed <= 10;
    }

    public static boolean canBlockDamage(Player player, DamageSource source) {
        if (!isLoaded) return false;
        if (canBlockDamageSourceMethod != null) {
            try {
                return (boolean) canBlockDamageSourceMethod.invoke(null, player, source);
            } catch (Exception ignored) {}
        }
        if (source.getDirectEntity() instanceof AbstractArrow arrow && arrow.getPierceLevel() > 0) return false;
        if (!source.is(DamageTypeTags.BYPASSES_ARMOR)) {
            Vec3 pos = source.getSourcePosition();
            if (pos != null) {
                Vec3 view = player.getViewVector(1.0F);
                Vec3 toPlayer = pos.vectorTo(player.position()).normalize();
                toPlayer = new Vec3(toPlayer.x, 0.0, toPlayer.z);
                return toPlayer.dot(view) < 0.0;
            }
        }
        return false;
    }
}