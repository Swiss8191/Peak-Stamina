package com.peakstamina.compat.dualwielding;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import com.peakstamina.capabilities.StaminaCapability;
import com.peakstamina.config.StaminaConfig;
import com.peakstamina.data.StaminaData;
import com.peakstamina.handlers.core.ServerStaminaHandler;
import com.peakstamina.handlers.mechanics.WeightHandler;
import com.peakstamina.registry.StaminaAttributes;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;

public class DualWieldingCompat {

    private static boolean isLoaded = false;
    private static final Set<UUID> processedTicks = new HashSet<>();
    private static int lastTick = -1;
    private static Method getAttackCooldownProgressMethod;

    public static void init() {
        if (ModList.get().isLoaded("dualwielding")) {
            isLoaded = true;
            try {
                Class<?> playerAccessClass = Class.forName("net.dualwielding.access.PlayerAccess");
                getAttackCooldownProgressMethod = playerAccessClass.getMethod("getAttackCooldownProgressDualOffhand", float.class);
            } catch (Exception e) {
                System.err.println("[PeakStamina] Failed to reflect into DualWielding: " + e.getMessage());
            }
            NeoForge.EVENT_BUS.register(DualWieldingCompat.class);
        }
    }

    public static boolean isLoaded() {
        return isLoaded;
    }

    @SubscribeEvent
    public static void onLivingAttack(LivingIncomingDamageEvent event) {
        if (!isLoaded || !StaminaConfig.COMMON.enableStamina.get() || getAttackCooldownProgressMethod == null) return;
        
        if (event.getSource().getEntity() instanceof Player player && !player.level().isClientSide()) {
            try {
                float progress = (float) getAttackCooldownProgressMethod.invoke(player, 0.0f);
                
                if (progress == 0.0f) {
                    ItemStack weapon = player.getOffhandItem();
                    
                    if (player.getCooldowns().isOnCooldown(weapon.getItem())) {
                        event.setCanceled(true);
                        return;
                    }

                    int currentTick = player.tickCount;
                    if (currentTick != lastTick) {
                        processedTicks.clear();
                        lastTick = currentTick;
                    }
                    
                    if (processedTicks.contains(player.getUUID())) return; 
                    processedTicks.add(player.getUUID());
                    
                    float attackCost = StaminaConfig.COMMON.depletionAttack.get().floatValue();

                    if (StaminaConfig.COMMON.attackCostScalesWithWeight.get()) {
                        double wepWeight = WeightHandler.getItemWeight(weapon, StaminaConfig.COMMON.autoWeightBase.get()) / Math.max(1, weapon.getCount());
                        double normalizer = StaminaConfig.COMMON.attackWeightNormalizer.get();
                        double scaleFactor = StaminaConfig.COMMON.attackWeightScaleFactor.get();
                        double minMult = StaminaConfig.COMMON.attackWeightMinMultiplier.get();
                        double maxMult = StaminaConfig.COMMON.attackWeightMaxMultiplier.get();

                        double weightMult = 1.0 + (((wepWeight - normalizer) / normalizer) * scaleFactor);
                        weightMult = Math.max(minMult, Math.min(maxMult, weightMult)); 
                        attackCost *= (float) weightMult;
                    }

                    attackCost = ServerStaminaHandler.applyTirelessDiscount(weapon, attackCost);
                    double attackMult = ServerStaminaHandler.getAttributeValue(player, StaminaAttributes.ATTACK_COST_MULTIPLIER, 1.0);
                    
                    if (attackCost != 0) {
                        StaminaData cap = player.getData(StaminaCapability.STAMINA);
                        ServerStaminaHandler.processActionCost(player, cap, attackCost, attackMult);

                        if (cap.stamina <= 0 && attackCost > 0 && StaminaConfig.COMMON.enableAttackCooldownWhenExhausted.get()) {
                            int cd = StaminaConfig.COMMON.exhaustedAttackCooldownDuration.get();
                            if (cd > 0) {
                                player.getCooldowns().addCooldown(weapon.getItem(), cd);
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }
}