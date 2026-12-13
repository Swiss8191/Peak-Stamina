package com.peakstamina.network.packets;

import com.peakstamina.capabilities.StaminaCapability;
import com.peakstamina.config.StaminaConfig;
import com.peakstamina.data.StaminaData;
import com.peakstamina.handlers.core.ServerStaminaHandler;
import com.peakstamina.handlers.mechanics.WeightHandler;
import com.peakstamina.peakStaminaMod;
import com.peakstamina.registry.StaminaAttributes;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.handling.IPayloadContext;

public record PacketMissedAttack(boolean isOffhand) implements CustomPacketPayload {

    public PacketMissedAttack() {
        this(false);
    }

    public static final Type<PacketMissedAttack> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(peakStaminaMod.MODID, "missed_attack"));
    
    public static final StreamCodec<FriendlyByteBuf, PacketMissedAttack> STREAM_CODEC = StreamCodec.of(
        (buf, msg) -> buf.writeBoolean(msg.isOffhand),
        buf -> new PacketMissedAttack(buf.readBoolean())
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static boolean isWeaponOrTool(ItemStack stack) {
        net.minecraft.world.item.Item item = stack.getItem();
        return item instanceof net.minecraft.world.item.TieredItem ||
               item instanceof net.minecraft.world.item.SwordItem ||
               item instanceof net.minecraft.world.item.TridentItem;
    }

    public void handle(IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (ctx.flow().isServerbound()) {
                ServerPlayer player = (ServerPlayer) ctx.player();
                if (player == null || !StaminaConfig.COMMON.enableStamina.get()) return;
                
                if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) return;
                if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) return;
                if (ServerStaminaHandler.hasInfiniteStamina(player)) return;

                ItemStack weapon = isOffhand ? player.getOffhandItem() : player.getMainHandItem();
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

                if (cost != 0) {
                    StaminaData cap = player.getData(StaminaCapability.STAMINA);
                    double missedMult = ServerStaminaHandler.getAttributeValue(player, StaminaAttributes.MISSED_ATTACK_COST_MULTIPLIER, 1.0);
            
                    ServerStaminaHandler.processActionCost(player, cap, cost, missedMult);

                    if (cap.stamina <= 0 && cost > 0 && StaminaConfig.COMMON.enableAttackCooldownWhenExhausted.get()) {
                        int cd = StaminaConfig.COMMON.exhaustedAttackCooldownDuration.get();
                        if (cd > 0) {
                            player.getCooldowns().addCooldown(weaponItem, cd);
                        }
                    }
                }
            }
        });
    }
}