package com.peakstamina.network.packets;

import java.util.function.Supplier;

import com.peakstamina.capabilities.StaminaCapability;
import com.peakstamina.config.StaminaConfig;
import com.peakstamina.handlers.core.ServerStaminaHandler;
import com.peakstamina.handlers.mechanics.WeightHandler;
import com.peakstamina.registry.StaminaAttributes;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;

public class PacketMissedAttack {

    private final boolean isOffhand;

    public PacketMissedAttack(boolean isOffhand) {
        this.isOffhand = isOffhand;
    }

    public PacketMissedAttack() {
        this(false);
    }

    public static void encode(PacketMissedAttack msg, FriendlyByteBuf buf) {
        buf.writeBoolean(msg.isOffhand);
    }

    public static PacketMissedAttack decode(FriendlyByteBuf buf) {
        return new PacketMissedAttack(buf.readBoolean());
    }

    private static boolean isWeaponOrTool(ItemStack stack) {
        net.minecraft.world.item.Item item = stack.getItem();
        return item instanceof net.minecraft.world.item.TieredItem ||
               item instanceof net.minecraft.world.item.SwordItem ||
               item instanceof net.minecraft.world.item.TridentItem;
    }

    public static void handle(PacketMissedAttack msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null || !ServerStaminaHandler.isStaminaEnabledFor(player)) return;

            ItemStack weapon = msg.isOffhand ? player.getOffhandItem() : player.getMainHandItem();
            net.minecraft.world.item.Item weaponItem = weapon.getItem();
            
            if (StaminaConfig.COMMON.missedAttackRequiresWeapon.get() && !isWeaponOrTool(weapon)) return;
            if (player.getCooldowns().isOnCooldown(weaponItem)) return;

            float cost = StaminaConfig.COMMON.depletionMissedAttack.get().floatValue();

            if (StaminaConfig.COMMON.missedAttackCostScalesWithWeight.get()) {
                double wepWeight = WeightHandler.getItemWeight(weapon, StaminaConfig.COMMON.autoWeightBase.get()) / Math.max(1, weapon.getCount());
                
                double normalizer = StaminaConfig.COMMON.missedAttackWeightNormalizer.get();
                double scaleFactor = StaminaConfig.COMMON.missedAttackWeightScaleFactor.get();
                double minMult = StaminaConfig.COMMON.missedAttackWeightMinMultiplier.get();
                double maxMult = StaminaConfig.COMMON.missedAttackWeightMaxMultiplier.get();

                double weightMult = 1.0 + (((wepWeight - normalizer) / normalizer) * scaleFactor);
                weightMult = Math.max(minMult, Math.min(maxMult, weightMult)); 
                cost *= (float) weightMult;
            }
            
            cost = ServerStaminaHandler.applyTirelessDiscount(weapon, cost);
            final float finalBaseCost = cost;
            
            if (finalBaseCost > 0) {
                 player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                    double missedMult = ServerStaminaHandler.getAttributeValue(player, StaminaAttributes.MISSED_ATTACK_COST_MULTIPLIER.get(), 1.0);
                    
                    ServerStaminaHandler.processActionCost(player, cap, finalBaseCost, missedMult);

                    if (cap.stamina <= 0 && StaminaConfig.COMMON.enableAttackCooldownWhenExhausted.get()) {
                        int cd = StaminaConfig.COMMON.exhaustedAttackCooldownDuration.get();
                        if (cd > 0) {
                            player.getCooldowns().addCooldown(weaponItem, cd);
                        }
                    }
                });
            }
        });
        ctx.get().setPacketHandled(true);
    }
}