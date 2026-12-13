package com.peakstamina.compat.dualwielding;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import com.peakstamina.capabilities.StaminaCapability;
import com.peakstamina.config.StaminaConfig;
import com.peakstamina.handlers.core.ServerStaminaHandler;
import com.peakstamina.handlers.mechanics.WeightHandler;
import com.peakstamina.registry.StaminaAttributes;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;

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
            MinecraftForge.EVENT_BUS.register(DualWieldingCompat.class);
        }
    }

    public static boolean isLoaded() {
        return isLoaded;
    }

    @SubscribeEvent
    public static void onLivingAttack(LivingAttackEvent event) {
        if (!isLoaded || !StaminaConfig.COMMON.enableStamina.get() || getAttackCooldownProgressMethod == null) return;
        
        if (event.getSource().getEntity() instanceof Player player && !player.level().isClientSide) {
            
            try {
                // Check if offhand cooldown was just reset (progress == 0.0f)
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
                    double attackMult = ServerStaminaHandler.getAttributeValue(player, StaminaAttributes.ATTACK_COST_MULTIPLIER.get(), 1.0);
                    
                    if (attackCost != 0) {
                        final float finalAttackCost = attackCost;
                        player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                            ServerStaminaHandler.processActionCost(player, cap, finalAttackCost, attackMult);
                            
                            // Check for exhaustion weapon punishment
                            if (cap.stamina <= 0 && finalAttackCost > 0 && StaminaConfig.COMMON.enableAttackCooldownWhenExhausted.get()) {
                                int cd = StaminaConfig.COMMON.exhaustedAttackCooldownDuration.get();
                                if (cd > 0) {
                                    player.getCooldowns().addCooldown(weapon.getItem(), cd);
                                }
                            }
                        });
                    }
                }
            } catch (Exception e) {
                // Ignore reflection cast exceptions during combat loop if entity is unsupported
            }
        }
    }
}