package com.peakstamina.handlers.core;

import java.util.ArrayList;
import java.util.List;

import com.peakstamina.config.ExperimentalConfig;
import com.peakstamina.config.StaminaConfig;
import com.peakstamina.config.StaminaLists;

import net.minecraftforge.common.ForgeConfigSpec;

public class ConfigMigrator {
    
    // Change this
    public static final String TARGET_VERSION = "2.2.2";

    private static boolean isPhysicalClient() {
        return net.minecraftforge.fml.loading.FMLEnvironment.dist == net.minecraftforge.api.distmarker.Dist.CLIENT;
    }

    public static boolean isOutdated() {
        boolean outdated = isVersionOutdated(StaminaConfig.COMMON.configVersion.get()) ||
                           isVersionOutdated(StaminaLists.LISTS.configVersion.get()) ||
                           isVersionOutdated(ExperimentalConfig.EXPERIMENTAL.configVersion.get());

        if (isPhysicalClient()) {
            if (isVersionOutdated(StaminaConfig.CLIENT.configVersion.get())) {
                outdated = true;
            }
        }

        if (!outdated) return false;

        // Only return true if they are missing items 
        return checkIfAnyNeedsMerge(); 
    }

    public static void checkAndSilentlyResolve() {
        boolean outdated = isVersionOutdated(StaminaConfig.COMMON.configVersion.get()) ||
                           isVersionOutdated(StaminaLists.LISTS.configVersion.get()) ||
                           isVersionOutdated(ExperimentalConfig.EXPERIMENTAL.configVersion.get());
        
        if (isPhysicalClient()) {
            if (isVersionOutdated(StaminaConfig.CLIENT.configVersion.get())) {
                outdated = true;
            }
        }
        
        if (!outdated) return;

        if (!checkIfAnyNeedsMerge()) {
            StaminaConfig.COMMON.configVersion.set(TARGET_VERSION);
            StaminaLists.LISTS.configVersion.set(TARGET_VERSION);
            ExperimentalConfig.EXPERIMENTAL.configVersion.set(TARGET_VERSION);
            
            StaminaConfig.COMMON_SPEC.save();
            StaminaLists.LISTS_SPEC.save();
            ExperimentalConfig.EXPERIMENTAL_SPEC.save();

            if (isPhysicalClient()) {
                StaminaConfig.CLIENT.configVersion.set(TARGET_VERSION);
                StaminaConfig.CLIENT_SPEC.save();
            }
        }
    }

    public static void performMigration() {
        if (isVersionOutdated(StaminaLists.LISTS.configVersion.get())) {
            migrateConfigList(StaminaLists.LISTS.itemCosts);
            migrateConfigList(StaminaLists.LISTS.itemCostTags);
            migrateConfigList(StaminaLists.LISTS.customExhaustionPenalties);
            migrateConfigList(StaminaLists.LISTS.customFullStaminaBuffs);
            migrateConfigList(StaminaLists.LISTS.infiniteStaminaEffects);
            migrateConfigList(StaminaLists.LISTS.universalPenalties);
            migrateConfigList(StaminaLists.LISTS.universalBuffs);
            migrateConfigList(StaminaLists.LISTS.consumableValues);
            migrateConfigList(StaminaLists.LISTS.customContainerPaths);
            migrateConfigList(StaminaLists.LISTS.customItemWeights);
            migrateConfigList(StaminaLists.LISTS.customTagWeights);
            migrateConfigList(StaminaLists.LISTS.nbtWeightPaths);
            migrateConfigList(StaminaLists.LISTS.parCoolActionCosts);
            migrateConfigList(StaminaLists.LISTS.wallJumpActionCosts);
            StaminaLists.LISTS.configVersion.set(TARGET_VERSION);
            StaminaLists.LISTS_SPEC.save();
        }

        if (isVersionOutdated(ExperimentalConfig.EXPERIMENTAL.configVersion.get())) {
            migrateConfigList(ExperimentalConfig.EXPERIMENTAL.exhaustionProfiles);
            migrateConfigList(ExperimentalConfig.EXPERIMENTAL.customMobStamina);
            migrateConfigList(ExperimentalConfig.EXPERIMENTAL.customActionHooks);
            ExperimentalConfig.EXPERIMENTAL.configVersion.set(TARGET_VERSION);
            ExperimentalConfig.EXPERIMENTAL_SPEC.save();
        }

        if (isVersionOutdated(StaminaConfig.COMMON.configVersion.get())) {
            StaminaConfig.COMMON.configVersion.set(TARGET_VERSION);
            StaminaConfig.COMMON_SPEC.save();
        }
        
        if (isPhysicalClient()) {
            if (isVersionOutdated(StaminaConfig.CLIENT.configVersion.get())) {
                StaminaConfig.CLIENT.configVersion.set(TARGET_VERSION);
                StaminaConfig.CLIENT_SPEC.save();
            }
        }
    }

    private static boolean isVersionOutdated(String currentStr) {
        if (currentStr == null || currentStr.isEmpty() || currentStr.equals("0.0.0")) return true;
        try {
            String[] currParts = currentStr.split("\\.");
            String[] targetParts = TARGET_VERSION.split("\\.");
            int length = Math.max(currParts.length, targetParts.length);
            for (int i = 0; i < length; i++) {
                int c = i < currParts.length ? Integer.parseInt(currParts[i].replaceAll("[^0-9]", "")) : 0;
                int t = i < targetParts.length ? Integer.parseInt(targetParts[i].replaceAll("[^0-9]", "")) : 0;
                if (c < t) return true;
                if (c > t) return false;
            }
            return false;
        } catch (Exception e) {
            return true; 
        }
    }

    private static boolean checkIfAnyNeedsMerge() {
        return checkIfNeedsMerge(StaminaLists.LISTS.itemCosts) ||
               checkIfNeedsMerge(StaminaLists.LISTS.itemCostTags) ||
               checkIfNeedsMerge(StaminaLists.LISTS.customExhaustionPenalties) ||
               checkIfNeedsMerge(StaminaLists.LISTS.customFullStaminaBuffs) ||
               checkIfNeedsMerge(StaminaLists.LISTS.infiniteStaminaEffects) ||
               checkIfNeedsMerge(StaminaLists.LISTS.universalPenalties) ||
               checkIfNeedsMerge(StaminaLists.LISTS.universalBuffs) ||
               checkIfNeedsMerge(StaminaLists.LISTS.consumableValues) ||
               checkIfNeedsMerge(StaminaLists.LISTS.customContainerPaths) ||
               checkIfNeedsMerge(StaminaLists.LISTS.customItemWeights) ||
               checkIfNeedsMerge(StaminaLists.LISTS.customTagWeights) ||
               checkIfNeedsMerge(StaminaLists.LISTS.nbtWeightPaths) ||
               checkIfNeedsMerge(StaminaLists.LISTS.parCoolActionCosts) ||
               checkIfNeedsMerge(StaminaLists.LISTS.wallJumpActionCosts) ||
               checkIfNeedsMerge(ExperimentalConfig.EXPERIMENTAL.exhaustionProfiles) ||
               checkIfNeedsMerge(ExperimentalConfig.EXPERIMENTAL.customMobStamina) ||
               checkIfNeedsMerge(ExperimentalConfig.EXPERIMENTAL.customActionHooks);
    }

    @SuppressWarnings("unchecked")
    private static boolean checkIfNeedsMerge(ForgeConfigSpec.ConfigValue<List<? extends String>> configValue) {
        List<String> current = new ArrayList<>((List<String>) configValue.get());
        List<String> defaults = (List<String>) configValue.getDefault();

        for (String def : defaults) {
            String defKey = def.contains(";") ? def.substring(0, def.indexOf(';')).trim() : def.trim();
            boolean exists = false;
            for (String cur : current) {
                String curKey = cur.contains(";") ? cur.substring(0, cur.indexOf(';')).trim() : cur.trim();
                if (curKey.equals(defKey)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) return true; 
        }
        return false;
    }

    @SuppressWarnings("unchecked")
    private static void migrateConfigList(ForgeConfigSpec.ConfigValue<List<? extends String>> configValue) {
        List<String> current = new ArrayList<>((List<String>) configValue.get());
        List<String> defaults = (List<String>) configValue.getDefault();
        boolean changed = false;

        for (String def : defaults) {
            String defKey = def.contains(";") ? def.substring(0, def.indexOf(';')).trim() : def.trim();
            boolean exists = false;
            
            for (String cur : current) {
                String curKey = cur.contains(";") ? cur.substring(0, cur.indexOf(';')).trim() : cur.trim();
                if (curKey.equals(defKey)) {
                    exists = true;
                    break;
                }
            }
            
            if (!exists) {
                current.add(def);
                changed = true;
            }
        }

        if (changed) {
            ((ForgeConfigSpec.ConfigValue<List<String>>) (Object) configValue).set(current);
        }
    }
}