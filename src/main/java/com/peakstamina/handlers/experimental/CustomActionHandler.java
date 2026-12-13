package com.peakstamina.handlers.experimental;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import com.peakstamina.capabilities.StaminaCapability;
import com.peakstamina.config.ExperimentalConfig;
import com.peakstamina.config.StaminaConfig;
import com.peakstamina.handlers.core.ServerStaminaHandler;
import com.peakstamina.network.StaminaNetwork;
import com.peakstamina.network.packets.PacketSyncStamina;
import com.peakstamina.peakStaminaMod;
import com.peakstamina.registry.StaminaAttributes;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraftforge.event.entity.EntityMountEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.ItemFishedEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;

@Mod.EventBusSubscriber(modid = peakStaminaMod.MODID)
public class CustomActionHandler {

    private static class ActionRule {
        String type;
        String arg;
        double cost;

        ActionRule(String type, String arg, double cost) {
            this.type = type;
            this.arg = arg;
            this.cost = cost;
        }
    }

    private static final List<ActionRule> RULES_CACHE = new ArrayList<>();

    public static void refreshCache() {
        RULES_CACHE.clear();
        List<? extends String> configs = ExperimentalConfig.EXPERIMENTAL.customActionHooks.get();
        for (String entry : configs) {
            try {
                String[] parts = entry.split(";");
                if (parts.length >= 3) {
                    RULES_CACHE.add(new ActionRule(
                            parts[0].trim().toUpperCase(),
                            parts[1].trim(),
                            Double.parseDouble(parts[2].trim())
                    ));
                }
            } catch (Exception e) { e.printStackTrace(); }
        }
    }

    @SubscribeEvent
    public static void onMount(EntityMountEvent event) {
        if (!event.isMounting() || !(event.getEntityMounting() instanceof ServerPlayer player)) return;
        
        String entityId = ForgeRegistries.ENTITY_TYPES.getKey(event.getEntityBeingMounted().getType()).toString();
        if (!processAction(player, "MOUNT", entityId)) {
            event.setCanceled(true); // Stop them from mounting
        }
    }

    @SubscribeEvent
    public static void onEntityInteract(PlayerInteractEvent.EntityInteract event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        String entityId = ForgeRegistries.ENTITY_TYPES.getKey(event.getTarget().getType()).toString();
        if (!processAction(player, "INTERACT_ENTITY", entityId)) {
            event.setCanceled(true); // Stop them from interacting
        }
    }

    @SubscribeEvent
    public static void onHurt(LivingHurtEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;

        String damageType = event.getSource().getMsgId(); // e.g. "fall", "mob", "lava"
        processAction(player, "HURT", damageType); 

    }

    @SubscribeEvent
    public static void onFish(ItemFishedEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        
        if (!processAction(player, "FISH", "ANY")) {
            event.setCanceled(true); // Stop them from pulling the fish in
        }
    }

    @SubscribeEvent
    public static void onEntityKill(net.minecraftforge.event.entity.living.LivingDeathEvent event) {
        if (event.getSource().getEntity() instanceof ServerPlayer player) {
            net.minecraft.resources.ResourceLocation entityId = ForgeRegistries.ENTITY_TYPES.getKey(event.getEntity().getType());
            String idString = entityId != null ? entityId.toString() : "ANY";
            
            processAction(player, "KILL_ENTITY", idString);
        }
    }

    @SubscribeEvent
    public static void onBlockInteract(PlayerInteractEvent.RightClickBlock event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            net.minecraft.resources.ResourceLocation blockId = ForgeRegistries.BLOCKS.getKey(event.getLevel().getBlockState(event.getPos()).getBlock());
            String idString = blockId != null ? blockId.toString() : "";
            
            if (!processAction(player, "INTERACT_BLOCK", idString)) {
                event.setCanceled(true);
                event.setCancellationResult(net.minecraft.world.InteractionResult.FAIL);
            }
        }
    }

    @SubscribeEvent
    public static void onSpecificBlockBreak(net.minecraftforge.event.level.BlockEvent.BreakEvent event) {
        if (event.getPlayer() instanceof ServerPlayer player) {
            net.minecraft.resources.ResourceLocation blockId = ForgeRegistries.BLOCKS.getKey(event.getState().getBlock());
            String idString = blockId != null ? blockId.toString() : "";
            
            if (!processAction(player, "BREAK_BLOCK_SPECIFIC", idString)) {
                event.setCanceled(true);
            }
        }
    }

    private static boolean processAction(ServerPlayer player, String type, String currentArg) {
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) return true;
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) return true;

        ActionRule matchedRule = null;

        for (ActionRule rule : RULES_CACHE) {
            if (rule.type.equals(type) && rule.arg.equalsIgnoreCase(currentArg)) {
                matchedRule = rule;
                break;
            }
        }

        if (matchedRule == null) {
            for (ActionRule rule : RULES_CACHE) {
                if (rule.type.equals(type) && rule.arg.equalsIgnoreCase("ANY")) {
                    matchedRule = rule;
                    break;
                }
            }
        }

        if (matchedRule != null) {
            double baseCost = matchedRule.cost;
            if (baseCost == 0) return true;

            AtomicBoolean isAllowed = new AtomicBoolean(true);

            player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                double finalCost;

                if (baseCost > 0) {
                    double usageMult = 1.0;
                    AttributeInstance usageAttr = player.getAttribute(StaminaAttributes.GLOBAL_STAMINA_USAGE.get());
                    if (usageAttr != null) usageMult = usageAttr.getValue();
                    finalCost = baseCost * usageMult;
                } else {
                    double actionRecoveryMult = 1.0;
                    AttributeInstance recAttr = player.getAttribute(StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get());
                    if (recAttr != null) actionRecoveryMult = recAttr.getValue();
                    finalCost = baseCost * actionRecoveryMult;
                }

                if (baseCost > 0 && (cap.stamina + cap.bonusStamina) < finalCost) {
                    isAllowed.set(false);
                    return;
                }

                if (baseCost > 0) {
                    ServerStaminaHandler.consumeStamina(cap, (float) finalCost);

                    int baseDelay = StaminaConfig.COMMON.recoveryDelay.get();
                    double delayMult = 1.0;
                    AttributeInstance delayAttr = player.getAttribute(StaminaAttributes.REGEN_DELAY_MULTIPLIER.get());
                    if (delayAttr != null) delayMult = delayAttr.getValue();
                    
                    cap.staminaRegenDelay = (int) (baseDelay * delayMult);
                } else {
                    cap.stamina -= (float) finalCost; 
                }

                if (cap.stamina < 0) cap.stamina = 0;
                if (cap.stamina > cap.maxStamina) cap.stamina = cap.maxStamina;

                StaminaNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new PacketSyncStamina(cap.stamina, cap.maxStamina, cap.fatiguePenalty, cap.currentHungerPenalty, cap.poisonPenalty, cap.weightPenalty, cap.exhaustionCooldown, cap.bonusStamina, cap.penaltyValues, cap.activeBuffs));
            });

            return isAllowed.get(); 
        }
        return true;
    }
}