package com.peakstamina.handlers.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.peakstamina.capabilities.StaminaCapability;
import com.peakstamina.compat.parcool.ParCoolCompat;
import com.peakstamina.compat.walljump.WallJumpCompat;
import com.peakstamina.config.StaminaConfig;
import com.peakstamina.config.StaminaLists;
import com.peakstamina.handlers.mechanics.WeightHandler;
import com.peakstamina.network.StaminaNetwork;
import com.peakstamina.network.packets.PacketSyncStamina;
import com.peakstamina.peakStaminaMod;
import com.peakstamina.registry.StaminaAttributes;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.ToolActions;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.event.entity.living.ShieldBlockEvent;
import net.minecraftforge.event.entity.player.AttackEntityEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;

@Mod.EventBusSubscriber(modid = peakStaminaMod.MODID)
public class ServerStaminaHandler {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final UUID EXHAUSTED_SPEED_UUID = UUID.fromString("73411111-2222-3333-4444-555555555555");

    private static List<UniversalPenaltyData> cachedUniversalPenalties = null;
    private static List<UniversalBuffData> cachedUniversalBuffs = null;
    private static List<ExhaustionPenaltyData> cachedExhaustionPenalties = null;
    private static List<ExhaustionPenaltyData> cachedFullStaminaBuffs = null;
    private static final Map<Item, Map<String, Float>> ITEM_COST_CACHE = new HashMap<>();
    private static final Map<net.minecraft.tags.TagKey<Item>, Map<String, Float>> TAG_COST_CACHE = new HashMap<>();


    private static class UniversalPenaltyData {

        String type;
        String key;
        String[] nbtPath;
        boolean isInstant;
        boolean isMultiplier;
        boolean isReverse;
        double threshold;
        double worstValue;
        float maxPenalty;
        MobEffect effect;
    }

    private static class UniversalBuffData {

        String type;
        String key;
        String actionMode;
        String[] nbtPath;
        MobEffect effect;
        double threshold;
        double limitOrCooldown;
        float amount;
        float burstAmount;
        float scalingFactor;
    }

    public static class ConsumableData {
        public double instantAmount = 0.0;
        public double regenAmount = 0.0;
        public double penaltyResistStrength = 0.0;
        public double poisonAmount = 0.0;
        public double bonusAmount = 0.0;
        public int durationTicks = 0;
        public boolean isInstant = false;
        public boolean isRegen = false;
        public boolean isPenalty = false;
        public boolean isPoison = false;
        public boolean isBonus = false;
        public List<java.util.AbstractMap.SimpleEntry<String, Double>> specificCures = new ArrayList<>();
        public List<StaminaCapability.BuffInstance> attributeBuffs = new ArrayList<>();
    }

    private static class ConsumableEntry {
        public final Item item;
        public final CompoundTag nbt;
        public final ConsumableData data;

        public ConsumableEntry(Item item, CompoundTag nbt, ConsumableData data) {
            this.item = item;
            this.nbt = nbt;
            this.data = data;
        }
    }

    private static final List<ConsumableEntry> CONSUMABLE_CACHE = new ArrayList<>();

    public static ConsumableData getConsumableData(ItemStack stack) {
        if (stack.isEmpty()) return null;
        for (ConsumableEntry entry : CONSUMABLE_CACHE) {
            if (stack.is(entry.item)) {
                if (entry.nbt == null) {
                    return entry.data;
                } else if (stack.hasTag() && net.minecraft.nbt.NbtUtils.compareNbt(entry.nbt, stack.getTag(), true)) {
                    return entry.data;
                }
            }
        }
        return null;
    }

    private static class ExhaustionPenaltyData {
        net.minecraft.world.entity.ai.attributes.Attribute attribute;
        MobEffect effect;
        String attrName;
        double amount;
        int durationTicks;
        AttributeModifier.Operation operation;
        UUID uuid;
    }

    public static void refreshAllCaches() {
        refreshUniversalCache(StaminaLists.LISTS.universalPenalties.get());
        refreshBuffCache(StaminaLists.LISTS.universalBuffs.get());
        refreshExhaustionCache(StaminaLists.LISTS.customExhaustionPenalties.get());
        refreshFullStaminaBuffCache(StaminaLists.LISTS.customFullStaminaBuffs.get());
        refreshItemCostCache(StaminaLists.LISTS.itemCosts.get(), StaminaLists.LISTS.itemCostTags.get());
        refreshConsumableCache(StaminaLists.LISTS.consumableValues.get());
        ParCoolCompat.refreshCache();
        WallJumpCompat.refreshCache();
    }

    public static void consumeStamina(StaminaCapability cap, float amount) {
        if (amount <= 0) {
            return;
        }
        if (cap.bonusStamina > 0) {
            if (cap.bonusStamina >= amount) {
                cap.bonusStamina -= amount;
                return;
            } else {
                amount -= cap.bonusStamina;
                cap.bonusStamina = 0;
            }
        }
        cap.stamina -= amount;
    }

    private static void sync(net.minecraft.server.level.ServerPlayer player, StaminaCapability cap) {
        StaminaNetwork.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new PacketSyncStamina(cap.stamina, cap.maxStamina, cap.fatiguePenalty, cap.currentHungerPenalty, cap.poisonPenalty, cap.weightPenalty, cap.exhaustionCooldown, cap.bonusStamina, cap.penaltyValues, cap.activeBuffs));
    }

    private static boolean hasInfiniteStamina(LivingEntity entity) {
        List<? extends String> effects = StaminaLists.LISTS.infiniteStaminaEffects.get();
        for (String id : effects) {
            if (id == null || id.trim().isEmpty()) continue;
            ResourceLocation loc = ResourceLocation.tryParse(id.trim());
            if (loc != null && ForgeRegistries.MOB_EFFECTS.containsKey(loc)) {
                MobEffect effect = ForgeRegistries.MOB_EFFECTS.getValue(loc);
                if (effect != null && entity.hasEffect(effect)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static void refreshItemCostCache(List<? extends String> itemCosts, List<? extends String> tagCosts) {
        ITEM_COST_CACHE.clear();
        TAG_COST_CACHE.clear();

        for (String entry : itemCosts) {
            try {
                String[] parts = entry.split(";");
                if (parts.length < 3) {
                    continue;
                }
                ResourceLocation loc = ResourceLocation.tryParse(parts[0].trim());
                if (loc != null && ForgeRegistries.ITEMS.containsKey(loc)) {
                    Item item = ForgeRegistries.ITEMS.getValue(loc);
                    Map<String, Float> costs = new HashMap<>();
                    for (int i = 1; i < parts.length - 1; i += 2) {
                        if (parts[i].trim().equalsIgnoreCase("BLOCK") && i + 2 < parts.length) {
                            costs.put("BLOCK_BASE", Float.parseFloat(parts[i + 1].trim()));
                            costs.put("BLOCK_MULT", Float.parseFloat(parts[i + 2].trim()));
                            i++; // Skip the extra arg
                        } else {
                            costs.put(parts[i].trim().toUpperCase(), Float.parseFloat(parts[i + 1].trim()));
                        }
                    }
                    ITEM_COST_CACHE.put(item, costs);
                }
            } catch (Exception ignored) {
            }
        }

        for (String entry : tagCosts) {
            try {
                String[] parts = entry.split(";");
                if (parts.length < 3) {
                    continue;
                }
                ResourceLocation loc = ResourceLocation.tryParse(parts[0].trim());
                if (loc != null) {
                    net.minecraft.tags.TagKey<Item> tagKey = net.minecraft.tags.TagKey.create(ForgeRegistries.ITEMS.getRegistryKey(), loc);
                    Map<String, Float> costs = new HashMap<>();
                    for (int i = 1; i < parts.length - 1; i += 2) {
                        if (parts[i].trim().equalsIgnoreCase("BLOCK") && i + 2 < parts.length) {
                            costs.put("BLOCK_BASE", Float.parseFloat(parts[i + 1].trim()));
                            costs.put("BLOCK_MULT", Float.parseFloat(parts[i + 2].trim()));
                            i++;
                        } else {
                            costs.put(parts[i].trim().toUpperCase(), Float.parseFloat(parts[i + 1].trim()));
                        }
                    }
                    TAG_COST_CACHE.put(tagKey, costs);
                }
            } catch (Exception ignored) {
            }
        }
    }

    public static void refreshConsumableCache(List<? extends String> consumableConfig) {
        CONSUMABLE_CACHE.clear();
        for (String entry : consumableConfig) {
            try {
                String[] parts = entry.split(";");
                if (parts.length < 2) {
                    continue;
                }

                String itemPart = parts[0].trim();
                CompoundTag nbt = null;

                if (itemPart.contains("{")) {
                    int braceIndex = itemPart.indexOf('{');
                    String nbtStr = itemPart.substring(braceIndex);
                    itemPart = itemPart.substring(0, braceIndex);
                    try {
                        nbt = net.minecraft.nbt.TagParser.parseTag(nbtStr);
                    } catch (Exception e) {
                        LOGGER.error("Failed to parse NBT for consumable: " + nbtStr, e);
                    }
                }

                ResourceLocation loc = ResourceLocation.tryParse(itemPart);
                if (loc != null && ForgeRegistries.ITEMS.containsKey(loc)) {
                    Item item = ForgeRegistries.ITEMS.getValue(loc);
                    ConsumableData data = new ConsumableData();

                    for (int i = 1; i < parts.length; i++) {
                        String token = parts[i].trim().toUpperCase();
                        if (token.equals("INSTANT") && i + 1 < parts.length) {
                            data.instantAmount = Double.parseDouble(parts[++i].trim());
                            data.isInstant = true;
                        } else if (token.equals("BONUS") && i + 1 < parts.length) {
                            data.bonusAmount = Double.parseDouble(parts[++i].trim());
                            data.isBonus = true;
                        } else if (token.equals("REGEN") && i + 2 < parts.length) {
                            data.regenAmount = Double.parseDouble(parts[++i].trim());
                            int sec = (int) Float.parseFloat(parts[++i].trim());
                            data.durationTicks = sec > 0 ? sec * 20 : -1;
                            data.isRegen = true;
                        } else if (token.equals("PENALTY") && i + 1 < parts.length) {
                            data.penaltyResistStrength = Double.parseDouble(parts[++i].trim());
                            data.isPenalty = true;
                        } else if (token.equals("POISON") && i + 1 < parts.length) {
                            data.poisonAmount = Double.parseDouble(parts[++i].trim());
                            data.isPoison = true;
                        } else if (token.equals("CURE") && i + 2 < parts.length) {
                            String target = parts[++i].trim();
                            double amount = Double.parseDouble(parts[++i].trim());
                            data.specificCures.add(new java.util.AbstractMap.SimpleEntry<>(target, amount));
                        } else if (token.equals("ATTRIBUTE") && i + 4 < parts.length) {
                            String attrName = parts[++i].trim();
                            int op = (int) Double.parseDouble(parts[++i].trim());
                            double amount = Double.parseDouble(parts[++i].trim());
                            int durationTicks = (int) Double.parseDouble(parts[++i].trim()) * 20; 
                            data.attributeBuffs.add(new StaminaCapability.BuffInstance(attrName, amount, op, durationTicks, ""));
                        }
                    }
                    CONSUMABLE_CACHE.add(new ConsumableEntry(item, nbt, data));
                }
            } catch (Exception e) {
                LOGGER.error("Failed to parse consumable modifier: " + entry, e);
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLogin(PlayerEvent.PlayerLoggedInEvent event) {
        updateMaxStaminaAttribute(event.getEntity());

        if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
            if (player.server.isSingleplayer() || player.hasPermissions(2)) {
                com.peakstamina.handlers.core.ConfigMigrator.checkAndSilentlyResolve();
                if (com.peakstamina.handlers.core.ConfigMigrator.isOutdated()) {
                    player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§c[Peak Stamina] Warning: Your config files are outdated! Please open the In-Game Config to migrate them."));
                }
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerClone(PlayerEvent.Clone event) {
        updateMaxStaminaAttribute(event.getEntity());
    }

    private static void updateMaxStaminaAttribute(Player player) {
        if (player.level().isClientSide) {
            return;
        }
        AttributeInstance attr = player.getAttribute(StaminaAttributes.MAX_STAMINA.get());
        if (attr != null) {
            attr.setBaseValue(StaminaConfig.COMMON.initialMaxStamina.get());
        }
    }

    public static int getRecoveryDelay(Player player) {
        int baseDelay = StaminaConfig.COMMON.recoveryDelay.get();
        double mult = getAttributeValue(player, StaminaAttributes.REGEN_DELAY_MULTIPLIER.get(), 1.0);
        return (int) (baseDelay * mult);
    }

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (!StaminaConfig.COMMON.enableStamina.get()) {
            return;
        }

        Player player = event.player;
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
            return;
        }
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
            return;
        }

        if (event.phase == TickEvent.Phase.END) {
            if (player.getPersistentData().contains("peak_stamina_restore_sprint")) {
                player.getPersistentData().remove("peak_stamina_restore_sprint");
                if (!player.isSprinting() && !player.isCrouching()) {
                    player.setSprinting(true);
                }
            }

            if (player.onClimbable() && player.isShiftKeyDown() && StaminaConfig.COMMON.enableSlowClimb.get()) {
                double speedMult = StaminaConfig.COMMON.slowClimbSpeed.get();
                AttributeInstance climbAttr = player.getAttribute(StaminaAttributes.SLOW_CLIMB_SPEED.get());
                if (climbAttr != null) {
                    speedMult *= climbAttr.getValue();
                }
                if (Math.abs(speedMult - 1.0) > 0.001) {
                    player.setDeltaMovement(player.getDeltaMovement().scale(speedMult));
                }
            }

            // sinking
            if (player.isInWater() && StaminaConfig.COMMON.sinkInWaterWhenExhausted.get()) {
                player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                    if (cap.stamina <= 0) {
                        Vec3 motion = player.getDeltaMovement();

                        if (motion.y < 0.15) {
                            double sinkGravity = StaminaConfig.COMMON.exhaustedWaterGravity.get();
                            player.setDeltaMovement(motion.x, Math.min(motion.y, sinkGravity), motion.z);
                        }
                    }
                });
            }

            player.getPersistentData().putDouble("peak_last_x", player.getX());
            player.getPersistentData().putDouble("peak_last_y", player.getY());
            player.getPersistentData().putDouble("peak_last_z", player.getZ());

            return;
        }

        if (event.phase != TickEvent.Phase.START || player.level().isClientSide) {
            return;
        }

        if (player.tickCount % 20 == 0) {
            if (StaminaConfig.COMMON.enableWeightSystem.get()) {
                double rawWeight = WeightHandler.calculateTotalWeight(player);
                double weightMult = getAttributeValue(player, StaminaAttributes.WEIGHT_CALC_MULTIPLIER.get(), 1.0);
                double effectiveWeight = rawWeight * weightMult;

                AttributeInstance weightAttr = player.getAttribute(StaminaAttributes.CURRENT_WEIGHT.get());
                if (weightAttr != null) {
                    weightAttr.setBaseValue(effectiveWeight);
                }

                double weightLimitAttr = getAttributeValue(player, StaminaAttributes.WEIGHT_LIMIT.get(), 0.0);
                double bonus = weightLimitAttr / 2.0;
                double threshold = StaminaConfig.COMMON.weightPenaltyThreshold.get() + bonus;
                double limit = StaminaConfig.COMMON.weightPenaltyLimit.get() + (bonus * 2);
                
                double maxPen = StaminaConfig.COMMON.maxWeightPenaltyAmount.get();
                double maxWeightPenMult = getAttributeValue(player, StaminaAttributes.MAX_WEIGHT_PENALTY_MULTIPLIER.get(), 1.0);
                maxPen *= maxWeightPenMult;

                float newWeightPenalty = 0.0f;
                if (effectiveWeight > threshold) {
                    double range = limit - threshold;
                    if (range <= 0) {
                        range = 1.0;
                    }
                    double excess = effectiveWeight - threshold;
                    double ratio = Mth.clamp(excess / range, 0.0, 1.0);
                    newWeightPenalty = (float) (maxPen * ratio);
                }

                final float fPen = newWeightPenalty;
                player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> cap.weightPenalty = fPen);
            } else {
                AttributeInstance weightAttr = player.getAttribute(StaminaAttributes.CURRENT_WEIGHT.get());
                if (weightAttr != null) {
                    weightAttr.setBaseValue(0.0);
                }
                player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> cap.weightPenalty = 0.0f);
            }
        }

        player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
            ParCoolCompat.tick(player, cap);
            WallJumpCompat.tick(player, cap);

            if (!cap.activeBuffs.isEmpty()) {
                Iterator<StaminaCapability.BuffInstance> it = cap.activeBuffs.iterator();
                while (it.hasNext()) {
                    StaminaCapability.BuffInstance buff = it.next();
                    applyBuffModifier(player, buff);
                    if (buff.durationTicks > 0) {
                        buff.durationTicks--;
                        if (buff.durationTicks == 0) {
                            removeBuffModifier(player, buff);
                            it.remove();
                        }
                    }
                }
            }

            if (cap.bonusStamina > 0) {
                if (cap.bonusStaminaDecayTimer > 0) {
                    cap.bonusStaminaDecayTimer--;
                } else if (player.tickCount % 20 == 0) {
                    float decayAmount;
                    double bonusDecayRateMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_RATE.get(), 1.0);
                    float rawRate = StaminaConfig.COMMON.bonusStaminaDecayRate.get().floatValue() * (float) bonusDecayRateMult;
                    if (StaminaConfig.COMMON.bonusDecayScalesWithAmount.get()) {
                        decayAmount = cap.bonusStamina * rawRate;
                        if (decayAmount < 0.01f) {
                            decayAmount = 0.01f;
                        }
                    } else {
                        decayAmount = rawRate;
                    }

                    if (decayAmount > 0) {
                        cap.bonusStamina -= decayAmount;
                        if (cap.bonusStamina < 0) {
                            cap.bonusStamina = 0;
                        }
                    }
                }
            }

            double baseAttr = 100.0;
            AttributeInstance attr = player.getAttribute(StaminaAttributes.MAX_STAMINA.get());
            if (attr != null) {
                baseAttr = attr.getValue();
            }

            double regenMult = getAttributeValue(player, StaminaAttributes.STAMINA_REGEN.get(), 1.0);
            double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
            double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);
            double penaltyGainMult = getAttributeValue(player, StaminaAttributes.PENALTY_GAIN_MULTIPLIER.get(), 1.0);
            double penaltyDecayMult = getAttributeValue(player, StaminaAttributes.PENALTY_DECAY_MULTIPLIER.get(), 1.0);
            double penaltyAmountMult = getAttributeValue(player, StaminaAttributes.MAX_GLOBAL_PENALTY_MULTIPLIER.get(), 1.0);
            float minMax = StaminaConfig.COMMON.minMaxStamina.get().floatValue();
            float maxAllowedPenalty = (float) baseAttr - minMax;
            if (maxAllowedPenalty < 0) {
                maxAllowedPenalty = 0;
            }
            float currentModPenaltySum = 0.0f;
            if (cap.penaltyValues != null) {
                for (float f : cap.penaltyValues) {
                    currentModPenaltySum += f;
                }
            }

            if (cap.poisonPenalty > 0) {
                if (cap.poisonTimer > 0) {
                    cap.poisonTimer--;
                } else {
                    float poisonDecay = StaminaConfig.COMMON.poisonDecayRate.get().floatValue() * (float) penaltyDecayMult;
                    cap.poisonPenalty = Math.max(0.0f, cap.poisonPenalty - poisonDecay);
                }
            }

            float maxHungerPen = StaminaConfig.COMMON.maxHungerPenalty.get().floatValue();
            double maxHungerPenMult = getAttributeValue(player, StaminaAttributes.MAX_HUNGER_PENALTY_MULTIPLIER.get(), 1.0);
            maxHungerPen *= (float) maxHungerPenMult;

            float targetHungerPenalty = 0.0f;
            int foodLevel = player.getFoodData().getFoodLevel();
            int hungerThreshold = StaminaConfig.COMMON.hungerPenaltyThreshold.get();
            if (foodLevel <= hungerThreshold && hungerThreshold > 0) {
                targetHungerPenalty = ((float) (hungerThreshold - foodLevel) / (float) hungerThreshold) * maxHungerPen;
            }
            targetHungerPenalty *= (float) penaltyAmountMult;
            float decayRate = StaminaConfig.COMMON.penaltyDecayRate.get().floatValue() * (float) penaltyDecayMult;
            float buildupRate = StaminaConfig.COMMON.penaltyBuildupRate.get().floatValue() * (float) penaltyGainMult;

            if (cap.currentHungerPenalty < targetHungerPenalty) {
                float otherPenalties = cap.fatiguePenalty + cap.poisonPenalty + currentModPenaltySum + cap.weightPenalty;
                float room = Math.max(0, maxAllowedPenalty - otherPenalties);
                float effectiveTarget = Math.min(targetHungerPenalty, room);
                if (cap.currentHungerPenalty < effectiveTarget) {
                    cap.currentHungerPenalty += buildupRate;
                    if (cap.currentHungerPenalty > effectiveTarget) {
                        cap.currentHungerPenalty = effectiveTarget;
                    }
                }
            } else if (cap.currentHungerPenalty > targetHungerPenalty) {
                cap.currentHungerPenalty -= decayRate;
                if (cap.currentHungerPenalty < targetHungerPenalty) {
                    cap.currentHungerPenalty = targetHungerPenalty;
                }
            }

            if (cap.penaltyValues == null || cap.penaltyValues.length != cachedUniversalPenalties.size()) {
                float[] newArray = new float[cachedUniversalPenalties.size()];
                if (cap.penaltyValues != null) {
                    int copyLen = Math.min(cap.penaltyValues.length, cachedUniversalPenalties.size());
                    System.arraycopy(cap.penaltyValues, 0, newArray, 0, copyLen);
                }
                cap.penaltyValues = newArray;
                currentModPenaltySum = 0;
                for (float f : cap.penaltyValues) {
                    currentModPenaltySum += f;
                }
            }

            if (cap.buffCooldowns == null || cap.buffCooldowns.length != cachedUniversalBuffs.size()) {
                int[] newArray = new int[cachedUniversalBuffs.size()];
                if (cap.buffCooldowns != null) {
                    int copyLen = Math.min(cap.buffCooldowns.length, cachedUniversalBuffs.size());
                    System.arraycopy(cap.buffCooldowns, 0, newArray, 0, copyLen);
                }
                cap.buffCooldowns = newArray;
            }

            CompoundTag playerNBT = null;
            for (int i = 0; i < cachedUniversalPenalties.size(); i++) {
                UniversalPenaltyData data = cachedUniversalPenalties.get(i);
                float targetPenaltyVal = 0.0f;

                try {
                    double currentValue = Double.NaN;
                    if (data.type.equals("EFFECT")) {
                        if (data.effect != null && player.hasEffect(data.effect)) {
                            currentValue = player.getEffect(data.effect).getAmplifier();
                        } else {
                            currentValue = -1;
                        }
                    } else if (data.type.equals("NBT")) {
                        if (player.tickCount % 20 == 0) {
                            if (playerNBT == null) {
                                playerNBT = new CompoundTag();
                                player.saveWithoutId(playerNBT);
                            }
                            currentValue = getNbtValue(playerNBT, data.nbtPath);
                            cap.cachedNbtValues.put(data.key, currentValue);
                        } else {
                            currentValue = cap.cachedNbtValues.getOrDefault(data.key, Double.NaN);
                        }
                    }

                    if (!Double.isNaN(currentValue)) {
                        if (data.isMultiplier) {
                            double diff = 0.0;
                            if (data.isReverse) {
                                diff = data.threshold - currentValue;
                            } else {
                                diff = currentValue - data.threshold;
                            }

                            if (diff > 0) {
                                targetPenaltyVal = (float) (diff * data.maxPenalty);
                                if (data.worstValue > 0 && targetPenaltyVal > data.worstValue) {
                                    targetPenaltyVal = (float) data.worstValue;
                                }
                            }
                        } else {
                            float ratio = 0.0f;
                            if (data.isReverse) {
                                if (currentValue < data.threshold) {
                                    ratio = (float) ((data.threshold - currentValue) / (data.threshold - data.worstValue));
                                }
                            } else {
                                if (currentValue > data.threshold) {
                                    ratio = (float) ((currentValue - data.threshold) / (data.worstValue - data.threshold));
                                }
                            }
                            ratio = Mth.clamp(ratio, 0.0f, 1.0f);
                            targetPenaltyVal = data.maxPenalty * ratio;
                        }
                    }
                } catch (Exception ignored) {
                }

                targetPenaltyVal *= (float) penaltyAmountMult;
                if (data.isInstant) {
                    float sumOthers = currentModPenaltySum - cap.penaltyValues[i];
                    float totalNonMod = cap.fatiguePenalty + cap.currentHungerPenalty + cap.poisonPenalty + cap.weightPenalty;
                    float room = Math.max(0, maxAllowedPenalty - (totalNonMod + sumOthers));
                    float effectiveTarget = Math.min(targetPenaltyVal, room);
                    cap.penaltyValues[i] = effectiveTarget;
                } else {
                    float currentVal = cap.penaltyValues[i];
                    if (currentVal < targetPenaltyVal) {
                        float sumOthers = currentModPenaltySum - currentVal;
                        float totalNonMod = cap.fatiguePenalty + cap.currentHungerPenalty + cap.poisonPenalty + cap.weightPenalty;
                        float room = Math.max(0, maxAllowedPenalty - (totalNonMod + sumOthers));
                        float effectiveTarget = Math.min(targetPenaltyVal, room);

                        if (currentVal < effectiveTarget) {
                            currentVal += buildupRate;
                            if (currentVal > effectiveTarget) {
                                currentVal = effectiveTarget;
                            }
                        }
                    } else if (currentVal > targetPenaltyVal) {
                        currentVal -= decayRate;
                        if (currentVal > targetPenaltyVal) {
                            currentVal = targetPenaltyVal;
                        }
                    }
                    cap.penaltyValues[i] = currentVal;
                }
                currentModPenaltySum = currentModPenaltySum - cap.penaltyValues[i] + cap.penaltyValues[i];
            }

            float totalModPenalty = 0;
            if (cap.penaltyValues != null) {
                for (float f : cap.penaltyValues) {
                    totalModPenalty += f;
                }
            }

            float fatigueThresh = StaminaConfig.COMMON.fatigueThreshold.get().floatValue();
            if (cap.stamina <= (baseAttr * fatigueThresh)) {
                cap.fatigueTimer++;
                cap.penaltyRegenDelay = StaminaConfig.COMMON.penaltyRecoveryDelay.get();
            } else {
                cap.fatigueTimer = 0;
            }

            boolean isRecovering = cap.stamina > cap.lastTickStamina + 0.001f;
            int ticksBeforePenalty = StaminaConfig.COMMON.fatigueDurationToPenalty.get();

            if (cap.fatigueTimer > ticksBeforePenalty) {
                if (!isRecovering) {
                    float maxExertion = StaminaConfig.COMMON.maxExertionPenalty.get().floatValue();
                    maxExertion *= (float) penaltyAmountMult;
                    
                    double maxFatiguePenMult = getAttributeValue(player, StaminaAttributes.MAX_FATIGUE_PENALTY_MULTIPLIER.get(), 1.0);
                    maxExertion *= (float) maxFatiguePenMult;
                    
                    float otherPenalties = cap.currentHungerPenalty + cap.poisonPenalty + totalModPenalty + cap.weightPenalty;
                    float room = Math.max(0, maxAllowedPenalty - otherPenalties);
                    float effectiveMaxExertion = Math.min(maxExertion, room);
                    if (cap.fatiguePenalty < effectiveMaxExertion) {
                        float baseRate = StaminaConfig.COMMON.penaltyBaseRate.get().floatValue();
                        float curve = StaminaConfig.COMMON.penaltyCurveFactor.get().floatValue();
                        baseRate *= (float) penaltyGainMult;
                        float ticksExceeded = (float) (cap.fatigueTimer - ticksBeforePenalty);
                        float exponentialRate = baseRate * (float) Math.exp(ticksExceeded / curve);
                        cap.fatiguePenalty += exponentialRate;
                        if (cap.fatiguePenalty > effectiveMaxExertion) {
                            cap.fatiguePenalty = effectiveMaxExertion;
                        }
                    }
                }
            } else if (cap.fatigueTimer == 0 && cap.fatiguePenalty > 0) {
                if (StaminaConfig.COMMON.sleepMode.get() != StaminaConfig.SleepMode.HARDCORE) {
                    if (cap.penaltyRegenDelay > 0) {
                        cap.penaltyRegenDelay--;
                    } else {
                        cap.fatiguePenalty = Math.max(0.0f, cap.fatiguePenalty - decayRate);
                    }
                }
            }

            float effectiveMax = (float) baseAttr - cap.fatiguePenalty - cap.currentHungerPenalty - cap.poisonPenalty - totalModPenalty - cap.weightPenalty;
            if (effectiveMax < minMax) {
                effectiveMax = minMax;
            }
            cap.maxStamina = effectiveMax;
            double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY.get(), 1.0);
            float maxBonus = cap.maxStamina * (float) capacityMult;
            if (cap.bonusStamina > maxBonus) {
                cap.bonusStamina = maxBonus;
            }

            for (int i = 0; i < cachedUniversalBuffs.size(); i++) {
                UniversalBuffData data = cachedUniversalBuffs.get(i);
                boolean isPassive = data.actionMode.startsWith("PASSIVE");
                boolean isBoth = data.actionMode.startsWith("BOTH");
                boolean isBurst = data.actionMode.startsWith("BURST");
                boolean isMultiplier = data.actionMode.endsWith("_MULTIPLIER");

                if (isPassive && player.tickCount % 20 != 0) {
                    continue;
                }

                try {
                    double currentValue = Double.NaN;
                    if (data.type.equals("EFFECT")) {
                        if (data.effect != null && player.hasEffect(data.effect)) {
                            currentValue = player.getEffect(data.effect).getAmplifier();
                        } else {
                            currentValue = -1;
                        }
                    } else if (data.type.equals("NBT")) {
                        if (player.tickCount % 20 == 0) {
                            if (playerNBT == null) {
                                playerNBT = new CompoundTag();
                                player.saveWithoutId(playerNBT);
                            }
                            currentValue = getNbtValue(playerNBT, data.nbtPath);
                            cap.cachedNbtValues.put(data.key, currentValue);
                        } else {
                            currentValue = cap.cachedNbtValues.getOrDefault(data.key, Double.NaN);
                        }
                    }

                    if (!Double.isNaN(currentValue)) {
                        boolean conditionMet = false;
                        if (data.actionMode.contains("_OVER")) {
                            conditionMet = currentValue > data.threshold;
                        } else if (data.actionMode.contains("_UNDER")) {
                            conditionMet = currentValue < data.threshold;
                        }

                        if (conditionMet) {
                            float multiplier = 1.0f;
                            if (isMultiplier) {
                                float diff = (float) Math.abs(currentValue - data.threshold);
                                multiplier = 1.0f + (diff * (data.scalingFactor - 1.0f));
                                if (multiplier < 0.0f) {
                                    multiplier = 0.0f;
                                }
                            }

                            float effectiveAmount = data.amount * multiplier;
                            float effectiveBurst = data.burstAmount * multiplier;
                            float effectiveCap = (isMultiplier && !isBurst) ? (float) data.limitOrCooldown * multiplier : (float) data.limitOrCooldown;
                            boolean canRegenPassively = StaminaConfig.COMMON.universalBuffRegenWhileActive.get() || cap.staminaRegenDelay <= 0;

                            if (isBoth || isBurst) {
                                if (cap.buffCooldowns[i] == 0) {
                                    float burstVal = isBoth ? effectiveBurst : effectiveAmount;
                                    cap.bonusStamina += burstVal;
                                    if (cap.bonusStamina > maxBonus) {
                                        cap.bonusStamina = maxBonus;
                                    }
                                    double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY.get(), 1.0);
                                    cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
                                    cap.buffCooldowns[i] = 1;
                                }

                                if (isBoth && player.tickCount % 20 == 0 && canRegenPassively) {
                                    float targetCap = Math.min(effectiveCap, maxBonus);
                                    if (cap.bonusStamina < targetCap) {
                                        cap.bonusStamina += effectiveAmount;
                                        if (cap.bonusStamina > targetCap) {
                                            cap.bonusStamina = targetCap;
                                        }
                                        double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY.get(), 1.0);
                                        cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
                                    }
                                }
                            } else if (isPassive) {
                                if (canRegenPassively) {
                                    float targetCap = Math.min(effectiveCap, maxBonus);
                                    if (cap.bonusStamina < targetCap) {
                                        cap.bonusStamina += effectiveAmount;
                                        if (cap.bonusStamina > targetCap) {
                                            cap.bonusStamina = targetCap;
                                        }
                                        double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY.get(), 1.0);
                                        cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
                                    }
                                }
                            }
                        } else {
                            if (isBoth || isBurst) {
                                cap.buffCooldowns[i] = 0;
                            }
                        }
                    }
                } catch (Exception ignored) {
                }
            }

            boolean isConsuming = false;
            boolean isInfinite = hasInfiniteStamina(player);
            if (!isInfinite) {
                float swimCost = StaminaConfig.COMMON.depletionSwim.get().floatValue();
                float climbCost = StaminaConfig.COMMON.depletionClimb.get().floatValue();
                float sprintCost = StaminaConfig.COMMON.depletionSprint.get().floatValue();
                float elytraCost = StaminaConfig.COMMON.depletionElytra.get().floatValue();

                double swimMult = getAttributeValue(player, StaminaAttributes.SWIM_COST_MULTIPLIER.get(), 1.0);
                double climbMult = getAttributeValue(player, StaminaAttributes.CLIMB_COST_MULTIPLIER.get(), 1.0);
                double sprintMult = getAttributeValue(player, StaminaAttributes.SPRINT_COST_MULTIPLIER.get(), 1.0);
                double elytraMult = getAttributeValue(player, StaminaAttributes.ELYTRA_COST_MULTIPLIER.get(), 1.0);

                if (player.isFallFlying() && elytraCost != 0) {
                    double finalCost;
                    if (elytraCost > 0) {
                        finalCost = elytraCost * usageMult * elytraMult;
                    } else {
                        finalCost = elytraCost * actionRecoveryMult;
                    }

                    if (finalCost > 0) {
                        consumeStamina(cap, (float) finalCost);
                    } else {
                        cap.stamina -= (float) finalCost;
                    }
                    isConsuming = elytraCost > 0;

                    if (cap.stamina <= 0 && StaminaConfig.COMMON.disableElytraWhenExhausted.get()) {
                        int interval = StaminaConfig.COMMON.exhaustedElytraTickInterval.get();
                        if (player.tickCount % interval == 0) {
                            Vec3 motion = player.getDeltaMovement();
                            double stallDrag = StaminaConfig.COMMON.exhaustedElytraDrag.get();
                            double stallGravity = StaminaConfig.COMMON.exhaustedElytraGravity.get();

                            player.setDeltaMovement(
                                    motion.x * stallDrag,
                                    Math.min(motion.y * stallDrag + stallGravity, motion.y),
                                    motion.z * stallDrag
                            );
                            player.hurtMarked = true;
                        }

                        double minSpeed = StaminaConfig.COMMON.exhaustedElytraMinSpeed.get();
                        double currentSpeed = player.getDeltaMovement().horizontalDistance();

                        if (currentSpeed < minSpeed) {
                            player.stopFallFlying();
                        }
                    }
                } else if (player.isInWater()) {
                    boolean isSprintingInWater = player.isSwimming() || player.isSprinting();
                    boolean isOnGroundUnderwater = player.onGround();
                    
                    float treadCost = StaminaConfig.COMMON.treadingWaterDrain.get().floatValue();

                    if (isSprintingInWater && swimCost != 0) {
                        double finalCost = (swimCost > 0) ? (swimCost * usageMult * swimMult) : (swimCost * actionRecoveryMult);
                        
                        if (finalCost > 0) {
                            consumeStamina(cap, (float) finalCost);
                        } else {
                            cap.stamina -= (float) finalCost;
                        }
                        isConsuming = swimCost > 0;
                        
                    } else if (!isOnGroundUnderwater && treadCost != 0 && !player.getAbilities().flying) {
                        double finalCost = (treadCost > 0) ? (treadCost * usageMult * swimMult) : (treadCost * actionRecoveryMult);

                        if (finalCost > 0) {
                            consumeStamina(cap, (float) finalCost);
                        } else {
                            cap.stamina -= (float) finalCost;
                        }
                        isConsuming = treadCost > 0;
                    }

                    if (cap.stamina <= 0 && player.isUnderWater()) {
                        int extraAirDrain = StaminaConfig.COMMON.exhaustedAirDrain.get();
                        if (extraAirDrain > 0 && player.getAirSupply() < player.getMaxAirSupply()) {
                            player.setAirSupply(Math.max(-20, player.getAirSupply() - extraAirDrain));
                        }
                    }

                } else if (player.onClimbable() && !player.isShiftKeyDown() && Math.abs(player.getDeltaMovement().y) > 0.1 && climbCost != 0) {
                    double finalCost;
                    if (climbCost > 0) {
                        finalCost = climbCost * usageMult * climbMult;
                    } else {
                        finalCost = climbCost * actionRecoveryMult;
                    }

                    if (finalCost > 0) {
                        consumeStamina(cap, (float) finalCost);
                    } else {
                        cap.stamina -= (float) finalCost;
                    }
                    isConsuming = climbCost > 0;
                } else if (player.isSprinting() && sprintCost != 0) {
                    double finalCost;
                    if (sprintCost > 0) {
                        finalCost = sprintCost * usageMult * sprintMult;
                    } else {
                        finalCost = sprintCost * actionRecoveryMult;
                    }

                    if (finalCost > 0) {
                        consumeStamina(cap, (float) finalCost);
                    } else {
                        cap.stamina -= (float) finalCost;
                    }
                    isConsuming = sprintCost > 0;
                }
            }

            if (cap.stamina < 0) {
                cap.stamina = 0;
            }
            if (cap.stamina > cap.maxStamina) {
                cap.stamina = cap.maxStamina;
            }

            if (isConsuming) {
                cap.staminaRegenDelay = getRecoveryDelay(player);
                if (cap.stamina <= 0) {
                    int baseExhaustion = StaminaConfig.COMMON.exhaustionCooldownDuration.get();
                    double exhMult = getAttributeValue(player, StaminaAttributes.EXHAUSTION_DURATION_MULTIPLIER.get(), 1.0);
                    cap.exhaustionCooldown = (int) (baseExhaustion * exhMult);
                }
            } else {
                if (cap.staminaRegenDelay > 0) {
                    cap.staminaRegenDelay--;
                } else if (cap.stamina < cap.maxStamina && cap.exhaustionCooldown <= 0) {
                    float recovery = StaminaConfig.COMMON.recoveryPerTick.get().floatValue();
                    if (player.onClimbable()) {
                        recovery *= StaminaConfig.COMMON.recoveryClimbMult.get().floatValue();
                    } else if (player.isInWater()) {
                        recovery *= StaminaConfig.COMMON.recoveryWaterMult.get().floatValue();
                    } else {
                        double lastX = player.getPersistentData().contains("peak_last_x") ? player.getPersistentData().getDouble("peak_last_x") : player.getX();
                        double lastY = player.getPersistentData().contains("peak_last_y") ? player.getPersistentData().getDouble("peak_last_y") : player.getY();
                        double lastZ = player.getPersistentData().contains("peak_last_z") ? player.getPersistentData().getDouble("peak_last_z") : player.getZ();
                        
                        double dx = player.getX() - lastX;
                        double dy = player.getY() - lastY;
                        double dz = player.getZ() - lastZ;

                        if ((dx * dx + dz * dz) < 0.001 && Math.abs(dy) < 0.09) {
                            recovery *= StaminaConfig.COMMON.recoveryRestMult.get().floatValue();
                        }
                    }

                    recovery *= (float) regenMult;
                    cap.stamina += recovery;
                    if (cap.stamina > cap.maxStamina) {
                        cap.stamina = cap.maxStamina;
                    }
                }
            }

            if (cap.stamina < 0) {
                cap.stamina = 0;
            }
            if (cap.stamina > cap.maxStamina) {
                cap.stamina = cap.maxStamina;
            }

            if (cap.stamina <= 0) {
                if (player.isUsingItem()) {
                    float tickCost = getConfiguredItemCost(player.getUseItem().getItem(), "TICK");
                    if (tickCost > 0) {
                        player.stopUsingItem();
                    }
                }
            }

            if (cap.exhaustionCooldown > 0) {
                cap.exhaustionCooldown--;
            }    

            boolean isExhausted = cap.stamina <= 0 || cap.exhaustionCooldown > 0;
            boolean isFullStamina = !isExhausted && cap.stamina >= cap.maxStamina - 0.001f;
            updateCustomPenalties(player, isExhausted, isFullStamina);

            AttributeInstance currentStaminaAttr = player.getAttribute(StaminaAttributes.CURRENT_STAMINA.get());
            if (currentStaminaAttr != null) {
                if (Math.abs(currentStaminaAttr.getBaseValue() - cap.stamina) > 0.1) {
                    currentStaminaAttr.setBaseValue(cap.stamina);
                }
            }

            cap.lastTickStamina = cap.stamina;

            boolean timeToSync = player.tickCount % 20 == 0;
            boolean staminaChangedSignificantly = Math.abs(cap.stamina - cap.lastSyncedStamina) >= 1.0f;

            if (timeToSync || staminaChangedSignificantly) {
                sync((net.minecraft.server.level.ServerPlayer) player, cap);
                cap.lastSyncedStamina = cap.stamina;
            }
        });
    }

    private static void refreshUniversalCache(List<? extends String> configList) {
        cachedUniversalPenalties = new ArrayList<>();

        for (String entry : configList) {
            try {
                String[] parts = entry.split(";");
                if (parts.length >= 7) {
                    UniversalPenaltyData data = new UniversalPenaltyData();
                    data.type = parts[0].trim().toUpperCase();
                    data.key = parts[1].trim();

                    String compRaw = parts[2].trim();
                    if (compRaw.startsWith("!")) {
                        data.isInstant = true;
                        compRaw = compRaw.substring(1);
                    }

                    data.isMultiplier = compRaw.contains("*");
                    data.isReverse = compRaw.contains("<");

                    data.threshold = Double.parseDouble(parts[3].trim());
                    data.worstValue = Double.parseDouble(parts[4].trim());
                    data.maxPenalty = Float.parseFloat(parts[5].trim());
                    if (data.type.equals("NBT")) {
                        data.nbtPath = data.key.split("\\.");
                    } else if (data.type.equals("EFFECT")) {
                        ResourceLocation loc = ResourceLocation.tryParse(data.key);
                        if (loc != null && ForgeRegistries.MOB_EFFECTS.containsKey(loc)) {
                            data.effect = ForgeRegistries.MOB_EFFECTS.getValue(loc);
                        }
                    }
                    cachedUniversalPenalties.add(data);
                }
            } catch (Exception e) {
                LOGGER.error("Failed to parse universal penalty rule: " + entry);
            }
        }
    }

    private static void refreshBuffCache(List<? extends String> configList) {
        cachedUniversalBuffs = new ArrayList<>();

        for (String entry : configList) {
            try {
                String[] parts = entry.split(";");
                if (parts.length >= 6) {
                    UniversalBuffData data = new UniversalBuffData();
                    data.type = parts[0].trim().toUpperCase();
                    data.key = parts[1].trim();
                    data.actionMode = parts[2].trim().toUpperCase();
                    data.threshold = Double.parseDouble(parts[3].trim());
                    data.limitOrCooldown = Double.parseDouble(parts[4].trim());
                    data.amount = Float.parseFloat(parts[5].trim());

                    if (data.actionMode.startsWith("BOTH")) {
                        data.burstAmount = (parts.length >= 7) ? Float.parseFloat(parts[6].trim()) : data.amount;
                        data.scalingFactor = (parts.length >= 8 && data.actionMode.endsWith("_MULTIPLIER")) ? Float.parseFloat(parts[7].trim()) : 1.0f;
                    } else {
                        data.burstAmount = 0.0f;
                        data.scalingFactor = (parts.length >= 7 && data.actionMode.endsWith("_MULTIPLIER")) ? Float.parseFloat(parts[6].trim()) : 1.0f;
                    }

                    if (data.type.equals("NBT")) {
                        data.nbtPath = data.key.split("\\.");
                    } else if (data.type.equals("EFFECT")) {
                        ResourceLocation loc = ResourceLocation.tryParse(data.key);
                        if (loc != null && ForgeRegistries.MOB_EFFECTS.containsKey(loc)) {
                            data.effect = ForgeRegistries.MOB_EFFECTS.getValue(loc);
                        }
                    }
                    cachedUniversalBuffs.add(data);
                }
            } catch (Exception e) {
                LOGGER.error("Failed to parse universal buff rule: " + entry);
            }
        }
    }

    private static void refreshExhaustionCache(List<? extends String> configList) {
        cachedExhaustionPenalties = parseStatusModifierList(configList, "peak_stamina_exhaustion_");
    }

    private static void refreshFullStaminaBuffCache(List<? extends String> configList) {
        cachedFullStaminaBuffs = parseStatusModifierList(configList, "peak_stamina_full_buff_");
    }

    private static List<ExhaustionPenaltyData> parseStatusModifierList(List<? extends String> configList, String uuidPrefix) {
        List<ExhaustionPenaltyData> list = new ArrayList<>();
        for (String entry : configList) {
            try {
                String[] parts = entry.split(";");
                if (parts.length < 3) {
                    continue;
                }

                ExhaustionPenaltyData data = new ExhaustionPenaltyData();
                data.attrName = parts[0].trim();
                data.amount = Double.parseDouble(parts[1].trim());
                int opOrDur = (int) Float.parseFloat(parts[2].trim());

                ResourceLocation loc = ResourceLocation.tryParse(data.attrName);
                if (loc != null) {
                    if (ForgeRegistries.ATTRIBUTES.containsKey(loc)) {
                        data.attribute = ForgeRegistries.ATTRIBUTES.getValue(loc);
                        data.operation = AttributeModifier.Operation.fromValue(opOrDur);
                        if (data.operation == null) {
                            data.operation = AttributeModifier.Operation.MULTIPLY_TOTAL;
                        }
                        if (data.attribute != null) {
                            data.uuid = UUID.nameUUIDFromBytes((uuidPrefix + data.attrName).getBytes());
                            list.add(data);
                        }
                    } else if (ForgeRegistries.MOB_EFFECTS.containsKey(loc)) {
                        data.effect = ForgeRegistries.MOB_EFFECTS.getValue(loc);
                        data.durationTicks = opOrDur;
                        if (data.effect != null) {
                            list.add(data);
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return list;
    }

    public static double getAttributeValue(Player player, net.minecraft.world.entity.ai.attributes.Attribute attr, double fallback) {
        AttributeInstance instance = player.getAttribute(attr);
        return (instance != null) ? instance.getValue() : fallback;
    }

    private static double getNbtValue(CompoundTag root, String[] path) {
        try {
            Tag currentTag = root;
            for (String part : path) {
                if (currentTag instanceof CompoundTag ct) {
                    if (!ct.contains(part)) {
                        return Double.NaN;
                    }
                    currentTag = ct.get(part);
                } else {
                    return Double.NaN;
                }
            }
            if (currentTag instanceof net.minecraft.nbt.NumericTag num) {
                return num.getAsDouble();
            }
            return Double.NaN;
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static void updateCustomPenalties(Player player, boolean isExhausted, boolean isFullStamina) {
        AttributeInstance sprintAttr = player.getAttribute(StaminaAttributes.EXHAUSTED_SPRINT_SPEED.get());
        if (sprintAttr != null) {
            AttributeModifier existing = sprintAttr.getModifier(EXHAUSTED_SPEED_UUID);
            if (isExhausted) {
                if (existing == null) {
                    double val = StaminaConfig.COMMON.exhaustedSpeedPenalty.get();
                    if (val != 0.0) {
                        sprintAttr.addTransientModifier(new AttributeModifier(
                                EXHAUSTED_SPEED_UUID,
                                "Peak Stamina Sprint Penalty",
                                val,
                                AttributeModifier.Operation.MULTIPLY_TOTAL
                        ));
                    }
                }
            } else {
                if (existing != null) {
                    sprintAttr.removeModifier(EXHAUSTED_SPEED_UUID);
                }
            }
        }

        if (cachedExhaustionPenalties != null) {
            applyStatusModifiers(player, cachedExhaustionPenalties, isExhausted, "Stamina Exhaustion Penalty");
        }
        if (cachedFullStaminaBuffs != null) {
            applyStatusModifiers(player, cachedFullStaminaBuffs, isFullStamina, "Peak Stamina Full Buff");
        }
    }

    private static void applyStatusModifiers(Player player, List<ExhaustionPenaltyData> modifierList, boolean conditionMet, String modifierName) {
        for (ExhaustionPenaltyData data : modifierList) {
            try {
                if (data.attribute != null) {
                    AttributeInstance instance = player.getAttribute(data.attribute);
                    if (instance == null) continue;

                    AttributeModifier existing = instance.getModifier(data.uuid);
                    if (conditionMet) {
                        if (existing == null) {
                            instance.addTransientModifier(new AttributeModifier(data.uuid, modifierName, data.amount, data.operation));
                        }
                    } else {
                        if (existing != null) {
                            instance.removeModifier(data.uuid);
                        }
                    }
                } else if (data.effect != null && conditionMet) {
                    if (player.tickCount % 10 == 0) {
                        player.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                                data.effect, data.durationTicks, (int) data.amount, false, false, true
                        ));
                    }
                }
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean isStaminaEnabledFor(net.minecraft.world.entity.LivingEntity entity) {
        if (!StaminaConfig.COMMON.enableStamina.get() || entity.level().isClientSide) return false;
        if (entity instanceof Player player) {
            if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) return false;
            if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) return false;
        }
        return !hasInfiniteStamina(entity);
    }

    public static void processActionCost(Player player, StaminaCapability cap, float baseCost, double actionMult) {
        double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
        double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);

        double finalCost;
        if (baseCost > 0) {
            finalCost = baseCost * usageMult * actionMult;
            consumeStamina(cap, (float) finalCost);
            cap.staminaRegenDelay = getRecoveryDelay(player);
        } else {
            finalCost = baseCost * actionRecoveryMult;
            cap.stamina -= (float) finalCost;
        }

        if (cap.stamina < 0) cap.stamina = 0;
        if (cap.stamina > cap.maxStamina) cap.stamina = cap.maxStamina;

        if (player instanceof net.minecraft.server.level.ServerPlayer serverPlayer) {
            sync(serverPlayer, cap);
        }
    }

    @SubscribeEvent
    public static void onJump(LivingEvent.LivingJumpEvent event) {
        if (event.getEntity() instanceof Player p && isStaminaEnabledFor(p)) {
            float jumpCost = StaminaConfig.COMMON.depletionJump.get().floatValue();
            if (jumpCost != 0) {
                double jumpMult = getAttributeValue(p, StaminaAttributes.JUMP_COST_MULTIPLIER.get(), 1.0);
                p.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> processActionCost(p, cap, jumpCost, jumpMult));
            }
        }
    }

    @SubscribeEvent
    public static void onAttack(AttackEntityEvent event) {
        if (!StaminaConfig.COMMON.enableStamina.get()) {
            return;
        }
        
        Player player = event.getEntity();
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
            return;
        }
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
            return;
        }
        if (hasInfiniteStamina(player)) {
            return;
        }

        net.minecraft.world.InteractionHand hand = player.swingingArm != null ? player.swingingArm : net.minecraft.world.InteractionHand.MAIN_HAND;
        ItemStack weapon = player.getItemInHand(hand);
        net.minecraft.world.item.Item weaponItem = weapon.getItem();

        if (player.getCooldowns().isOnCooldown(weaponItem)) {
            event.setCanceled(true);
            return;
        }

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

        attackCost = applyTirelessDiscount(weapon, attackCost);
        
        double attackMult = getAttributeValue(player, StaminaAttributes.ATTACK_COST_MULTIPLIER.get(), 1.0);
        double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);
        
        if (attackCost != 0) {
            final float finalAttackCost = attackCost;

            player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                double finalCost;
                if (finalAttackCost > 0) {
                    double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
                    finalCost = finalAttackCost * usageMult * attackMult;
                } else {
                    finalCost = finalAttackCost * actionRecoveryMult;
                }

                if (!player.level().isClientSide) {
                    if (player.isSprinting()) {
                        player.getPersistentData().putBoolean("peak_stamina_restore_sprint", true);
                    }

                    if (finalCost > 0) {
                        consumeStamina(cap, (float) finalCost);
                    } else {
                        cap.stamina -= (float) finalCost;
                    }

                    if (cap.stamina < 0) {
                        cap.stamina = 0;
                    }
                    if (cap.stamina > cap.maxStamina) {
                        cap.stamina = cap.maxStamina;
                    }

                    if (finalAttackCost > 0) {
                        cap.staminaRegenDelay = getRecoveryDelay(player);
                    }

                    if (cap.stamina <= 0 && finalAttackCost > 0 && StaminaConfig.COMMON.enableAttackCooldownWhenExhausted.get()) {
                        int cd = StaminaConfig.COMMON.exhaustedAttackCooldownDuration.get();
                        if (cd > 0) {
                            player.getCooldowns().addCooldown(weaponItem, cd);
                        }
                    }

                    sync((net.minecraft.server.level.ServerPlayer) player, cap);
                }
            });
        }
    }

    @SubscribeEvent
    public static void onBlockBroken(BlockEvent.BreakEvent event) {
        Player player = event.getPlayer();
        if (isStaminaEnabledFor(player)) {
            float breakCost = StaminaConfig.COMMON.depletionBlockBreak.get().floatValue();

            net.minecraft.world.InteractionHand hand = player.swingingArm != null ? player.swingingArm : net.minecraft.world.InteractionHand.MAIN_HAND;
            breakCost = applyTirelessDiscount(player.getItemInHand(hand), breakCost);
            
            if (breakCost != 0) {
                double breakMult = getAttributeValue(player, StaminaAttributes.BLOCK_BREAK_COST_MULTIPLIER.get(), 1.0);
                final float finalBreakCost = breakCost;
                
                player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> processActionCost(player, cap, finalBreakCost, breakMult));
            }
        }
    }

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!StaminaConfig.COMMON.enableStamina.get()) {
            return;
        }

        Player player = event.getEntity();
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
            return;
        }
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
            return;
        }
        if (hasInfiniteStamina(player)) {
            return;
        }

        net.minecraft.world.item.ItemStack stack = event.getItemStack();
        float cost = applyTirelessDiscount(stack, getConfiguredItemCost(stack.getItem(), "USE_ON_BLOCK"));

        if (cost > 0) {

            boolean isValidAction = false;
            net.minecraft.world.level.block.state.BlockState state = event.getLevel().getBlockState(event.getPos());
            UseOnContext context = new UseOnContext(player, event.getHand(), event.getHitVec());

            net.minecraft.world.level.block.state.BlockState modifiedState = state.getToolModifiedState(context, ToolActions.AXE_STRIP, false);
            if (modifiedState == null) {
                modifiedState = state.getToolModifiedState(context, ToolActions.HOE_TILL, false);
            }
            if (modifiedState == null) {
                modifiedState = state.getToolModifiedState(context, ToolActions.SHOVEL_FLATTEN, false);
            }

            if (modifiedState != null) {
                isValidAction = true;
            }

            if (!isValidAction && (stack.is(net.minecraft.world.item.Items.FLINT_AND_STEEL) || stack.is(net.minecraft.world.item.Items.FIRE_CHARGE))) {
                net.minecraft.core.BlockPos placePos = event.getPos().relative(event.getHitVec().getDirection());
                if (BaseFireBlock.getState(event.getLevel(), placePos).canSurvive(event.getLevel(), placePos)) {
                    isValidAction = true;
                }
            }

            if (isValidAction) {
                player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                    double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
                    double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);

                    double finalCost;
                    if (cost > 0) {
                        finalCost = cost * usageMult;
                    } else {
                        finalCost = cost * actionRecoveryMult;
                    }

                    float totalAvailable = cap.stamina + cap.bonusStamina;

                    if (cost > 0 && totalAvailable < finalCost) {
                        event.setCanceled(true);
                        event.setCancellationResult(net.minecraft.world.InteractionResult.FAIL);
                    } else {
                        if (!player.level().isClientSide) {
                            if (finalCost > 0) {
                                consumeStamina(cap, (float) finalCost);
                            } else {
                                cap.stamina -= (float) finalCost;
                            }

                            if (cap.stamina > cap.maxStamina) {
                                cap.stamina = cap.maxStamina;
                            }
                            if (cap.stamina < 0) {
                                cap.stamina = 0;
                            }

                            if (cost > 0) {
                                cap.staminaRegenDelay = getRecoveryDelay(player);
                            }

                            sync((net.minecraft.server.level.ServerPlayer) player, cap);
                        }
                    }
                });
            }
        }
    }

    @SubscribeEvent
    public static void onBlockPlaced(net.minecraftforge.event.level.BlockEvent.EntityPlaceEvent event) {
        if (event.getEntity() instanceof Player p && isStaminaEnabledFor(p)) {
            float placeCost = StaminaConfig.COMMON.depletionBlockPlace.get().floatValue();
            if (placeCost != 0) {
                double placeMult = getAttributeValue(p, StaminaAttributes.BLOCK_PLACE_COST_MULTIPLIER.get(), 1.0);
                p.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> processActionCost(p, cap, placeCost, placeMult));
            }
        }
    }

    @SubscribeEvent
    public static void onItemUseTick(LivingEntityUseItemEvent.Tick event) {
        if (!StaminaConfig.COMMON.enableStamina.get()) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
            return;
        }
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
            return;
        }
        if (hasInfiniteStamina(player)) {
            return;
        }

        float cost = applyTirelessDiscount(event.getItem(), getConfiguredItemCost(event.getItem().getItem(), "TICK"));

        if (cost != 0) {
            player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);
                double useItemMult = getAttributeValue(player, StaminaAttributes.ITEM_COST_MULTIPLIER.get(), 1.0);
                double tickActionMult = getAttributeValue(player, StaminaAttributes.TICK_COST_MULTIPLIER.get(), 1.0);
                
                double finalCost;

                if (cost > 0) {
                    double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
                    finalCost = cost * usageMult * useItemMult * tickActionMult;
                } else {
                    finalCost = cost * actionRecoveryMult;
                }

                if (finalCost > 0) {
                    consumeStamina(cap, (float) finalCost);
                } else {
                    cap.stamina -= (float) finalCost;
                }

                if (cap.stamina > cap.maxStamina) {
                    cap.stamina = cap.maxStamina;
                }
                if (cap.stamina < 0) {
                    cap.stamina = 0;
                }

                if (cost > 0) {
                    cap.staminaRegenDelay = getRecoveryDelay(player);
                }

                if (cap.stamina <= 0 && cost > 0) {
                    event.setCanceled(true);
                    player.stopUsingItem();
                    int cd = StaminaConfig.COMMON.itemInterruptionCooldown.get();
                    if (cd > 0) {
                        player.getCooldowns().addCooldown(event.getItem().getItem(), cd);
                    }
                }
            });
        }
    }

    @SubscribeEvent
    public static void onShieldBlock(ShieldBlockEvent event) {
        // System.out.println("PEAK STAMINA: SHIELD BLOCK EVENT FIRED! Damage: " + event.getBlockedDamage());
        if (!StaminaConfig.COMMON.enableStamina.get() || event.getEntity().level().isClientSide) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
            return;
        }
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
            return;
        }
        if (hasInfiniteStamina(player)) {
            return;
        }
        if (!player.isBlocking()) {
            return;
        }

        if (event.getDamageSource().getDirectEntity() == null || 
            event.getDamageSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_SHIELD) || 
            event.getDamageSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_ARMOR)) {
            return;
        }

        net.minecraft.world.item.Item usedItem = player.getUseItem().getItem();
        if (usedItem == net.minecraft.world.item.Items.AIR) {
            usedItem = player.getMainHandItem().is(net.minecraftforge.common.Tags.Items.TOOLS_SHIELDS)
                    ? player.getMainHandItem().getItem() : player.getOffhandItem().getItem();
        }

        final net.minecraft.world.item.Item itemForCooldown = usedItem;
        float[] values = getShieldValues(usedItem);
        float baseCost = values[0];
        float multiplier = values[1];

        float damage = event.getBlockedDamage();
        float cost = baseCost + (damage * multiplier);
        
        ItemStack shieldStack = player.getUseItem().getItem() == usedItem ? player.getUseItem() : (player.getMainHandItem().getItem() == usedItem ? player.getMainHandItem() : player.getOffhandItem());
        
        // Apply Tireless Discount
        cost = applyTirelessDiscount(shieldStack, cost);

        if (cost != 0) {
            final float finalShieldCost = cost;
            
            player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
                double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);

                double blockMult = getAttributeValue(player, StaminaAttributes.SHIELD_BLOCK_COST_MULTIPLIER.get(), 1.0);

                double finalCostCalc;
                if (finalShieldCost > 0) {
                    finalCostCalc = finalShieldCost * usageMult * blockMult;
                } else {
                    finalCostCalc = finalShieldCost * actionRecoveryMult;
                }

                if (finalCostCalc > 0) {
                    consumeStamina(cap, (float) finalCostCalc);
                } else {
                    cap.stamina -= (float) finalCostCalc;
                }

                if (cap.stamina < 0) {
                    cap.stamina = 0;
                }
                if (cap.stamina > cap.maxStamina) {
                    cap.stamina = cap.maxStamina;
                }

                if (finalShieldCost > 0) {
                    cap.staminaRegenDelay = getRecoveryDelay(player);
                }

                if (cap.stamina <= 0 && finalShieldCost > 0) {
                    player.stopUsingItem();

                    int cd = StaminaConfig.COMMON.itemInterruptionCooldown.get();
                    if (cd > 0) {
                        player.getCooldowns().addCooldown(itemForCooldown, cd);
                    }
                }

                if (!player.level().isClientSide) {
                    sync((net.minecraft.server.level.ServerPlayer) player, cap);
                }
            });
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.HIGHEST)
    public static void onShieldExpansionFallback(net.minecraftforge.event.entity.living.LivingAttackEvent event) {
        boolean shieldExpLoaded = com.peakstamina.compat.shieldexp.ShieldExpansionCompat.isLoaded();
        boolean swordBlockLoaded = com.peakstamina.compat.swordblocking.SwordBlockingCompat.isLoaded();

        if (!shieldExpLoaded && !swordBlockLoaded) return;
        if (!(event.getEntity() instanceof net.minecraft.world.entity.player.Player player)) return;
        if (player.level().isClientSide) return;
        if (!com.peakstamina.config.StaminaConfig.COMMON.enableStamina.get()) return;
        if (player.isCreative() && com.peakstamina.config.StaminaConfig.COMMON.disableInCreative.get()) return;
        if (player.isSpectator() && com.peakstamina.config.StaminaConfig.COMMON.disableInSpectator.get()) return;
        if (hasInfiniteStamina(player)) return;

        // Handle Sword Blocking Mechanics
        if (swordBlockLoaded && com.peakstamina.compat.swordblocking.SwordBlockingCompat.isSwordBlocking(player)) {
            if (event.getAmount() <= 0.0F || !com.peakstamina.compat.swordblocking.SwordBlockingCompat.canBlockDamage(player, event.getSource())) {
                return;
            }

            boolean isSwordParrying = com.peakstamina.compat.swordblocking.SwordBlockingCompat.isParrying(player);
            net.minecraft.world.item.ItemStack swordStack = player.getUseItem();
            net.minecraft.world.item.Item usedItem = swordStack.getItem();

            float[] values = getShieldValues(usedItem);
            float baseCost = values[0];
            float multiplier = values[1];

            float damage = event.getAmount();
            float cost = baseCost + (damage * multiplier);
            cost = applyTirelessDiscount(swordStack, cost);

            if (isSwordParrying) {
                double parryCostMult = getAttributeValue(player, StaminaAttributes.SWORDBLOCKING_PARRY_COST_MULTIPLIER.get(), 1.0);
                cost *= (float) (com.peakstamina.config.StaminaLists.LISTS.swordBlockingParryMult.get() * parryCostMult);
            }

            final float finalSwordCost = cost;
            if (finalSwordCost != 0 || isSwordParrying) {
                player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                    double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
                    double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);
                    double blockMult = getAttributeValue(player, StaminaAttributes.SHIELD_BLOCK_COST_MULTIPLIER.get(), 1.0);

                    double finalCostCalc = 0;
                    if (finalSwordCost > 0) {
                        finalCostCalc = finalSwordCost * usageMult * blockMult;
                    } else if (finalSwordCost < 0) {
                        finalCostCalc = finalSwordCost * actionRecoveryMult;
                    }

                    if (finalCostCalc > 0) {
                        consumeStamina(cap, (float) finalCostCalc);
                    } else if (finalCostCalc < 0) {
                        cap.stamina -= (float) finalCostCalc;
                    }

                    if (isSwordParrying) {
                        double bonusToAdd = com.peakstamina.config.StaminaLists.LISTS.swordBlockingParryBonus.get();
                        double bonusGainMult = getAttributeValue(player, StaminaAttributes.SWORDBLOCKING_BONUS_GAIN_MULTIPLIER.get(), 1.0);
                        bonusToAdd *= bonusGainMult;

                        if (bonusToAdd > 0) {
                            cap.bonusStamina += (float) bonusToAdd;
                            double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY.get(), 1.0);
                            float maxBonus = cap.maxStamina * (float) capacityMult;
                            if (cap.bonusStamina > maxBonus) {
                                cap.bonusStamina = maxBonus;
                            }
                            double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY.get(), 1.0);
                            cap.bonusStaminaDecayTimer = (int) (com.peakstamina.config.StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
                        }
                    }

                    if (cap.stamina < 0) {
                        cap.stamina = 0;
                    }
                    if (cap.stamina > cap.maxStamina) {
                        cap.stamina = cap.maxStamina;
                    }

                    if (finalSwordCost > 0) {
                        cap.staminaRegenDelay = getRecoveryDelay(player);
                    }

                    if (cap.stamina <= 0 && finalSwordCost > 0) {
                        player.stopUsingItem();
                        int cd = com.peakstamina.config.StaminaConfig.COMMON.itemInterruptionCooldown.get();
                        if (cd > 0) {
                            player.getCooldowns().addCooldown(usedItem, cd);
                        }
                    }

                    if (!player.level().isClientSide) {
                        sync((net.minecraft.server.level.ServerPlayer) player, cap);
                    }
                });
            }
            return;
        }

        // Handle Shield Expansion
        if (!shieldExpLoaded) return;

        // Ignore unblockable damage
        if (event.getSource().getDirectEntity() == null || 
            event.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_SHIELD) || 
            event.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_ARMOR)) {
            return;
        }

        boolean isParrying = com.peakstamina.compat.shieldexp.ShieldExpansionCompat.isParrying(player);
        boolean isBlocking = player.isBlocking();

        // If they are actively guarding or successfully parrying
        if (isBlocking || isParrying) {
            net.minecraft.world.item.Item usedItem = player.getUseItem().getItem();
            if (usedItem == net.minecraft.world.item.Items.AIR) {
                usedItem = player.getMainHandItem().is(net.minecraftforge.common.Tags.Items.TOOLS_SHIELDS)
                        ? player.getMainHandItem().getItem() : player.getOffhandItem().getItem();
            }

            final net.minecraft.world.item.Item itemForCooldown = usedItem;
            float[] values = getShieldValues(usedItem);
            float baseCost = values[0];
            float multiplier = values[1];

            float damage = event.getAmount();
            float cost = baseCost + (damage * multiplier);
            
            net.minecraft.world.item.ItemStack shieldStack = player.getUseItem().getItem() == usedItem ? player.getUseItem() : (player.getMainHandItem().getItem() == usedItem ? player.getMainHandItem() : player.getOffhandItem());
            cost = applyTirelessDiscount(shieldStack, cost);

            if (isParrying) {
                double parryCostMult = getAttributeValue(player, StaminaAttributes.SHIELDEXP_PARRY_COST_MULTIPLIER.get(), 1.0);
                cost *= (com.peakstamina.config.StaminaLists.LISTS.shieldExpParryMult.get() * parryCostMult);
            }

            final float finalShieldCost = cost;

            if (finalShieldCost != 0 || isParrying) {
                player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                    double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
                    double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);
                    double blockMult = getAttributeValue(player, StaminaAttributes.SHIELD_BLOCK_COST_MULTIPLIER.get(), 1.0);

                    double finalCostCalc = 0;
                    if (finalShieldCost > 0) {
                        finalCostCalc = finalShieldCost * usageMult * blockMult;
                    } else if (finalShieldCost < 0) {
                        finalCostCalc = finalShieldCost * actionRecoveryMult;
                    }

                    if (finalCostCalc > 0) {
                        consumeStamina(cap, (float) finalCostCalc);
                    } else if (finalCostCalc < 0) {
                        cap.stamina -= (float) finalCostCalc;
                    }

                    if (isParrying) {
                        double bonusToAdd = com.peakstamina.config.StaminaLists.LISTS.shieldExpParryBonus.get();
                        double bonusGainMult = getAttributeValue(player, StaminaAttributes.SHIELDEXP_BONUS_GAIN_MULTIPLIER.get(), 1.0);
                        bonusToAdd *= bonusGainMult;
                        
                        if (bonusToAdd > 0) {
                            cap.bonusStamina += (float) bonusToAdd;
                            double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY.get(), 1.0);
                            float maxBonus = cap.maxStamina * (float) capacityMult;
                            if (cap.bonusStamina > maxBonus) {
                                cap.bonusStamina = maxBonus;
                            }
                            double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY.get(), 1.0);
                            cap.bonusStaminaDecayTimer = (int) (com.peakstamina.config.StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
                        }
                    }

                    if (cap.stamina < 0) {
                        cap.stamina = 0;
                    }
                    if (cap.stamina > cap.maxStamina) {
                        cap.stamina = cap.maxStamina;
                    }

                    if (finalShieldCost > 0) {
                        cap.staminaRegenDelay = getRecoveryDelay(player);
                    }

                    if (cap.stamina <= 0 && finalShieldCost > 0) {
                        player.stopUsingItem();
                        int cd = com.peakstamina.config.StaminaConfig.COMMON.itemInterruptionCooldown.get();
                        if (cd > 0) {
                            player.getCooldowns().addCooldown(itemForCooldown, cd);
                        }
                    }

                    if (!player.level().isClientSide) {
                        sync((net.minecraft.server.level.ServerPlayer) player, cap);
                    }
                });
            }
        }
    }

    @SubscribeEvent
    public static void onRightClickItem(PlayerInteractEvent.RightClickItem event) {
        if (!StaminaConfig.COMMON.enableStamina.get()) {
            return;
        }
        Player player = event.getEntity();
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
            return;
        }
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
            return;
        }
        if (hasInfiniteStamina(player)) {
            return;
        }
        net.minecraft.world.item.Item item = event.getItemStack().getItem();
        if (item == net.minecraft.world.item.Items.FIREWORK_ROCKET && !player.isFallFlying()) {
            return;
        }
        
        float useCost = applyTirelessDiscount(event.getItemStack(), getConfiguredItemCost(item, "USE"));
        float tickCost = applyTirelessDiscount(event.getItemStack(), getConfiguredItemCost(item, "TICK"));
        
        if (useCost > 0 || tickCost > 0) {
            player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
                double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE.get(), 1.0);
                double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER.get(), 1.0);
                double useItemMult = getAttributeValue(player, StaminaAttributes.ITEM_COST_MULTIPLIER.get(), 1.0);
                double useActionMult = getAttributeValue(player, StaminaAttributes.USE_COST_MULTIPLIER.get(), 1.0);
                double tickActionMult = getAttributeValue(player, StaminaAttributes.TICK_COST_MULTIPLIER.get(), 1.0);

                if (useCost != 0) {
                    double totalCost;
                    if (useCost > 0) {
                        totalCost = useCost * usageMult * useItemMult * useActionMult;
                    } else {
                        totalCost = useCost * actionRecoveryMult;
                    }

                    float totalAvailable = cap.stamina + cap.bonusStamina;

                    if (useCost > 0 && totalAvailable < totalCost) {
                        event.setCanceled(true);
                        event.setCancellationResult(net.minecraft.world.InteractionResult.FAIL);
                        return;
                    }

                    if (totalCost > 0) {
                        consumeStamina(cap, (float) totalCost);
                    } else {
                        cap.stamina -= (float) totalCost;
                    }

                    if (useCost > 0) {
                        cap.staminaRegenDelay = getRecoveryDelay(player);
                    }

                    if (!player.level().isClientSide) {
                        sync((net.minecraft.server.level.ServerPlayer) player, cap);
                    }
                }

                if (tickCost > 0) {
                    double totalTickCost = tickCost * usageMult * useItemMult * tickActionMult;
                    float totalAvailable = cap.stamina + cap.bonusStamina;

                    if (totalAvailable < totalTickCost) {
                        event.setCanceled(true);
                        event.setCancellationResult(net.minecraft.world.InteractionResult.FAIL);
                    }
                }
            });
        }
    }

    @SubscribeEvent
    public static void onItemUseFinish(LivingEntityUseItemEvent.Finish event) {
        if (!StaminaConfig.COMMON.enableStamina.get() || event.getEntity().level().isClientSide) {
            return;
        }
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
            return;
        }
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
            return;
        }

        ItemStack stack = event.getItem();
        Item item = stack.getItem();

        ConsumableData data = getConsumableData(stack);
        if (data == null) {
            return;
        }

        String sourceItemId = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(item).toString();

        player.getCapability(StaminaCapability.INSTANCE).ifPresent(cap -> {
            double baseAttr = 100.0;
            AttributeInstance attr = player.getAttribute(StaminaAttributes.MAX_STAMINA.get());
            if (attr != null) {
                baseAttr = attr.getValue();
            }

            if (data.isPoison) {
                double maxPoison = StaminaConfig.COMMON.maxPoisonPenalty.get();
                double maxPoisonMult = getAttributeValue(player, StaminaAttributes.MAX_POISON_PENALTY_MULTIPLIER.get(), 1.0);
                maxPoison *= maxPoisonMult;
                
                double amount = data.poisonAmount * getAttributeValue(player, StaminaAttributes.MAX_GLOBAL_PENALTY_MULTIPLIER.get(), 1.0);

                float minMax = StaminaConfig.COMMON.minMaxStamina.get().floatValue();
                float maxAllowedPenalty = (float) baseAttr - minMax;

                float currentModSum = 0;
                if (cap.penaltyValues != null) {
                    for (float f : cap.penaltyValues) {
                        currentModSum += f;
                    }
                }
                float otherPenalties = cap.fatiguePenalty + cap.currentHungerPenalty + currentModSum;
                float room = Math.max(0, maxAllowedPenalty - otherPenalties);

                float potentialPoison = cap.poisonPenalty + (float) amount;
                potentialPoison = Math.min(potentialPoison, (float) maxPoison);
                potentialPoison = Math.min(potentialPoison, room);

                cap.poisonPenalty = potentialPoison;
                cap.poisonTimer = StaminaConfig.COMMON.poisonDecayDelay.get() * 20;
            }

            if (data.isPenalty) {
                int finalPenDuration = StaminaConfig.COMMON.penaltyReliefDuration.get() * 20;
                double addedReduction = Math.min(data.penaltyResistStrength / 100.0, 0.50);
                double totalReduction = 0.30 + addedReduction;
                double modifierValue = -totalReduction;
                String attrName = StaminaAttributes.PENALTY_GAIN_MULTIPLIER.getId().toString();
                int op = 1;

                StaminaCapability.BuffInstance newBuff = new StaminaCapability.BuffInstance(attrName, modifierValue, op, finalPenDuration, sourceItemId);
                applyOrUpdateBuff(player, cap, newBuff);
            }

            for (java.util.AbstractMap.SimpleEntry<String, Double> cure : data.specificCures) {
                String target = cure.getKey();
                float amount = cure.getValue().floatValue();

                if (target.equalsIgnoreCase("ALL")) {
                    cap.fatiguePenalty = Math.max(0.0f, cap.fatiguePenalty - amount);
                    cap.currentHungerPenalty = Math.max(0.0f, cap.currentHungerPenalty - amount);
                    cap.poisonPenalty = Math.max(0.0f, cap.poisonPenalty - amount);
                    if (cap.penaltyValues != null) {
                        for (int i = 0; i < cap.penaltyValues.length; i++) {
                            // Do not allow cure items to reduce instant penalties
                            if (i < cachedUniversalPenalties.size() && cachedUniversalPenalties.get(i).isInstant) {
                                continue;
                            }
                            cap.penaltyValues[i] = Math.max(0.0f, cap.penaltyValues[i] - amount);
                        }
                    }
                } else if (target.equalsIgnoreCase("FATIGUE")) {
                    cap.fatiguePenalty = Math.max(0.0f, cap.fatiguePenalty - amount);
                } else if (target.equalsIgnoreCase("HUNGER")) {
                    cap.currentHungerPenalty = Math.max(0.0f, cap.currentHungerPenalty - amount);
                } else if (target.equalsIgnoreCase("POISON")) {
                    cap.poisonPenalty = Math.max(0.0f, cap.poisonPenalty - amount);
                } else {
                    if (cachedUniversalPenalties != null && cap.penaltyValues != null) {
                        for (int i = 0; i < cachedUniversalPenalties.size(); i++) {
                            if (i >= cap.penaltyValues.length) {
                                break;
                            }
                            UniversalPenaltyData penaltyData = cachedUniversalPenalties.get(i);
                            // Do not allow cure items to reduce specific instant penalties
                            if (penaltyData.isInstant) {
                                continue;
                            }
                            if (penaltyData.key.equals(target) || penaltyData.key.endsWith(":" + target) || (target.contains(":") && penaltyData.key.equals(target))) {
                                cap.penaltyValues[i] = Math.max(0.0f, cap.penaltyValues[i] - amount);
                            }
                        }
                    }
                }
            }

            float minMax = StaminaConfig.COMMON.minMaxStamina.get().floatValue();
            float totalModPenalty = 0.0f;
            if (cap.penaltyValues != null) {
                for (float f : cap.penaltyValues) {
                    totalModPenalty += f;
                }
            }

            float effectiveMax = (float) baseAttr - cap.fatiguePenalty - cap.currentHungerPenalty - cap.poisonPenalty - totalModPenalty - cap.weightPenalty;
            if (effectiveMax < minMax) {
                effectiveMax = minMax;
            }
            cap.maxStamina = effectiveMax;
            if (cap.stamina > cap.maxStamina) {
                cap.stamina = cap.maxStamina;
            }

            if (data.isInstant) {
                float amountToAdd = (float) data.instantAmount;
                float space = cap.maxStamina - cap.stamina;

                if (amountToAdd <= space) {
                    cap.stamina += amountToAdd;
                } else {
                    cap.stamina = cap.maxStamina;
                    if (StaminaConfig.COMMON.enableExcessStaminaConversion.get()) {
                        float excess = amountToAdd - space;
                        double conversionMult = getAttributeValue(player, StaminaAttributes.EXCESS_CONVERSION_MULTIPLIER.get(), 1.0);
                        float conversionRate = StaminaConfig.COMMON.excessConversionRate.get().floatValue() * (float) conversionMult;

                        float bonusToAdd = excess * conversionRate;
                        if (bonusToAdd > 0) {
                            cap.bonusStamina += bonusToAdd;
                        }
                    }
                }

                if (data.instantAmount > 0) {
                    cap.staminaRegenDelay = 0;
                    double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY.get(), 1.0);
                    cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
                }
            }

            if (data.isBonus) {
                cap.bonusStamina += (float) data.bonusAmount;
                double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY.get(), 1.0);
                cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
            }

            double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY.get(), 1.0);
            float maxBonus = cap.maxStamina * (float) capacityMult;
            if (cap.bonusStamina > maxBonus) {
                cap.bonusStamina = maxBonus;
            }

            if (data.isRegen) {
                String attrName = StaminaAttributes.STAMINA_REGEN.getId().toString();
                int op = 1;

                StaminaCapability.BuffInstance newBuff = new StaminaCapability.BuffInstance(attrName, data.regenAmount, op, data.durationTicks, sourceItemId);
                applyOrUpdateBuff(player, cap, newBuff);
            }

            if (!data.attributeBuffs.isEmpty()) {
                for (StaminaCapability.BuffInstance newAttrBuff : data.attributeBuffs) {
                    StaminaCapability.BuffInstance buffCopy = new StaminaCapability.BuffInstance(
                            newAttrBuff.attributeName, newAttrBuff.amount, newAttrBuff.operation, newAttrBuff.durationTicks, sourceItemId
                    );
                    applyOrUpdateBuff(player, cap, buffCopy);
                }
            }

            sync((net.minecraft.server.level.ServerPlayer) player, cap);
        });
    }

    public static boolean isBeneficial(String attrName, double amount) {
        String name = attrName.toLowerCase(java.util.Locale.ROOT);
        boolean isInverted = name.contains("cost") || name.contains("multiplier") || name.contains("delay") || name.contains("decay");
        return isInverted ? amount < 0 : amount > 0;
    }

    public static double getBeneficialStrength(String attrName, double amount) {
        String name = attrName.toLowerCase(java.util.Locale.ROOT);
        boolean isInverted = name.contains("cost") || name.contains("multiplier") || name.contains("delay") || name.contains("decay");
        return isInverted ? -amount : amount;
    }

    private static void applyBuffModifier(Player player, StaminaCapability.BuffInstance buff) {
        try {
            ResourceLocation loc = ResourceLocation.tryParse(buff.attributeName);
            if (loc == null) return;
            net.minecraft.world.entity.ai.attributes.Attribute attr = ForgeRegistries.ATTRIBUTES.getValue(loc);
            if (attr == null) return;

            AttributeInstance inst = player.getAttribute(attr);
            if (inst == null) return;

            boolean beneficial = isBeneficial(buff.attributeName, buff.amount);
            String idKey = "peak_stamina_buff_" + (beneficial ? "pos_" : "neg_") + buff.operation + "_" + buff.attributeName;
            UUID id = UUID.nameUUIDFromBytes(idKey.getBytes());

            if (inst.getModifier(id) == null) {
                AttributeModifier.Operation op = AttributeModifier.Operation.fromValue(buff.operation);
                inst.addTransientModifier(new AttributeModifier(id, "Peak Stamina Food Buff", buff.amount, op));
            }
        } catch (Exception ignored) {}
    }

    private static void removeBuffModifier(Player player, StaminaCapability.BuffInstance buff) {
        try {
            ResourceLocation loc = ResourceLocation.tryParse(buff.attributeName);
            if (loc == null) return;
            net.minecraft.world.entity.ai.attributes.Attribute attr = ForgeRegistries.ATTRIBUTES.getValue(loc);
            if (attr == null) return;

            AttributeInstance inst = player.getAttribute(attr);
            if (inst == null) return;

            boolean beneficial = isBeneficial(buff.attributeName, buff.amount);
            String idKey = "peak_stamina_buff_" + (beneficial ? "pos_" : "neg_") + buff.operation + "_" + buff.attributeName;
            UUID id = UUID.nameUUIDFromBytes(idKey.getBytes());
            inst.removeModifier(id);
        } catch (Exception ignored) {}
    }

    private static void applyOrUpdateBuff(Player player, StaminaCapability cap, StaminaCapability.BuffInstance newBuff) {
        boolean newBeneficial = isBeneficial(newBuff.attributeName, newBuff.amount);
        double newStrength = getBeneficialStrength(newBuff.attributeName, newBuff.amount);

        StaminaCapability.BuffInstance existing = null;
        for (StaminaCapability.BuffInstance b : cap.activeBuffs) {
            if (b.attributeName.equals(newBuff.attributeName) && b.operation == newBuff.operation) {
                if (isBeneficial(b.attributeName, b.amount) == newBeneficial) {
                    existing = b;
                    break;
                }
            }
        }

        if (existing == null) {
            cap.activeBuffs.add(newBuff);
            applyBuffModifier(player, newBuff);
        } else {
            double existingStrength = getBeneficialStrength(existing.attributeName, existing.amount);
            boolean isStronger;
            if (newBeneficial) {
                isStronger = newStrength > existingStrength || (Math.abs(newStrength - existingStrength) < 0.0001 && newBuff.durationTicks > existing.durationTicks);
            } else {
                isStronger = newStrength < existingStrength || (Math.abs(newStrength - existingStrength) < 0.0001 && newBuff.durationTicks > existing.durationTicks);
            }

            if (isStronger) {
                cap.activeBuffs.remove(existing);
                removeBuffModifier(player, existing);

                cap.activeBuffs.add(newBuff);
                applyBuffModifier(player, newBuff);
            }
        }
    }

    public static float getConfiguredItemCost(net.minecraft.world.item.Item item, String actionType) {

        if (ITEM_COST_CACHE.containsKey(item)) {
            return ITEM_COST_CACHE.get(item).getOrDefault(actionType, 0.0f);
        }

        for (Map.Entry<net.minecraft.tags.TagKey<Item>, Map<String, Float>> entry : TAG_COST_CACHE.entrySet()) {
            if (item.builtInRegistryHolder().is(entry.getKey())) {
                return entry.getValue().getOrDefault(actionType, 0.0f);
            }
        }

        return 0.0f;
    }

    public static float[] getShieldValues(net.minecraft.world.item.Item item) {

        if (ITEM_COST_CACHE.containsKey(item)) {
            Map<String, Float> map = ITEM_COST_CACHE.get(item);
            return new float[]{map.getOrDefault("BLOCK_BASE", 0.0f), map.getOrDefault("BLOCK_MULT", 0.0f)};
        }

        for (Map.Entry<net.minecraft.tags.TagKey<Item>, Map<String, Float>> entry : TAG_COST_CACHE.entrySet()) {
            if (item.builtInRegistryHolder().is(entry.getKey())) {
                Map<String, Float> map = entry.getValue();
                return new float[]{map.getOrDefault("BLOCK_BASE", 0.0f), map.getOrDefault("BLOCK_MULT", 0.0f)};
            }
        }

        return new float[]{0f, 0f};
    }

    public static float applyTirelessDiscount(ItemStack stack, float originalCost) {
        if (!StaminaConfig.COMMON.enableEnchants.get()) return originalCost;
        if (stack.isEmpty() || originalCost <= 0) return originalCost;
        
        int tirelessLevel = stack.getEnchantmentLevel(com.peakstamina.registry.StaminaEnchantments.TIRELESS.get());
        if (tirelessLevel > 0) {
            double discount = 0.0;
            if (tirelessLevel == 1) {
                discount = StaminaConfig.COMMON.tirelessLvl1.get();
            } else if (tirelessLevel == 2) {
                discount = StaminaConfig.COMMON.tirelessLvl2.get();
            } else {
                discount = StaminaConfig.COMMON.tirelessLvl3.get();
            }
            
            float multiplier = 1.0f - (float) discount;
            return originalCost * Math.max(0.0f, multiplier); 
        }
        return originalCost;
    }
}
