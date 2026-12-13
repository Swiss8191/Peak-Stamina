package com.peakstamina.handlers.core;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;
import com.peakstamina.capabilities.StaminaCapability;
import com.peakstamina.config.StaminaConfig;
import com.peakstamina.config.StaminaLists;
import com.peakstamina.data.StaminaData;
import com.peakstamina.handlers.mechanics.WeightHandler;
import com.peakstamina.network.packets.PacketSyncStamina;
import com.peakstamina.peakStaminaMod;
import com.peakstamina.registry.StaminaAttributes;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.BaseFireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.ItemAbilities;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;
import net.neoforged.neoforge.event.entity.living.LivingEvent.LivingJumpEvent;
import net.neoforged.neoforge.event.entity.living.LivingShieldBlockEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

@EventBusSubscriber(modid = peakStaminaMod.MODID)
public class ServerStaminaHandler {

    private static final Logger LOGGER = LogUtils.getLogger();

    private static final ResourceLocation EXHAUSTED_SPEED_ID = ResourceLocation.fromNamespaceAndPath(peakStaminaMod.MODID, "exhausted_speed");

    private static List<UniversalPenaltyData> cachedUniversalPenalties = null;
    private static List<UniversalBuffData> cachedUniversalBuffs = null;
    private static List<ExhaustionPenaltyData> cachedExhaustionPenalties = null;
    private static List<ExhaustionPenaltyData> cachedFullStaminaBuffs = null;
    private static final Map<Item, Map<String, Float>> ITEM_COST_CACHE = new HashMap<>();
    private static final Map<TagKey<Item>, Map<String, Float>> TAG_COST_CACHE = new HashMap<>();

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
        Holder<MobEffect> effect;
    }

    private static class UniversalBuffData {

        String type;
        String key;
        String actionMode;
        String[] nbtPath;
        Holder<MobEffect> effect;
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
        public List<AbstractMap.SimpleEntry<String, Double>> specificCures = new ArrayList<>();
        public List<StaminaData.BuffInstance> attributeBuffs = new ArrayList<>();
    }

    private static class ExhaustionPenaltyData {
        net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute> attribute;
        String attrName;
        double amount;
        net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation operation;
        net.minecraft.resources.ResourceLocation id;
        String type = "ATTRIBUTE";
        net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effect;
        int effectDuration;
        boolean isEffect = false;
    }

    public static void refreshAllCaches() {
        refreshUniversalPenalties(StaminaLists.LISTS.universalPenalties.get());
        refreshUniversalBuffs(StaminaLists.LISTS.universalBuffs.get());
        refreshExhaustionPenalties(StaminaLists.LISTS.customExhaustionPenalties.get());
        refreshFullStaminaBuffs(StaminaLists.LISTS.customFullStaminaBuffs.get());
        refreshItemCostCache(StaminaLists.LISTS.itemCosts.get(), StaminaLists.LISTS.itemCostTags.get());
        refreshConsumableCache(StaminaLists.LISTS.consumableValues.get());

        if (net.neoforged.fml.ModList.get().isLoaded("walljump")) {
            com.peakstamina.compat.walljump.WallJumpCompat.refreshCache();
        }
    }

    public static void consumeStamina(StaminaData cap, float amount) {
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

    public static void sync(ServerPlayer player, StaminaData cap) {
        PacketDistributor.sendToPlayer(player, new PacketSyncStamina(
                cap.stamina, cap.maxStamina, cap.fatiguePenalty, cap.currentHungerPenalty,
                cap.poisonPenalty, cap.weightPenalty, cap.exhaustionCooldown, cap.bonusStamina, cap.penaltyValues, cap.activeBuffs));
    }

    public static boolean hasInfiniteStamina(LivingEntity entity) {
        List<? extends String> effects = StaminaLists.LISTS.infiniteStaminaEffects.get();
        for (String id : effects) {
            if (id == null || id.trim().isEmpty()) continue;
            ResourceLocation loc = ResourceLocation.tryParse(id.trim());
            if (loc != null && BuiltInRegistries.MOB_EFFECT.containsKey(loc)) {
                var effect = BuiltInRegistries.MOB_EFFECT.getHolder(loc).orElse(null);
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
                if (loc != null && BuiltInRegistries.ITEM.containsKey(loc)) {
                    Item item = BuiltInRegistries.ITEM.get(loc);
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
                    TagKey<Item> tagKey = TagKey.create(BuiltInRegistries.ITEM.key(), loc);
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
                if (loc != null && BuiltInRegistries.ITEM.containsKey(loc)) {
                    Item item = BuiltInRegistries.ITEM.get(loc);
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
                            int sec = Integer.parseInt(parts[++i].trim());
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
                            data.specificCures.add(new AbstractMap.SimpleEntry<>(target, amount));
                        } else if (token.equals("ATTRIBUTE") && i + 4 < parts.length) {
                            String attrName = parts[++i].trim();
                            int op = (int) Double.parseDouble(parts[++i].trim());
                            double amount = Double.parseDouble(parts[++i].trim());
                            int durationTicks = (int) Double.parseDouble(parts[++i].trim()) * 20; 
                            data.attributeBuffs.add(new StaminaData.BuffInstance(attrName, amount, op, durationTicks));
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

        if (event.getEntity() instanceof ServerPlayer player) {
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
        AttributeInstance attr = player.getAttribute(net.minecraft.core.registries.BuiltInRegistries.ATTRIBUTE.wrapAsHolder(StaminaAttributes.MAX_STAMINA.get()));
        if (attr != null) {
            attr.setBaseValue(StaminaConfig.COMMON.initialMaxStamina.get());
        }
    }

    public static int getRecoveryDelay(Player player) {
        int baseDelay = StaminaConfig.COMMON.recoveryDelay.get();
        double mult = getAttributeValue(player, StaminaAttributes.REGEN_DELAY_MULTIPLIER, 1.0);
        return (int) (baseDelay * mult);
    }

    @SubscribeEvent
    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!StaminaConfig.COMMON.enableStamina.get()) return;

        Player player = event.getEntity();
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) return;
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) return;

        if (player.getPersistentData().contains("peak_stamina_restore_sprint")) {
            player.getPersistentData().remove("peak_stamina_restore_sprint");
            if (!player.isSprinting() && !player.isCrouching()) {
                player.setSprinting(true);
            }
        }

        StaminaData cap = player.getData(StaminaCapability.STAMINA);

        if (player.isInWater() && StaminaConfig.COMMON.sinkInWaterWhenExhausted.get()) {
            if (cap != null && cap.stamina <= 0) {
                net.minecraft.world.phys.Vec3 motion = player.getDeltaMovement();
                if (motion.y < 0.15) {
                    double sinkGravity = StaminaConfig.COMMON.exhaustedWaterGravity.get();
                    player.setDeltaMovement(motion.x, Math.min(motion.y, sinkGravity), motion.z);
                }
            }
        }

        if (player.level().isClientSide) {
            player.getPersistentData().putDouble("peak_last_x", player.getX());
            player.getPersistentData().putDouble("peak_last_y", player.getY());
            player.getPersistentData().putDouble("peak_last_z", player.getZ());
            return;
        }

        boolean isInfinite = hasInfiniteStamina(player);

        if (cachedUniversalPenalties == null) {
            refreshAllCaches();
        }

        if (com.peakstamina.compat.walljump.WallJumpCompat.isLoaded()) {
            com.peakstamina.compat.walljump.WallJumpCompat.tick(player, cap);
        }

        if (player.tickCount % 20 == 0) {
            if (StaminaConfig.COMMON.enableWeightSystem.get()) {
                double rawWeight = WeightHandler.calculateTotalWeight(player);
                double weightMult = getAttributeValue(player, StaminaAttributes.WEIGHT_CALC_MULTIPLIER, 1.0);
                double effectiveWeight = rawWeight * weightMult;

                AttributeInstance weightAttr = player.getAttribute(net.minecraft.core.registries.BuiltInRegistries.ATTRIBUTE.wrapAsHolder(StaminaAttributes.CURRENT_WEIGHT.get()));
                if (weightAttr != null) {
                    weightAttr.setBaseValue(effectiveWeight);
                }

                double weightLimitAttr = getAttributeValue(player, StaminaAttributes.WEIGHT_LIMIT, 0.0);
                double bonus = weightLimitAttr / 2.0;
                double threshold = StaminaConfig.COMMON.weightPenaltyThreshold.get() + bonus;
                double limit = StaminaConfig.COMMON.weightPenaltyLimit.get() + (bonus * 2);
                double maxPen = StaminaConfig.COMMON.maxWeightPenaltyAmount.get();
                double globalMult = getAttributeValue(player, StaminaAttributes.MAX_GLOBAL_PENALTY_MULTIPLIER, 1.0);
                double weightMultAttr = getAttributeValue(player, StaminaAttributes.MAX_WEIGHT_PENALTY_MULTIPLIER, 1.0);

                float newWeightPenalty = 0.0f;
                if (effectiveWeight > threshold) {
                    double range = limit - threshold;
                    if (range <= 0) {
                        range = 1.0;
                    }
                    double excess = effectiveWeight - threshold;
                    double ratio = Mth.clamp(excess / range, 0.0, 1.0);
                    newWeightPenalty = (float) (maxPen * ratio * globalMult * weightMultAttr);
                }
                cap.weightPenalty = newWeightPenalty;
            } else {
                AttributeInstance weightAttr = player.getAttribute(net.minecraft.core.registries.BuiltInRegistries.ATTRIBUTE.wrapAsHolder(StaminaAttributes.CURRENT_WEIGHT.get()));
                if (weightAttr != null) {
                    weightAttr.setBaseValue(0.0);
                }
                cap.weightPenalty = 0.0f;
            }
        }

        if (!cap.activeBuffs.isEmpty()) {
            Iterator<StaminaData.BuffInstance> it = cap.activeBuffs.iterator();
            while (it.hasNext()) {
                StaminaData.BuffInstance buff = it.next();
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
                double bonusDecayRateMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_RATE, 1.0);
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
        AttributeInstance maxAttrInst = player.getAttribute(net.minecraft.core.registries.BuiltInRegistries.ATTRIBUTE.wrapAsHolder(StaminaAttributes.MAX_STAMINA.get()));
        if (maxAttrInst != null) {
            baseAttr = maxAttrInst.getValue();
        }

        double regenMult = getAttributeValue(player, StaminaAttributes.STAMINA_REGEN, 1.0);
        double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
        double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);
        double penaltyGainMult = getAttributeValue(player, StaminaAttributes.PENALTY_GAIN_MULTIPLIER, 1.0);
        double penaltyDecayMult = getAttributeValue(player, StaminaAttributes.PENALTY_DECAY_MULTIPLIER, 1.0);
        double penaltyAmountMult = getAttributeValue(player, StaminaAttributes.MAX_GLOBAL_PENALTY_MULTIPLIER, 1.0);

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

        float targetHungerPenalty = 0.0f;
        float maxHungerPen = StaminaConfig.COMMON.maxHungerPenalty.get().floatValue();
        int foodLevel = player.getFoodData().getFoodLevel();
        int hungerThreshold = StaminaConfig.COMMON.hungerPenaltyThreshold.get();

        if (foodLevel <= hungerThreshold && hungerThreshold > 0) {
            targetHungerPenalty = ((float) (hungerThreshold - foodLevel) / (float) hungerThreshold) * maxHungerPen;
        }
        double hungerMult = getAttributeValue(player, StaminaAttributes.MAX_HUNGER_PENALTY_MULTIPLIER, 1.0);
        targetHungerPenalty *= (float) (penaltyAmountMult * hungerMult);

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
                        double diff = data.isReverse ? data.threshold - currentValue : currentValue - data.threshold;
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
                cap.penaltyValues[i] = Math.min(targetPenaltyVal, room);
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
                double fatigueMult = getAttributeValue(player, StaminaAttributes.MAX_FATIGUE_PENALTY_MULTIPLIER, 1.0);
                maxExertion *= (float) (penaltyAmountMult * fatigueMult);
                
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
                }else {
                    cap.fatiguePenalty = Math.max(0.0f, cap.fatiguePenalty - decayRate);
                }
            }
        }

        float effectiveMax = (float) baseAttr - cap.fatiguePenalty - cap.currentHungerPenalty - cap.poisonPenalty - totalModPenalty - cap.weightPenalty;
        if (effectiveMax < minMax) {
            effectiveMax = minMax;
        }
        cap.maxStamina = effectiveMax;

        double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY, 1.0);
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
                    }else if (data.actionMode.contains("_UNDER")) {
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
                                double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY, 1.0);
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
                                    double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY, 1.0);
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
                                    double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY, 1.0);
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
        
        if (!isInfinite) {
            float swimCost = StaminaConfig.COMMON.depletionSwim.get().floatValue();
            float climbCost = StaminaConfig.COMMON.depletionClimb.get().floatValue();
            float sprintCost = StaminaConfig.COMMON.depletionSprint.get().floatValue();
            float elytraCost = StaminaConfig.COMMON.depletionElytra.get().floatValue();

            double swimMult = getAttributeValue(player, StaminaAttributes.SWIM_COST_MULTIPLIER, 1.0);
            double climbMult = getAttributeValue(player, StaminaAttributes.CLIMB_COST_MULTIPLIER, 1.0);
            double sprintMult = getAttributeValue(player, StaminaAttributes.SPRINT_COST_MULTIPLIER, 1.0);
            double elytraMult = getAttributeValue(player, StaminaAttributes.ELYTRA_COST_MULTIPLIER, 1.0);

            if (player.isFallFlying() && elytraCost != 0) {
            double finalCost = elytraCost > 0 ? elytraCost * usageMult * elytraMult : elytraCost * actionRecoveryMult;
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
                    player.setDeltaMovement(motion.x * stallDrag, Math.min(motion.y * stallDrag + stallGravity, motion.y), motion.z * stallDrag);
                    player.hurtMarked = true;
                }
                double currentSpeed = player.getDeltaMovement().horizontalDistance();
                if (currentSpeed < StaminaConfig.COMMON.exhaustedElytraMinSpeed.get()) {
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
        } else if (player.onClimbable() && !player.isCrouching() && Math.abs(player.getY() - player.yo) > 0.001 && climbCost != 0) {
            double finalCost = climbCost > 0 ? climbCost * usageMult * climbMult : climbCost * actionRecoveryMult;
            if (finalCost > 0) {
                consumeStamina(cap, (float) finalCost); 
            } else {
                cap.stamina -= (float) finalCost;
            }
            isConsuming = climbCost > 0;
        } else if (player.isSprinting() && sprintCost != 0) {
                double finalCost = sprintCost > 0 ? sprintCost * usageMult * sprintMult : sprintCost * actionRecoveryMult;
                
                if (finalCost > 0) {
                    consumeStamina(cap, (float) finalCost);
                } else {
                    cap.stamina -= (float) finalCost;
                }

                isConsuming = sprintCost > 0;
            }
        }

        cap.stamina = Math.min(cap.stamina, cap.maxStamina);

        if (isConsuming) {
            cap.staminaRegenDelay = getRecoveryDelay(player);
            if (cap.stamina <= 0) {
                int baseExhaustion = StaminaConfig.COMMON.exhaustionCooldownDuration.get();
                double exhMult = getAttributeValue(player, StaminaAttributes.EXHAUSTION_DURATION_MULTIPLIER, 1.0);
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
            }
        }

        cap.stamina = Math.max(0, Math.min(cap.stamina, cap.maxStamina));

        if (cap.stamina <= 0 && player.isUsingItem()) {
            float tickCost = getConfiguredItemCost(player.getUseItem().getItem(), "TICK");
            if (tickCost > 0) {
                player.stopUsingItem();
            }
        }

        if (cap.exhaustionCooldown > 0) {
            cap.exhaustionCooldown--;
        }

        boolean isExhausted = cap.stamina <= 0 || cap.exhaustionCooldown > 0;
        boolean isFullStamina = !isExhausted && cap.stamina >= cap.maxStamina - 0.001f;
        updateCustomPenalties(player, isExhausted, isFullStamina);

        AttributeInstance currentStaminaAttr = player.getAttribute(net.minecraft.core.registries.BuiltInRegistries.ATTRIBUTE.wrapAsHolder(StaminaAttributes.CURRENT_STAMINA.get()));
        if (currentStaminaAttr != null) {
            if (Math.abs(currentStaminaAttr.getBaseValue() - cap.stamina) > 0.1) {
                currentStaminaAttr.setBaseValue(cap.stamina);
            }
        }

        cap.lastTickStamina = cap.stamina;
        boolean timeToSync = player.tickCount % 20 == 0;
        boolean staminaChangedSignificantly = Math.abs(cap.stamina - cap.lastSyncedStamina) >= 1.0f;
        if (timeToSync || staminaChangedSignificantly) {
            sync((ServerPlayer) player, cap);
            cap.lastSyncedStamina = cap.stamina;
        }

        // Set previous position memory at the very end to properly calculate distance next tick
        player.getPersistentData().putDouble("peak_last_x", player.getX());
        player.getPersistentData().putDouble("peak_last_y", player.getY());
        player.getPersistentData().putDouble("peak_last_z", player.getZ());
    }

    public static void refreshUniversalPenalties(List<? extends String> configList) {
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
                        if (loc != null && BuiltInRegistries.MOB_EFFECT.containsKey(loc)) {
                            data.effect = BuiltInRegistries.MOB_EFFECT.getHolder(loc).orElse(null);
                        }
                    }
                    cachedUniversalPenalties.add(data);
                }
            } catch (Exception e) {
                LOGGER.error("Failed to parse universal penalty rule: " + entry);
            }
        }
    }

    public static void refreshUniversalBuffs(List<? extends String> configList) {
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
                        if (loc != null && BuiltInRegistries.MOB_EFFECT.containsKey(loc)) {
                            data.effect = BuiltInRegistries.MOB_EFFECT.getHolder(loc).orElse(null);
                        }
                    }
                    cachedUniversalBuffs.add(data);
                }
            } catch (Exception e) {
                LOGGER.error("Failed to parse universal buff rule: " + entry);
            }
        }
    }

    private static void refreshExhaustionPenalties(List<? extends String> configList) {
        cachedExhaustionPenalties = parseStatusModifierList(configList, "exhaust_");
    }

    private static void refreshFullStaminaBuffs(List<? extends String> configList) {
        cachedFullStaminaBuffs = parseStatusModifierList(configList, "full_buff_");
    }

    private static List<ExhaustionPenaltyData> parseStatusModifierList(List<? extends String> configList, String idPrefix) {
        List<ExhaustionPenaltyData> list = new ArrayList<>();
        for (String entry : configList) {
            try {
                String[] parts = entry.split(";");
                if (parts.length < 3) continue;

                String firstToken = parts[0].trim();
                ExhaustionPenaltyData data = new ExhaustionPenaltyData();

                if (firstToken.equalsIgnoreCase("EFFECT") && parts.length >= 4) {
                    data.type = "EFFECT";
                    data.isEffect = true;
                    ResourceLocation loc = ResourceLocation.tryParse(parts[1].trim());
                    if (loc != null && BuiltInRegistries.MOB_EFFECT.containsKey(loc)) {
                        data.effect = BuiltInRegistries.MOB_EFFECT.getHolder(loc).orElse(null);
                        data.amount = Double.parseDouble(parts[2].trim());
                        data.effectDuration = (int) Float.parseFloat(parts[3].trim());
                        if (data.effect != null) list.add(data);
                    }
                } else {
                    String targetId = firstToken;
                    int offset = 0;
                    if (firstToken.equalsIgnoreCase("ATTRIBUTE") && parts.length >= 4) {
                        targetId = parts[1].trim();
                        offset = 1;
                    }

                    ResourceLocation loc = ResourceLocation.tryParse(targetId);
                    if (loc == null) continue;

                    double val = Double.parseDouble(parts[1 + offset].trim());
                    int opOrDur = (int) Float.parseFloat(parts[2 + offset].trim());

                    if (BuiltInRegistries.ATTRIBUTE.containsKey(loc)) {
                        data.type = "ATTRIBUTE";
                        data.attrName = targetId;
                        data.amount = val;
                        AttributeModifier.Operation[] ops = AttributeModifier.Operation.values();
                        data.operation = ops[Math.min(Math.max(0, opOrDur), ops.length - 1)];
                        data.attribute = BuiltInRegistries.ATTRIBUTE.getHolder(loc).orElse(null);
                        if (data.attribute != null) {
                            data.id = ResourceLocation.fromNamespaceAndPath(peakStaminaMod.MODID, idPrefix + data.attrName.replace(":", "_"));
                            list.add(data);
                        }
                    } else if (BuiltInRegistries.MOB_EFFECT.containsKey(loc)) {
                        data.type = "EFFECT";
                        data.isEffect = true;
                        data.effect = BuiltInRegistries.MOB_EFFECT.getHolder(loc).orElse(null);
                        data.amount = val;
                        data.effectDuration = opOrDur;
                        if (data.effect != null) list.add(data);
                    }
                }
            } catch (Exception ignored) {}
        }
        return list;
    }

    public static void processActionCost(Player player, StaminaData cap, float baseCost, double actionMult) {
        double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
        double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);

        double finalCost;
        if (baseCost > 0) {
            finalCost = baseCost * usageMult * actionMult;
            consumeStamina(cap, (float) finalCost);
            cap.staminaRegenDelay = getRecoveryDelay(player);
        } else {
            finalCost = baseCost * actionRecoveryMult;
            cap.stamina -= (float) finalCost;
        }

        cap.stamina = Math.clamp(cap.stamina, 0, cap.maxStamina);

        if (player instanceof ServerPlayer serverPlayer) {
            sync(serverPlayer, cap);
        }
    }

    public static double getAttributeValue(Player player, java.util.function.Supplier<Attribute> attrSupplier, double fallback) {
        AttributeInstance instance = player.getAttribute(net.minecraft.core.registries.BuiltInRegistries.ATTRIBUTE.wrapAsHolder(attrSupplier.get()));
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
            if (currentTag instanceof NumericTag num) {
                return num.getAsDouble();
            }
            return Double.NaN;
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static void updateCustomPenalties(Player player, boolean isExhausted, boolean isFullStamina) {
        AttributeInstance sprintAttr = player.getAttribute(net.minecraft.core.registries.BuiltInRegistries.ATTRIBUTE.wrapAsHolder(StaminaAttributes.EXHAUSTED_SPRINT_SPEED.get()));
        if (sprintAttr != null) {
            AttributeModifier existing = sprintAttr.getModifier(EXHAUSTED_SPEED_ID);
            if (isExhausted) {
                if (existing == null) {
                    double val = StaminaConfig.COMMON.exhaustedSpeedPenalty.get();
                    if (val != 0.0) {
                        sprintAttr.addTransientModifier(new AttributeModifier(EXHAUSTED_SPEED_ID, val, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
                    }
                }
            } else {
                if (existing != null) {
                    sprintAttr.removeModifier(EXHAUSTED_SPEED_ID);
                }
            }
        }

        if (cachedExhaustionPenalties != null) {
            applyStatusModifiers(player, cachedExhaustionPenalties, isExhausted);
        }
        if (cachedFullStaminaBuffs != null) {
            applyStatusModifiers(player, cachedFullStaminaBuffs, isFullStamina);
        }
    }

    private static void applyStatusModifiers(Player player, List<ExhaustionPenaltyData> modifierList, boolean conditionMet) {
        for (ExhaustionPenaltyData data : modifierList) {
            try {
                if (data.type.equals("EFFECT") || data.isEffect) {
                    if (conditionMet && data.effect != null && player.tickCount % 10 == 0) {
                        player.addEffect(new net.minecraft.world.effect.MobEffectInstance(data.effect, data.effectDuration, (int) data.amount, false, false, true));
                    }
                } else if (data.attribute != null) {
                    AttributeInstance instance = player.getAttribute(data.attribute);
                    if (instance == null) continue;

                    AttributeModifier existing = instance.getModifier(data.id);
                    if (conditionMet) {
                        if (existing == null) {
                            instance.addTransientModifier(new AttributeModifier(data.id, data.amount, data.operation));
                        }
                    } else {
                        if (existing != null) {
                            instance.removeModifier(data.id);
                        }
                    }
                }
            } catch (Exception ignored) {}
        }
    }

    @SubscribeEvent
    public static void onJump(LivingJumpEvent event) {
        if (!StaminaConfig.COMMON.enableStamina.get()) {
            return;
        }
        if (event.getEntity() instanceof Player p && !p.level().isClientSide) {
            if (p.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
                return;
            }
            if (p.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
                return;
            }
            if (hasInfiniteStamina(p)) {
                return;
            }

            float jumpCost = StaminaConfig.COMMON.depletionJump.get().floatValue();
            double jumpMult = getAttributeValue(p, StaminaAttributes.JUMP_COST_MULTIPLIER, 1.0);
            double actionRecoveryMult = getAttributeValue(p, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);

            if (jumpCost != 0) {
                StaminaData cap = p.getData(StaminaCapability.STAMINA);
                double finalCost;
                if (jumpCost > 0) {
                    double usageMult = getAttributeValue(p, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
                    finalCost = jumpCost * usageMult * jumpMult;
                } else {
                    finalCost = jumpCost * actionRecoveryMult;
                }

                if (finalCost > 0) {
                    consumeStamina(cap, (float) finalCost); 
                }else {
                    cap.stamina -= (float) finalCost;
                }

                if (cap.stamina < 0) {
                    cap.stamina = 0;
                }
                if (cap.stamina > cap.maxStamina) {
                    cap.stamina = cap.maxStamina;
                }

                if (jumpCost > 0) {
                    cap.staminaRegenDelay = getRecoveryDelay(p);
                }

                sync((ServerPlayer) p, cap);
            }
        }
    }

    @SubscribeEvent
    public static void onAttack(AttackEntityEvent event) {
        if (!StaminaConfig.COMMON.enableStamina.get() || event.getEntity().level().isClientSide) {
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
        Item weaponItem = weapon.getItem();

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
        double attackMult = getAttributeValue(player, StaminaAttributes.ATTACK_COST_MULTIPLIER, 1.0);

        if (attackCost != 0) {
            if (player.isSprinting()) {
                player.getPersistentData().putBoolean("peak_stamina_restore_sprint", true);
            }

            StaminaData cap = player.getData(StaminaCapability.STAMINA);
            processActionCost(player, cap, attackCost, attackMult);

            if (cap.stamina <= 0 && attackCost > 0 && StaminaConfig.COMMON.enableAttackCooldownWhenExhausted.get()) {
                int cd = StaminaConfig.COMMON.exhaustedAttackCooldownDuration.get();
                if (cd > 0) {
                    player.getCooldowns().addCooldown(weaponItem, cd);
                }
            }
        }
    }

    @SubscribeEvent
    public static void onBlockBroken(BlockEvent.BreakEvent event) {
        if (!StaminaConfig.COMMON.enableStamina.get() || event.getPlayer().level().isClientSide) {
            return;
        }
        Player player = event.getPlayer();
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
        float breakCost = StaminaConfig.COMMON.depletionBlockBreak.get().floatValue();
        breakCost = applyTirelessDiscount(player.getItemInHand(hand), breakCost);
        double breakMult = getAttributeValue(player, StaminaAttributes.BLOCK_BREAK_COST_MULTIPLIER, 1.0);

        if (breakCost != 0) {
            StaminaData cap = player.getData(StaminaCapability.STAMINA);
            processActionCost(player, cap, breakCost, breakMult);
        }
    }

    @SubscribeEvent
    public static void onRightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (!StaminaConfig.COMMON.enableStamina.get() || event.getEntity().level().isClientSide) {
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

        ItemStack stack = event.getItemStack();
        float cost = applyTirelessDiscount(stack, getConfiguredItemCost(stack.getItem(), "USE_ON_BLOCK"));

        if (cost > 0) {
            boolean isValidAction = false;
            BlockState state = event.getLevel().getBlockState(event.getPos());
            UseOnContext context = new UseOnContext(player, event.getHand(), event.getHitVec());

            BlockState modifiedState = state.getToolModifiedState(context, ItemAbilities.AXE_STRIP, false);
            if (modifiedState == null) {
                modifiedState = state.getToolModifiedState(context, ItemAbilities.HOE_TILL, false);
            }
            if (modifiedState == null) {
                modifiedState = state.getToolModifiedState(context, ItemAbilities.SHOVEL_FLATTEN, false);
            }

            if (modifiedState != null) {
                isValidAction = true;
            }

            if (!isValidAction && (stack.is(Items.FLINT_AND_STEEL) || stack.is(Items.FIRE_CHARGE))) {
                net.minecraft.core.BlockPos placePos = event.getPos().relative(event.getHitVec().getDirection());
                if (BaseFireBlock.getState(event.getLevel(), placePos).canSurvive(event.getLevel(), placePos)) {
                    isValidAction = true;
                }
            }

            if (isValidAction) {
                StaminaData cap = player.getData(StaminaCapability.STAMINA);
                double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
                double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);
                double finalCost;

                if (cost > 0) {
                    finalCost = cost * usageMult; 
                }else {
                    finalCost = cost * actionRecoveryMult;
                }

                float totalAvailable = cap.stamina + cap.bonusStamina;

                if (cost > 0 && totalAvailable < finalCost) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                } else {
                    if (finalCost > 0) {
                        consumeStamina(cap, (float) finalCost); 
                    }else {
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
                    sync((ServerPlayer) player, cap);
                }
            }
        }
    }

    @SubscribeEvent
    public static void onBlockPlaced(BlockEvent.EntityPlaceEvent event) {
        if (!StaminaConfig.COMMON.enableStamina.get()) {
            return;
        }
        if (event.getEntity() instanceof Player player && !player.level().isClientSide) {
            if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) {
                return;
            }
            if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) {
                return;
            }
            if (hasInfiniteStamina(player)) {
                return;
            }

            float placeCost = StaminaConfig.COMMON.depletionBlockPlace.get().floatValue();
            double placeMult = getAttributeValue(player, StaminaAttributes.BLOCK_PLACE_COST_MULTIPLIER, 1.0);
            double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);

            if (placeCost != 0) {
                StaminaData cap = player.getData(StaminaCapability.STAMINA);
                double finalCost;
                if (placeCost > 0) {
                    double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
                    finalCost = placeCost * usageMult * placeMult;
                } else {
                    finalCost = placeCost * actionRecoveryMult;
                }

                if (finalCost > 0) {
                    consumeStamina(cap, (float) finalCost); 
                }else {
                    cap.stamina -= (float) finalCost;
                }

                if (cap.stamina < 0) {
                    cap.stamina = 0;
                }
                if (cap.stamina > cap.maxStamina) {
                    cap.stamina = cap.maxStamina;
                }

                if (placeCost > 0) {
                    cap.staminaRegenDelay = getRecoveryDelay(player);
                }
                sync((ServerPlayer) player, cap);
            }
        }
    }

    @SubscribeEvent
    public static void onItemUseTick(LivingEntityUseItemEvent.Tick event) {
        if (!StaminaConfig.COMMON.enableStamina.get() || !(event.getEntity() instanceof Player player)) {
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
            StaminaData cap = player.getData(StaminaCapability.STAMINA);
            double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);
            double useItemMult = getAttributeValue(player, StaminaAttributes.ITEM_COST_MULTIPLIER, 1.0);
            double tickActionMult = getAttributeValue(player, StaminaAttributes.TICK_COST_MULTIPLIER, 1.0);
            double finalCost;

            if (cost > 0) {
                double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
                finalCost = cost * usageMult * useItemMult * tickActionMult;
            } else {
                finalCost = cost * actionRecoveryMult;
            }

            if (finalCost > 0) {
                consumeStamina(cap, (float) finalCost); 
            }else {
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
        }
    }

    @SubscribeEvent
    public static void onShieldBlock(LivingShieldBlockEvent event) {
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

        Item usedItem = player.getUseItem().getItem();
        if (usedItem == Items.AIR) {
            usedItem = player.getMainHandItem().is(Tags.Items.TOOLS_SHIELD) ? player.getMainHandItem().getItem() : player.getOffhandItem().getItem();
        }

        final Item itemForCooldown = usedItem;
        float[] values = getShieldValues(usedItem);
        float baseCost = values[0];
        float multiplier = values[1];

        float damage = event.getBlockedDamage();
        float cost = baseCost + (damage * multiplier);
        ItemStack shieldStack = player.getUseItem().getItem() == usedItem ? player.getUseItem() : (player.getMainHandItem().getItem() == usedItem ? player.getMainHandItem() : player.getOffhandItem());
        cost = applyTirelessDiscount(shieldStack, cost);

        if (cost != 0) {
            final float finalShieldCost = cost;
            StaminaData cap = player.getData(StaminaCapability.STAMINA);
            double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);
            double blockMult = getAttributeValue(player, StaminaAttributes.SHIELD_BLOCK_COST_MULTIPLIER, 1.0);
            double finalCost;

            if (finalShieldCost > 0) {
                double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
                finalCost = finalShieldCost * usageMult * blockMult;
            } else {
                finalCost = finalShieldCost * actionRecoveryMult;
            }

            if (finalCost > 0) {
                consumeStamina(cap, (float) finalCost); 
            }else {
                cap.stamina -= (float) finalCost;
            }

            if (cap.stamina > cap.maxStamina) {
                cap.stamina = cap.maxStamina;
            }
            if (cap.stamina < 0) {
                cap.stamina = 0;
            }

            if (finalShieldCost > 0) {
                cap.staminaRegenDelay = getRecoveryDelay(player);
                if (cap.stamina <= 0) {
                    player.stopUsingItem();
                    int cd = StaminaConfig.COMMON.itemInterruptionCooldown.get();
                    if (cd > 0) {
                        player.getCooldowns().addCooldown(itemForCooldown, cd);
                    }
                }
            }
            sync((ServerPlayer) player, cap);
        }
    }

    @SubscribeEvent(priority = net.neoforged.bus.api.EventPriority.HIGHEST)
    public static void onSwordParryPreCheck(net.neoforged.neoforge.event.entity.EntityInvulnerabilityCheckEvent event) {
        if (event.isInvulnerable()) return;
        if (!com.peakstamina.compat.swordblocking.SwordBlockingCompat.isLoaded()) return;
        if (!(event.getEntity() instanceof Player player) || player.level().isClientSide()) return;
        if (!StaminaConfig.COMMON.enableStamina.get()) return;
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) return;
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) return;
        if (hasInfiniteStamina(player)) return;

        if (com.peakstamina.compat.swordblocking.SwordBlockingCompat.isSwordBlocking(player)) {
            if (!com.peakstamina.compat.swordblocking.SwordBlockingCompat.canBlockDamage(player, event.getSource())) {
                return;
            }

            boolean isSwordParrying = com.peakstamina.compat.swordblocking.SwordBlockingCompat.isParrying(player);
            if (!isSwordParrying) return; // Normal blocks proceed to LivingIncomingDamageEvent where we have the damage amount

            // Prevent duplicate trigger within the same tick
            if (player.getPersistentData().getInt("peak_last_sword_parry_tick") == player.tickCount) {
                return;
            }
            player.getPersistentData().putInt("peak_last_sword_parry_tick", player.tickCount);

            ItemStack swordStack = player.getUseItem();
            Item usedItem = swordStack.getItem();

            float[] values = getShieldValues(usedItem);
            float baseCost = values[0];
            float cost = applyTirelessDiscount(swordStack, baseCost);

            double parryCostMult = getAttributeValue(player, StaminaAttributes.SWORDBLOCKING_PARRY_COST_MULTIPLIER, 1.0);
            cost *= (float) (StaminaLists.LISTS.swordBlockingParryMult.get().doubleValue() * parryCostMult);

            StaminaData cap = player.getData(StaminaCapability.STAMINA);
            double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
            double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);
            double blockMult = getAttributeValue(player, StaminaAttributes.SHIELD_BLOCK_COST_MULTIPLIER, 1.0);

            double finalCostCalc = 0;
            if (cost > 0) {
                finalCostCalc = cost * usageMult * blockMult;
            } else if (cost < 0) {
                finalCostCalc = cost * actionRecoveryMult;
            }

            if (finalCostCalc > 0) {
                consumeStamina(cap, (float) finalCostCalc);
            } else if (finalCostCalc < 0) {
                cap.stamina -= (float) finalCostCalc;
            }

            double bonusToAdd = StaminaLists.LISTS.swordBlockingParryBonus.get();
            double parryBonusMult = getAttributeValue(player, StaminaAttributes.SWORDBLOCKING_BONUS_GAIN_MULTIPLIER, 1.0);
            bonusToAdd *= parryBonusMult;

            if (bonusToAdd > 0) {
                cap.bonusStamina += (float) bonusToAdd;
                double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY, 1.0);
                float maxBonus = cap.maxStamina * (float) capacityMult;
                if (cap.bonusStamina > maxBonus) cap.bonusStamina = maxBonus;
                double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY, 1.0);
                cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
            }

            if (cap.stamina < 0) cap.stamina = 0;
            if (cap.stamina > cap.maxStamina) cap.stamina = cap.maxStamina;

            if (cost > 0) {
                cap.staminaRegenDelay = getRecoveryDelay(player);
                if (cap.stamina <= 0) {
                    player.stopUsingItem();
                    int cd = StaminaConfig.COMMON.itemInterruptionCooldown.get();
                    if (cd > 0) player.getCooldowns().addCooldown(usedItem, cd);
                }
            }

            sync((ServerPlayer) player, cap);
        }
    }

    @SubscribeEvent(priority = net.neoforged.bus.api.EventPriority.HIGHEST, receiveCanceled = true)
    public static void onShieldExpansionFallback(net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent event) {
        boolean shieldExpLoaded = com.peakstamina.compat.shieldexp.ShieldExpansionCompat.isLoaded();
        boolean swordBlockLoaded = com.peakstamina.compat.swordblocking.SwordBlockingCompat.isLoaded();

        if (!shieldExpLoaded && !swordBlockLoaded) return;

        if (!(event.getEntity() instanceof Player player)) return;
        if (player.level().isClientSide()) return;
        if (!StaminaConfig.COMMON.enableStamina.get()) return;
        if (player.isCreative() && StaminaConfig.COMMON.disableInCreative.get()) return;
        if (player.isSpectator() && StaminaConfig.COMMON.disableInSpectator.get()) return;
        if (hasInfiniteStamina(player)) return;

        // Handle Sword Blocking Mechanics 
        if (swordBlockLoaded && com.peakstamina.compat.swordblocking.SwordBlockingCompat.isSwordBlocking(player)) {
            if (player.getPersistentData().getInt("peak_last_sword_parry_tick") == player.tickCount) {
                return; // Already handled by parry pre-check this tick
            }
            if (event.getAmount() <= 0.0F || !com.peakstamina.compat.swordblocking.SwordBlockingCompat.canBlockDamage(player, event.getSource())) {
                return;
            }

            boolean isSwordParrying = com.peakstamina.compat.swordblocking.SwordBlockingCompat.isParrying(player);
            ItemStack swordStack = player.getUseItem();
            Item usedItem = swordStack.getItem();

            float[] values = getShieldValues(usedItem);
            float baseCost = values[0];
            float multiplier = values[1];

            float damage = event.getAmount();
            float cost = baseCost + (damage * multiplier);
            cost = applyTirelessDiscount(swordStack, cost);

            if (isSwordParrying) {
                double parryCostMult = getAttributeValue(player, StaminaAttributes.SWORDBLOCKING_PARRY_COST_MULTIPLIER, 1.0);
                cost *= (float) (StaminaLists.LISTS.swordBlockingParryMult.get().doubleValue() * parryCostMult);
            }

            final float finalSwordCost = cost;
            if (finalSwordCost == 0 && !isSwordParrying) return;

            StaminaData cap = player.getData(StaminaCapability.STAMINA);
            double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
            double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);
            double blockMult = getAttributeValue(player, StaminaAttributes.SHIELD_BLOCK_COST_MULTIPLIER, 1.0);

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
                double bonusToAdd = StaminaLists.LISTS.swordBlockingParryBonus.get();
                double parryBonusMult = getAttributeValue(player, StaminaAttributes.SWORDBLOCKING_BONUS_GAIN_MULTIPLIER, 1.0);
                bonusToAdd *= parryBonusMult;

                if (bonusToAdd > 0) {
                    cap.bonusStamina += (float) bonusToAdd;
                    double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY, 1.0);
                    float maxBonus = cap.maxStamina * (float) capacityMult;
                    if (cap.bonusStamina > maxBonus) cap.bonusStamina = maxBonus;
                    double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY, 1.0);
                    cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
                }
            }

            if (cap.stamina < 0) cap.stamina = 0;
            if (cap.stamina > cap.maxStamina) cap.stamina = cap.maxStamina;

            if (finalSwordCost > 0) {
                cap.staminaRegenDelay = getRecoveryDelay(player);
                if (cap.stamina <= 0) {
                    player.stopUsingItem();
                    int cd = StaminaConfig.COMMON.itemInterruptionCooldown.get();
                    if (cd > 0) player.getCooldowns().addCooldown(usedItem, cd);
                }
            }

            sync((ServerPlayer) player, cap);
            return;
        }

        // Handle Shield Expansion
        if (!shieldExpLoaded) return;

        if (event.getSource().getDirectEntity() == null || 
            event.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_SHIELD) || 
            event.getSource().is(net.minecraft.tags.DamageTypeTags.BYPASSES_ARMOR)) {
            return;
        }

        boolean isParrying = com.peakstamina.compat.shieldexp.ShieldExpansionCompat.isParrying(player);
        boolean isBlocking = player.isBlocking();

        if (!isBlocking && !isParrying) return;

        Item usedItem = player.getUseItem().getItem();
        if (usedItem == Items.AIR) {
            usedItem = player.getMainHandItem().is(Tags.Items.TOOLS_SHIELD)
                    ? player.getMainHandItem().getItem() : player.getOffhandItem().getItem();
        }

        final Item itemForCooldown = usedItem;
        float[] values = getShieldValues(usedItem);
        float baseCost = values[0];
        float multiplier = values[1];

        float damage = event.getAmount();
        float cost = baseCost + (damage * multiplier);

        ItemStack shieldStack = player.getUseItem().getItem() == usedItem
                ? player.getUseItem()
                : (player.getMainHandItem().getItem() == usedItem ? player.getMainHandItem() : player.getOffhandItem());
        cost = applyTirelessDiscount(shieldStack, cost);

        if (isParrying) {
            double parryCostMult = getAttributeValue(player, StaminaAttributes.SHIELDEXP_PARRY_COST_MULTIPLIER, 1.0);
            cost *= (float) (StaminaLists.LISTS.shieldExpParryMult.get().doubleValue() * parryCostMult);
        }

        final float finalShieldCost = cost;

        if (finalShieldCost == 0 && !isParrying) return;

        StaminaData cap = player.getData(StaminaCapability.STAMINA);
        double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
        double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);
        double blockMult = getAttributeValue(player, StaminaAttributes.SHIELD_BLOCK_COST_MULTIPLIER, 1.0);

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
            double bonusToAdd = StaminaLists.LISTS.shieldExpParryBonus.get();
            double parryBonusMult = getAttributeValue(player, StaminaAttributes.SHIELDEXP_BONUS_GAIN_MULTIPLIER, 1.0);
            bonusToAdd *= parryBonusMult;
            
            if (bonusToAdd > 0) {
                cap.bonusStamina += (float) bonusToAdd;
                double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY, 1.0);
                float maxBonus = cap.maxStamina * (float) capacityMult;
                if (cap.bonusStamina > maxBonus) cap.bonusStamina = maxBonus;
                double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY, 1.0);
                cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
            }
        }

        if (cap.stamina < 0) cap.stamina = 0;
        if (cap.stamina > cap.maxStamina) cap.stamina = cap.maxStamina;

        if (finalShieldCost > 0) {
            cap.staminaRegenDelay = getRecoveryDelay(player);
            if (cap.stamina <= 0) {
                player.stopUsingItem();
                int cd = StaminaConfig.COMMON.itemInterruptionCooldown.get();
                if (cd > 0) player.getCooldowns().addCooldown(itemForCooldown, cd);
            }
        }

        sync((ServerPlayer) player, cap);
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

        Item item = event.getItemStack().getItem();
        if (item == Items.FIREWORK_ROCKET && !player.isFallFlying()) {
            return;
        }

        float useCost = applyTirelessDiscount(event.getItemStack(), getConfiguredItemCost(item, "USE"));
        float tickCost = applyTirelessDiscount(event.getItemStack(), getConfiguredItemCost(item, "TICK"));

        if (useCost > 0 || tickCost > 0) {
            StaminaData cap = player.getData(StaminaCapability.STAMINA);
            double usageMult = getAttributeValue(player, StaminaAttributes.GLOBAL_STAMINA_USAGE, 1.0);
            double actionRecoveryMult = getAttributeValue(player, StaminaAttributes.STAMINA_ACTION_RECOVERY_MULTIPLIER, 1.0);
            double useItemMult = getAttributeValue(player, StaminaAttributes.ITEM_COST_MULTIPLIER, 1.0);
            double useActionMult = getAttributeValue(player, StaminaAttributes.USE_COST_MULTIPLIER, 1.0);
            double tickActionMult = getAttributeValue(player, StaminaAttributes.TICK_COST_MULTIPLIER, 1.0);

            if (useCost != 0) {
                double totalCost = useCost > 0 ? useCost * usageMult * useItemMult * useActionMult : useCost * actionRecoveryMult;
                float totalAvailable = cap.stamina + cap.bonusStamina;

                if (useCost > 0 && totalAvailable < totalCost) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                    return;
                }

                if (totalCost > 0) {
                    consumeStamina(cap, (float) totalCost); 
                }else {
                    cap.stamina -= (float) totalCost;
                }

                if (useCost > 0) {
                    cap.staminaRegenDelay = getRecoveryDelay(player);
                }
                if (!player.level().isClientSide) {
                    sync((ServerPlayer) player, cap);
                }
            }

            if (tickCost > 0) {
                double totalTickCost = tickCost * usageMult * useItemMult * tickActionMult;
                float totalAvailable = cap.stamina + cap.bonusStamina;

                if (totalAvailable < totalTickCost) {
                    event.setCanceled(true);
                    event.setCancellationResult(InteractionResult.FAIL);
                }
            }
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
        ConsumableData data = getConsumableData(stack);
        if (data == null) {
            return;
        }

        String sourceItemId = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        StaminaData cap = player.getData(StaminaCapability.STAMINA);
        double baseAttr = 100.0;
        AttributeInstance attr = player.getAttribute(net.minecraft.core.registries.BuiltInRegistries.ATTRIBUTE.wrapAsHolder(StaminaAttributes.MAX_STAMINA.get()));
        if (attr != null) {
            baseAttr = attr.getValue();
        }

        if (data.isPoison) {
            double maxPoison = StaminaConfig.COMMON.maxPoisonPenalty.get();
            double globalMult = getAttributeValue(player, StaminaAttributes.MAX_GLOBAL_PENALTY_MULTIPLIER, 1.0);
            double poisonMult = getAttributeValue(player, StaminaAttributes.MAX_POISON_PENALTY_MULTIPLIER, 1.0);
            double amount = data.poisonAmount * globalMult * poisonMult;
            maxPoison *= (globalMult * poisonMult);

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
            String attrName = "peakstamina:penalty_gain_multiplier";
            int op = 1; 

            StaminaData.BuffInstance newBuff = new StaminaData.BuffInstance(attrName, modifierValue, op, finalPenDuration, sourceItemId);
            applyOrUpdateBuff(player, cap, newBuff);
        }

        for (AbstractMap.SimpleEntry<String, Double> cure : data.specificCures) {
            String target = cure.getKey();
            float amount = cure.getValue().floatValue();

            if (target.equalsIgnoreCase("ALL")) {
                cap.fatiguePenalty = Math.max(0.0f, cap.fatiguePenalty - amount);
                cap.currentHungerPenalty = Math.max(0.0f, cap.currentHungerPenalty - amount);
                cap.poisonPenalty = Math.max(0.0f, cap.poisonPenalty - amount);
                if (cap.penaltyValues != null) {
                    for (int i = 0; i < cap.penaltyValues.length; i++) {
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
                    double conversionMult = getAttributeValue(player, StaminaAttributes.EXCESS_CONVERSION_MULTIPLIER, 1.0);
                    float conversionRate = StaminaConfig.COMMON.excessConversionRate.get().floatValue() * (float) conversionMult;
                    float bonusToAdd = excess * conversionRate;
                    if (bonusToAdd > 0) {
                        cap.bonusStamina += bonusToAdd;
                    }
                }
            }

            if (data.instantAmount > 0) {
                cap.staminaRegenDelay = 0;
                double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY, 1.0);
                cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
            }
        }

        if (data.isBonus) {
            cap.bonusStamina += (float) data.bonusAmount;
            double delayMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_DECAY_DELAY, 1.0);
            cap.bonusStaminaDecayTimer = (int) (StaminaConfig.COMMON.bonusStaminaDecayDelay.get() * delayMult);
        }

        double capacityMult = getAttributeValue(player, StaminaAttributes.BONUS_STAMINA_CAPACITY, 1.0);
        float maxBonus = cap.maxStamina * (float) capacityMult;
        if (cap.bonusStamina > maxBonus) {
            cap.bonusStamina = maxBonus;
        }

        if (data.isRegen) {
            String attrName = "peakstamina:stamina_regen";
            int op = 1;

            StaminaData.BuffInstance newBuff = new StaminaData.BuffInstance(attrName, data.regenAmount, op, data.durationTicks, sourceItemId);
            applyOrUpdateBuff(player, cap, newBuff);
        }

        if (!data.attributeBuffs.isEmpty()) {
            for (StaminaData.BuffInstance newAttrBuff : data.attributeBuffs) {
                StaminaData.BuffInstance buffCopy = new StaminaData.BuffInstance(
                        newAttrBuff.attributeName, newAttrBuff.amount, newAttrBuff.operation, newAttrBuff.durationTicks, sourceItemId
                );
                applyOrUpdateBuff(player, cap, buffCopy);
            }
        }

        sync((ServerPlayer) player, cap);
    }

    private static void applyBuffModifier(Player player, StaminaData.BuffInstance buff) {
        try {
            Holder<Attribute> attr = null;
            if (buff.attributeName.equals("peakstamina:stamina_regen") || buff.attributeName.equals("attribute.peakstamina.stamina_regen")) {
                attr = StaminaAttributes.STAMINA_REGEN;
            } else if (buff.attributeName.equals("peakstamina:penalty_gain_multiplier") || buff.attributeName.equals("attribute.peakstamina.penalty_gain_multiplier")) {
                attr = StaminaAttributes.PENALTY_GAIN_MULTIPLIER;
            } else {
                ResourceLocation loc = ResourceLocation.tryParse(buff.attributeName);
                if (loc != null) attr = BuiltInRegistries.ATTRIBUTE.getHolder(loc).orElse(null);
            }
            
            if (attr == null) return;

            AttributeInstance inst = player.getAttribute(attr);
            if (inst == null) return;

            boolean beneficial = isBeneficial(buff.attributeName, buff.amount);
            String idStr = "buff_" + (beneficial ? "pos_" : "neg_") + buff.operation + "_" + buff.attributeName.replace(":", "_").replace(".", "_");
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath(peakStaminaMod.MODID, idStr);
            
            if (inst.getModifier(id) == null) {
                AttributeModifier.Operation[] ops = AttributeModifier.Operation.values();
                AttributeModifier.Operation op = ops[Math.min(buff.operation, ops.length - 1)];
                inst.addTransientModifier(new AttributeModifier(id, buff.amount, op));
            }
        } catch (Exception ignored) {
        }
    }

    private static void removeBuffModifier(Player player, StaminaData.BuffInstance buff) {
        try {
            Holder<Attribute> attr = null;
            if (buff.attributeName.equals("peakstamina:stamina_regen") || buff.attributeName.equals("attribute.peakstamina.stamina_regen")) {
                attr = StaminaAttributes.STAMINA_REGEN;
            } else if (buff.attributeName.equals("peakstamina:penalty_gain_multiplier") || buff.attributeName.equals("attribute.peakstamina.penalty_gain_multiplier")) {
                attr = StaminaAttributes.PENALTY_GAIN_MULTIPLIER;
            } else {
                ResourceLocation loc = ResourceLocation.tryParse(buff.attributeName);
                if (loc != null) attr = BuiltInRegistries.ATTRIBUTE.getHolder(loc).orElse(null);
            }
            
            if (attr == null) return;

            AttributeInstance inst = player.getAttribute(attr);
            if (inst == null) return;

            boolean beneficial = isBeneficial(buff.attributeName, buff.amount);
            String idStr = "buff_" + (beneficial ? "pos_" : "neg_") + buff.operation + "_" + buff.attributeName.replace(":", "_").replace(".", "_");
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath(peakStaminaMod.MODID, idStr);
            inst.removeModifier(id);
        } catch (Exception ignored) {
        }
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

    private static void applyOrUpdateBuff(Player player, StaminaData cap, StaminaData.BuffInstance newBuff) {
        boolean newBeneficial = isBeneficial(newBuff.attributeName, newBuff.amount);
        double newStrength = getBeneficialStrength(newBuff.attributeName, newBuff.amount);

        StaminaData.BuffInstance existing = null;
        for (StaminaData.BuffInstance b : cap.activeBuffs) {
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

    public static float getConfiguredItemCost(Item item, String actionType) {
        if (ITEM_COST_CACHE.containsKey(item)) {
            return ITEM_COST_CACHE.get(item).getOrDefault(actionType, 0.0f);
        }
        for (Map.Entry<TagKey<Item>, Map<String, Float>> entry : TAG_COST_CACHE.entrySet()) {
            if (item.builtInRegistryHolder().is(entry.getKey())) {
                return entry.getValue().getOrDefault(actionType, 0.0f);
            }
        }
        return 0.0f;
    }

    public static float[] getShieldValues(Item item) {
        if (ITEM_COST_CACHE.containsKey(item)) {
            Map<String, Float> map = ITEM_COST_CACHE.get(item);
            return new float[]{map.getOrDefault("BLOCK_BASE", 0.0f), map.getOrDefault("BLOCK_MULT", 0.0f)};
        }
        for (Map.Entry<TagKey<Item>, Map<String, Float>> entry : TAG_COST_CACHE.entrySet()) {
            if (item.builtInRegistryHolder().is(entry.getKey())) {
                Map<String, Float> map = entry.getValue();
                return new float[]{map.getOrDefault("BLOCK_BASE", 0.0f), map.getOrDefault("BLOCK_MULT", 0.0f)};
            }
        }
        return new float[]{0f, 0f};
    }

    public static ConsumableData getConsumableData(ItemStack stack) {
        if (stack.isEmpty()) return null;
        net.minecraft.world.item.component.CustomData customData = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        CompoundTag tag = customData != null ? customData.copyTag() : null;

        for (ConsumableEntry entry : CONSUMABLE_CACHE) {
            if (stack.is(entry.item)) {
                if (entry.nbt == null) {
                    return entry.data;
                } else if (tag != null && net.minecraft.nbt.NbtUtils.compareNbt(entry.nbt, tag, true)) {
                    return entry.data;
                }
            }
        }
        return null;
    }

    public static int getCustomEnchantLevel(ItemStack stack, String enchantName) {
        net.minecraft.world.item.enchantment.ItemEnchantments enchants = stack.getOrDefault(net.minecraft.core.component.DataComponents.ENCHANTMENTS, net.minecraft.world.item.enchantment.ItemEnchantments.EMPTY);
        for (var entry : enchants.entrySet()) {
            if (entry.getKey().unwrapKey().isPresent() && entry.getKey().unwrapKey().get().location().toString().equals(enchantName)) {
                return entry.getIntValue();
            }
        }
        return 0;
    }

    public static float applyTirelessDiscount(ItemStack stack, float originalCost) {
        if (!StaminaConfig.COMMON.enableEnchants.get()) return originalCost;
        if (stack.isEmpty() || originalCost <= 0) return originalCost;
        
        int tirelessLevel = getCustomEnchantLevel(stack, "peakstamina:tireless");
        if (tirelessLevel > 0) {
            double discount = 0.0;
            if (tirelessLevel == 1) discount = StaminaConfig.COMMON.tirelessLvl1.get();
            else if (tirelessLevel == 2) discount = StaminaConfig.COMMON.tirelessLvl2.get();
            else discount = StaminaConfig.COMMON.tirelessLvl3.get();
            
            float multiplier = 1.0f - (float) discount;
            return originalCost * Math.max(0.0f, multiplier); 
        }
        return originalCost;
    }
}
