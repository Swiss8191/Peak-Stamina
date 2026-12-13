package com.peakstamina.client.gui.config;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.ModConfigSpec;

public class UniversalConfigUI {

    public static String toKeySlug(String text) {
        if (text == null) return "";
        return text.toLowerCase(java.util.Locale.ROOT)
                   .replaceAll("§[0-9a-fk-or]", "")
                   .replaceAll("[^a-z0-9]+", "_")
                   .replaceAll("^_+|_+$", "");
    }

    public static String trOrFallback(String key, String fallback) {
        if (fallback == null) return "";
        if (net.minecraft.client.resources.language.I18n.exists(key)) {
            return net.minecraft.client.resources.language.I18n.get(key);
        }
        return fallback;
    }

    public static class Builder {
        private final Component title;
        private final Screen parent;
        private final Map<String, List<ConfigEntry>> categories = new LinkedHashMap<>();
        private final Map<String, List<SectionTarget>> sectionTargets = new HashMap<>();
        private final List<ModConfigSpec> specs = new ArrayList<>();
        
        private final Deque<BooleanEntry> activeDepEntries = new ArrayDeque<>();
        private final Deque<String> activeDepNames = new ArrayDeque<>();

        public Builder(Component title, Screen parent) {
            this.title = Component.translatable("peakstamina.config.title").getString().equals("peakstamina.config.title") ? title : Component.translatable("peakstamina.config.title");
            this.parent = parent;
        }

        public Builder withSpec(ModConfigSpec spec) {
            if (spec == null) throw new IllegalArgumentException("withSpec: spec must not be null");
            specs.add(spec);
            return this;
        }

        public Builder pushDependency(ModConfigSpec.ConfigValue<Boolean> parentConfig, String parentLabel) {
            for (List<ConfigEntry> catList : categories.values()) {
                for (int i = catList.size() - 1; i >= 0; i--) {
                    ConfigEntry entry = catList.get(i);
                    if (entry instanceof BooleanEntry be && be.rawLabel.equals(parentLabel)) {
                        this.activeDepEntries.push(be);
                        this.activeDepNames.push(be.label);
                        return this;
                    }
                }
            }
            return this;
        }

        public Builder popDependency() {
            if (!this.activeDepEntries.isEmpty()) {
                this.activeDepEntries.pop();
                this.activeDepNames.pop();
            }
            return this;
        }

        private List<ConfigEntry> getCat(String cat) {
            if (cat == null || cat.isBlank())
                throw new IllegalArgumentException("category name must not be null or blank");
            categories.putIfAbsent(cat, new ArrayList<>());
            return categories.get(cat);
        }

        private void requireArgs(String context, String category, String label, Object config) {
            List<String> missing = new ArrayList<>();
            if (category == null || category.isBlank()) missing.add("category");
            if (label    == null || label.isBlank())    missing.add("label");
            if (config   == null)                       missing.add("config");
            if (!missing.isEmpty())
                throw new IllegalArgumentException(
                    context + ": missing required argument(s): " + String.join(", ", missing)
                    + " [category=" + category + ", label=" + label + "]");
        }

        public Builder beginSection(String category, String sectionTitle, String description) {
            if (category     == null || category.isBlank())
                throw new IllegalArgumentException("beginSection: category must not be null or blank");
            if (sectionTitle == null || sectionTitle.isBlank())
                throw new IllegalArgumentException("beginSection: sectionTitle must not be null or blank (category=" + category + ")");
            List<ConfigEntry> catList = getCat(category);
            if (!catList.isEmpty()) catList.add(new SpacerEntry());
            
            String baseKey = "peakstamina.config.section." + toKeySlug(category) + "." + toKeySlug(sectionTitle);
            String localizedTitle = trOrFallback(baseKey, sectionTitle);
            String localizedDesc = (description != null && !description.isEmpty()) ? trOrFallback(baseKey + ".desc", description) : "";

            SectionHeaderEntry header = new SectionHeaderEntry(localizedTitle);
            catList.add(header);
            catList.add(new SectionDescEntry(localizedDesc));
            sectionTargets.putIfAbsent(category, new ArrayList<>());
            sectionTargets.get(category).add(new SectionTarget(localizedTitle, header));
            return this;
        }

        public Builder addBoolean(String category, String label, String comment, int restartReq, ModConfigSpec.ConfigValue<Boolean> config) {
            requireArgs("addBoolean", category, label, config);
            BooleanEntry entry = new BooleanEntry(category, label, comment, restartReq, config);
            if (!activeDepEntries.isEmpty()) entry.dependsOn(activeDepEntries.peek(), activeDepNames.peek());
            getCat(category).add(entry); return this;
        }

        public Builder addNumber(String category, String label, String comment, int restartReq, ModConfigSpec.ConfigValue<? extends Number> config) {
            requireArgs("addNumber", category, label, config);
            NumberEntry entry = new NumberEntry(category, label, comment, restartReq, config);
            if (!activeDepEntries.isEmpty()) entry.dependsOn(activeDepEntries.peek(), activeDepNames.peek());
            getCat(category).add(entry); return this;
        }

        public Builder addString(String category, String label, String comment, int restartReq, ModConfigSpec.ConfigValue<String> config) {
            requireArgs("addString", category, label, config);
            StringConfigEntry entry = new StringConfigEntry(category, label, comment, restartReq, config);
            if (!activeDepEntries.isEmpty()) entry.dependsOn(activeDepEntries.peek(), activeDepNames.peek());
            getCat(category).add(entry); return this;
        }

        public <T extends Enum<T>> Builder addEnum(String category, String label, String comment, int restartReq, ModConfigSpec.EnumValue<T> config, Class<T> enumClass) {
            requireArgs("addEnum", category, label, config);
            if (enumClass == null) throw new IllegalArgumentException("addEnum: enumClass must not be null (label=" + label + ")");
            EnumEntry<T> entry = new EnumEntry<>(category, label, comment, restartReq, config, enumClass);
            if (!activeDepEntries.isEmpty()) entry.dependsOn(activeDepEntries.peek(), activeDepNames.peek());
            getCat(category).add(entry); return this;
        }

        public Builder addStringList(String category, String label, String comment, int restartReq, ModConfigSpec.ConfigValue<List<? extends String>> config) {
            requireArgs("addStringList", category, label, config);
            ListEntry entry = new ListEntry(category, label, comment, restartReq, config);
            if (!activeDepEntries.isEmpty()) entry.dependsOn(activeDepEntries.peek(), activeDepNames.peek());
            getCat(category).add(entry); return this;
        }

        public Builder addCustomAction(String category, String label, String comment,
                                       int restartReq,
                                       Function<Screen, Screen> screenFactory) {
            CustomActionEntry entry = new CustomActionEntry(category, label, comment, restartReq, screenFactory);
            if (!activeDepEntries.isEmpty()) entry.dependsOn(activeDepEntries.peek(), activeDepNames.peek());
            categories.computeIfAbsent(category, k -> new ArrayList<>()).add(entry);
            return this;
        }

        public Screen build() {
            if (categories.isEmpty())
                throw new IllegalStateException("build(): no categories have been added -- call addBoolean/addNumber/etc. first");
            return new ConfigScreen(title, parent, categories, sectionTargets, specs);
        }
    }

    public static class SectionTarget {
        public final String title;
        public final ConfigEntry target;
        public SectionTarget(String title, ConfigEntry target) { this.title = title; this.target = target; }
    }

    public static class CustomActionEntry extends ConfigEntry {
        private final Button button;

        public CustomActionEntry(String category, String label, String comment, int restartReq,
                                 Function<Screen, Screen> screenFactory) {
            super(category, label, comment, restartReq);
            this.button = Button.builder(Component.literal("Open →"), b -> {
                Screen current = Minecraft.getInstance().screen;
                Minecraft.getInstance().setScreen(screenFactory.apply(current));
            }).bounds(0, 0, 80, 20).build();
        }

        @Override public void save() {}

        @Override
        public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h,
                           int mX, int mY, boolean hover, float pt) {
            this.button.active = !isDisabled();
            drawLabel(gfx, left, top, w, h);
            button.setX(left + w - 104);
            button.setY(top);
            button.render(gfx, mX, mY, pt);
        }

        @Override public List<? extends GuiEventListener>  children()   { return List.of(button); }
        @Override public List<? extends NarratableEntry>   narratables() { return List.of(button); }
    }

    public static class FlatButton extends Button {
        private boolean active;
        private final boolean isSection; 
        public FlatButton(int x, int y, int w, int h, Component msg, boolean isSection, OnPress onPress) {
            super(x, y, w, h, msg, onPress, DEFAULT_NARRATION);
            this.isSection = isSection;
        }
        public void setActive(boolean active) { this.active = active; }

        @Override public boolean isMouseOver(double mouseX, double mouseY) {
            Screen screen = Minecraft.getInstance().screen;
            if (screen != null && mouseY >= screen.height - 32) return false;
            
            return mouseX >= this.getX() && mouseX < this.getX() + this.width
                    && mouseY >= this.getY() && mouseY < this.getY() + this.height;
        }

        @Override public void renderWidget(GuiGraphics gfx, int mouseX, int mouseY, float pt) {
            Screen screen = Minecraft.getInstance().screen;
            if (screen != null && this.getY() + this.height > screen.height - 32) return; 

            boolean hovered = this.isHovered();
            if (active && !isSection) {
                gfx.fill(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height, 0x55222200);
                gfx.fill(this.getX(), this.getY(), this.getX() + 2, this.getY() + this.height, 0xFFFFAA00); 
            } else if (hovered) {
                gfx.fill(this.getX(), this.getY(), this.getX() + this.width, this.getY() + this.height, 0x22FFFFFF);
            }
            if (active && isSection) {
                gfx.fill(this.getX(), this.getY() + this.height / 2 - 2, this.getX() + 2, this.getY() + this.height / 2 + 2, 0xFFFFAA00);
            }
            int textColor = active ? 0xFFFFAA : (hovered ? 0xFFFFFF : (isSection ? 0x888888 : 0xAAAAAA));
            int textX = this.getX() + (isSection ? 8 : 6); 
            net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
            int maxTextW = this.width - (isSection ? 12 : 10);
            String label = font.plainSubstrByWidth(this.getMessage().getString(), maxTextW);
            gfx.drawString(font, label, textX, this.getY() + (this.height - 8) / 2, textColor, false);
        }
    }

    public static class ConfigScreen extends Screen {
        private static final int SIDEBAR_PAD = 4;   
        private int sidebarW = 145; 
        private int contentX = sidebarW + 6; 

        private final Screen parent;
        private final Map<String, List<ConfigEntry>> categories;
        private final Map<String, List<SectionTarget>> sectionTargets;
        private final List<ModConfigSpec> specs;
        private final Map<String, Double> scrollPositions = new HashMap<>();
        private String currentCategory;
        private ConfigList listWidget;

        private EditBox searchBox;
        private String searchQuery = "";

        private String activeSectionTitle = "";
        private final Map<String, FlatButton> sectionButtons = new LinkedHashMap<>();

        public ConfigScreen(Component title, Screen parent, Map<String, List<ConfigEntry>> categories, Map<String, List<SectionTarget>> sectionTargets, List<ModConfigSpec> specs) {
            super(title);
            this.parent = parent;
            this.categories = categories;
            this.sectionTargets = sectionTargets;
            this.specs = specs;
            if (!categories.isEmpty()) this.currentCategory = categories.keySet().iterator().next();
        }

        @Override public void tick() {
            super.tick();
            if (this.listWidget != null && this.currentCategory != null && searchQuery.isEmpty()) {
                double scroll = this.listWidget.getScrollAmount();
                scrollPositions.put(currentCategory, scroll);

                if (sectionTargets.containsKey(currentCategory)) {
                    List<ConfigEntry> entries = categories.get(currentCategory);
                    String latest = "";
                    
                    double maxScroll = this.listWidget.getMaxScroll();
                    boolean atBottom = maxScroll > 0 && scroll >= maxScroll - 1.0;

                    if (atBottom) {
                        List<SectionTarget> targets = sectionTargets.get(currentCategory);
                        if (!targets.isEmpty()) latest = targets.get(targets.size() - 1).title;
                    } else {
                        for (int i = 0; i < entries.size(); i++) {
                            ConfigEntry e = entries.get(i);
                            if (e instanceof SectionHeaderEntry) {
                                double entryTop = i * (double) this.listWidget.getItemHeight();
                                if (entryTop <= scroll + 2) latest = e.label;
                            }
                        }
                    }
                    
                    if (!latest.equals(activeSectionTitle)) {
                        activeSectionTitle = latest;
                        for (Map.Entry<String, FlatButton> e : sectionButtons.entrySet()) {
                            e.getValue().setActive(e.getKey().equals(activeSectionTitle));
                        }
                    }
                }
            }
        }

        @Override protected void init() {
            this.clearWidgets();
            this.sectionButtons.clear();

            int rawSidebar = (int) (this.width * 0.32);
            this.sidebarW = Math.max(90, Math.min(145, rawSidebar));
            if (this.width - this.sidebarW - 6 < 80) {
                this.sidebarW = Math.max(60, this.width - 86);
            }
            this.contentX = this.sidebarW + 6;

            int contentW = this.width - contentX;
            searchBox = new EditBox(this.font, contentX + 4, 14, contentW - 8, 16, Component.literal(trOrFallback("peakstamina.config.ui.search", "Search...")));
            searchBox.setMaxLength(64);
            searchBox.setHint(Component.literal(trOrFallback("peakstamina.config.ui.search_hint", "Search settings...")));
            searchBox.setValue(searchQuery);
            searchBox.setResponder(text -> {
                searchQuery = text.trim();
                rebuildList();
            });
            this.addRenderableWidget(searchBox);

            int sideStartY = 36;
            int footerReserved = 58;
            int availableH = this.height - sideStartY - footerReserved;

            int neededH = categories.size() * 26;
            List<SectionTarget> currentSections = sectionTargets.get(this.currentCategory);
            if (currentSections != null && !currentSections.isEmpty()) {
                neededH += currentSections.size() * 15 + 4;
            }

            float sidebarScale = 1.0f;
            if (neededH > availableH && availableH > 0) {
                sidebarScale = Math.max(0.5f, (float) availableH / neededH);
            }

            int catStep = Math.max(11, Math.round(26 * sidebarScale));
            int catH    = Math.max(9,  Math.round(18 * sidebarScale));
            int secStep = Math.max(8,  Math.round(15 * sidebarScale));
            int secH    = Math.max(7,  Math.round(14 * sidebarScale));
            int secGap  = Math.round(4 * sidebarScale);

            int sideY = sideStartY; 
            for (String cat : categories.keySet()) {
                final String catCapture = cat;
                String catTranslated = trOrFallback("peakstamina.config.category." + toKeySlug(cat), cat);
                FlatButton catBtn = new FlatButton(
                        SIDEBAR_PAD, sideY, sidebarW - SIDEBAR_PAD * 2, catH,
                        Component.literal(catTranslated), false,
                        b -> { this.currentCategory = catCapture; this.searchQuery = ""; this.searchBox.setValue(""); this.activeSectionTitle = ""; this.init(); });
                catBtn.setActive(cat.equals(this.currentCategory));
                this.addRenderableWidget(catBtn);
                sideY += catStep; com.peakstamina.handlers.core.ConfigMigrator.checkAndSilentlyResolve();
            String migrateBase = trOrFallback("peakstamina.config.ui.migrate", "Migrate Configs");
            Component migrateLabel = com.peakstamina.handlers.core.ConfigMigrator.isOutdated() ? 
                Component.literal("§c[!]§r " + migrateBase) : Component.literal(migrateBase);
            this.addRenderableWidget(Button.builder(migrateLabel, b -> {
                com.peakstamina.handlers.core.ConfigMigrator.performMigration();
                if (this.minecraft.player != null) {
                    this.minecraft.player.sendSystemMessage(Component.literal(trOrFallback("peakstamina.config.ui.migrate_success", "§a[Peak Stamina] Configs successfully migrated and merged with the latest defaults.")));
                }
                this.onClose();
            }).bounds(SIDEBAR_PAD, this.height - 50, sidebarW - SIDEBAR_PAD * 2, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal(trOrFallback("peakstamina.config.ui.custom_icons", "✎ Custom Icons")), b -> {
                Minecraft.getInstance().setScreen(new com.peakstamina.client.gui.CustomIconManagerScreen(this));
            }).bounds(SIDEBAR_PAD, this.height - 26, sidebarW - SIDEBAR_PAD * 2, 20).build());

            int saveCloseW = Math.min(120, contentW - 8);
            int saveCloseX = contentX + (contentW - saveCloseW) / 2;
            this.addRenderableWidget(Button.builder(Component.literal(trOrFallback("peakstamina.config.ui.save_close", "Save & Close")), b -> this.onClose())
                    .bounds(saveCloseX, this.height - 22, saveCloseW, 16).build());

                if (cat.equals(this.currentCategory) && sectionTargets.containsKey(cat)) {
                    for (SectionTarget target : sectionTargets.get(cat)) {
                        final String secTitle = target.title;
                        FlatButton secBtn = new FlatButton(
                                SIDEBAR_PAD + 6, sideY, sidebarW - SIDEBAR_PAD * 2 - 6, secH,
                                Component.literal(target.title), true,
                                b -> {
                                    if (listWidget == null) return;
                                    int idx = this.listWidget.children().indexOf(target.target);
                                    if (idx >= 0) this.listWidget.setScrollAmount(idx * this.listWidget.getItemHeight());
                                });
                        secBtn.setActive(secTitle.equals(activeSectionTitle));
                        this.addRenderableWidget(secBtn);
                        sectionButtons.put(secTitle, secBtn);
                        sideY += secStep;
                    }
                    sideY += secGap; 
                }
            }

            this.listWidget = new ConfigList(this.minecraft, contentW, this.height - 62, 34, 24);
            this.listWidget.setX(contentX);
            this.addWidget(this.listWidget);
            rebuildList();

            com.peakstamina.handlers.core.ConfigMigrator.checkAndSilentlyResolve();
            String migrateBase = trOrFallback("peakstamina.config.ui.migrate", "Migrate Configs");
            Component migrateLabel = com.peakstamina.handlers.core.ConfigMigrator.isOutdated() ? 
                Component.literal("§c[!]§r " + migrateBase) : Component.literal(migrateBase);
            this.addRenderableWidget(Button.builder(migrateLabel, b -> {
                com.peakstamina.handlers.core.ConfigMigrator.performMigration();
                if (this.minecraft.player != null) {
                    this.minecraft.player.sendSystemMessage(Component.literal(trOrFallback("peakstamina.config.ui.migrate_success", "§a[Peak Stamina] Configs successfully migrated and merged with the latest defaults.")));
                }
                this.onClose();
            }).bounds(SIDEBAR_PAD, this.height - 50, sidebarW - SIDEBAR_PAD * 2, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal(trOrFallback("peakstamina.config.ui.custom_icons", "✎ Custom Icons")), b -> {
                Minecraft.getInstance().setScreen(new com.peakstamina.client.gui.CustomIconManagerScreen(this));
            }).bounds(SIDEBAR_PAD, this.height - 26, sidebarW - SIDEBAR_PAD * 2, 20).build());

            int saveCloseW = Math.min(120, contentW - 8);
            int saveCloseX = contentX + (contentW - saveCloseW) / 2;
            this.addRenderableWidget(Button.builder(Component.literal(trOrFallback("peakstamina.config.ui.save_close", "Save & Close")), b -> this.onClose())
                    .bounds(saveCloseX, this.height - 22, saveCloseW, 16).build());
        }

        private void rebuildList() {
            this.listWidget.children().clear();
            if (!searchQuery.isEmpty()) {
                String q = searchQuery.toLowerCase(java.util.Locale.ROOT);
                for (List<ConfigEntry> entries : categories.values()) {
                    for (ConfigEntry entry : entries) {
                        if (entry instanceof SectionHeaderEntry || entry instanceof SectionDescEntry
                                || entry instanceof SpacerEntry) continue;
                        boolean labelMatch = entry.label.toLowerCase(java.util.Locale.ROOT).contains(q);
                        boolean commentMatch = entry.tooltipLines.stream()
                                .anyMatch(c -> c.getString().toLowerCase(java.util.Locale.ROOT).contains(q));
                        if (labelMatch || commentMatch) this.listWidget.addEntry(entry);
                    }
                }
                this.listWidget.setScrollAmount(0); 
            } else if (currentCategory != null && categories.containsKey(currentCategory)) {
                for (ConfigEntry entry : categories.get(currentCategory)) this.listWidget.addEntry(entry);
                this.listWidget.setScrollAmount(scrollPositions.getOrDefault(currentCategory, 0.0));
            }
        }

        @Override
        public void renderBackground(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
            super.renderBackground(gfx, mouseX, mouseY, partialTick);
            gfx.fill(0, 0, this.width, this.height, 0xFF181818); 
            gfx.fill(contentX, 34, this.width, this.height - 28, 0xFF0A0A0A);
            gfx.fill(0, 0, sidebarW, this.height, 0xFF111111);
            gfx.fill(sidebarW, 0, contentX, this.height, 0xFF282828);
        }

        @Override public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
            super.render(gfx, mouseX, mouseY, partialTick);

            this.listWidget.render(gfx, mouseX, mouseY, partialTick);

            gfx.fillGradient(contentX, 34, this.width, 34 + 6, 0xFF000000, 0x00000000);
            gfx.fillGradient(contentX, this.height - 28 - 6, this.width, this.height - 28, 0x00000000, 0xFF000000);

            gfx.fill(SIDEBAR_PAD, this.height - 32, sidebarW - SIDEBAR_PAD, this.height - 31, 0x55FFFFFF);

            gfx.drawString(this.font, this.title, SIDEBAR_PAD + 2, 4, 0xFFFFAA00, false);
            gfx.drawString(this.font, "Config v" + com.peakstamina.config.StaminaConfig.COMMON.configVersion.get(), SIDEBAR_PAD + 2, 16, 0x888888, false);

            if (!searchQuery.isEmpty() && this.listWidget.children().isEmpty()) {
                gfx.drawCenteredString(this.font, "No settings match \"" + searchQuery + "\"",
                        (this.width + sidebarW) / 2, this.height / 2, 0x888888);
            }
            ConfigEntry hovered = this.listWidget.getHoveredEntry(mouseX, mouseY);
            if (hovered != null) {
                int left = this.listWidget.getRowLeft();
                int textW = this.font.width(hovered.restartReq > 0 ? "[!] " + hovered.label : hovered.label);
                if (mouseX >= left && mouseX <= left + textW + 8) {
                    List<Component> tooltip = hovered.getTooltipLines();
                    if (!tooltip.isEmpty()) {
                        gfx.renderComponentTooltip(this.font, tooltip, mouseX, mouseY);
                    }
                }
            }
        }

        @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if ((keyCode == GLFW.GLFW_KEY_F) && (modifiers & GLFW.GLFW_MOD_CONTROL) != 0) {
                this.setFocused(searchBox);
                searchBox.setFocused(true);
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override public void onClose() {
            for (List<ConfigEntry> list : categories.values()) for (ConfigEntry entry : list) entry.save();
            for (ModConfigSpec spec : specs) spec.save();
            this.minecraft.setScreen(parent);
        }
    }

    public static class ConfigList extends ContainerObjectSelectionList<ConfigEntry> {
        private final int itemHeight;
        public ConfigList(Minecraft mc, int w, int h, int y, int ih) {
            super(mc, w, h, y, ih);
            this.itemHeight = ih;
        }
        public int getItemHeight() { return this.itemHeight; }
        @Override public int addEntry(ConfigEntry entry) { return super.addEntry(entry); }
        @Override public int getRowWidth() { return this.width - 30; }
        @Override protected int getScrollbarPosition() { return this.getX() + this.width - 8; }
        @Override public int getRowLeft() { return this.getX() + 4; }
        
        public ConfigEntry getHoveredEntry(double mouseX, double mouseY) {
            if (mouseX >= this.getRowLeft() && mouseX <= this.getRowLeft() + this.getRowWidth()
                    && mouseY >= this.getRectangle().top() && mouseY <= this.getRectangle().bottom()) {
                int index = (int) ((mouseY - this.getRectangle().top() + this.getScrollAmount()) - 4) / this.itemHeight;
                if (index >= 0 && index < this.children().size()) return this.children().get(index);
            }
            return null;
        }
    }

    public static abstract class ConfigEntry extends ContainerObjectSelectionList.Entry<ConfigEntry> {
        public final String rawLabel;
        public final String label;
        public final int restartReq;
        protected final String rawComment;
        protected final List<Component> tooltipLines = new ArrayList<>();
        
        protected BooleanEntry dependencyEntry;
        protected String dependencyName;

        public ConfigEntry(String label, String comment, int restartReq) {
            this(null, label, comment, restartReq);
        }

        public ConfigEntry(String category, String label, String comment, int restartReq) {
            this.rawLabel = label;
            String baseKey = (category != null && !category.isEmpty())
                    ? "peakstamina.config.option." + toKeySlug(category) + "." + toKeySlug(label)
                    : null;
            this.label = (baseKey != null) ? trOrFallback(baseKey, label) : label;
            this.restartReq = restartReq;
            this.rawComment = comment; 
            if (restartReq == 1) tooltipLines.add(Component.literal(trOrFallback("peakstamina.config.ui.rejoin_warning", "§e[!] Requires World Rejoin to apply changes")));
            else if (restartReq == 2) tooltipLines.add(Component.literal(trOrFallback("peakstamina.config.ui.restart_warning", "§c[!] Requires Server Restart to apply changes")));
            
            String localizedTooltip = (baseKey != null && net.minecraft.client.resources.language.I18n.exists(baseKey + ".tooltip"))
                    ? net.minecraft.client.resources.language.I18n.get(baseKey + ".tooltip")
                    : comment;

            if (localizedTooltip != null && !localizedTooltip.isEmpty()) {
                for (String line : localizedTooltip.split("\n")) {
                    String trimmed = line.trim();
                    
                    if (trimmed.startsWith("Format:") || trimmed.startsWith("Example") || trimmed.startsWith("|")) {
                        break; 
                    }
                    
                    if (!trimmed.startsWith("@SUGGEST") && !trimmed.isEmpty()) {
                        tooltipLines.add(Component.literal("§7" + trimmed));
                    }
                }
            }
        }

        public ConfigEntry dependsOn(BooleanEntry entry, String name) {
            this.dependencyEntry = entry;
            this.dependencyName = name;
            return this;
        }
        
        public String getDisabledReason() {
            if (dependencyEntry == null) return null;
            if (!dependencyEntry.getCurrentValue()) return dependencyName;
            return dependencyEntry.getDisabledReason();
        }

        public boolean isDisabled() {
            return getDisabledReason() != null;
        }

        public abstract void save();
        
        public List<Component> getTooltipLines() { 
            String reason = getDisabledReason();
            if (reason != null) {
                String msg = net.minecraft.client.resources.language.I18n.exists("peakstamina.config.ui.requires_enabled")
                        ? net.minecraft.client.resources.language.I18n.get("peakstamina.config.ui.requires_enabled", reason)
                        : "§cRequires '" + reason + "' to be enabled.";
                return List.of(Component.literal(msg));
            }
            return tooltipLines; 
        }

        protected void drawLabel(GuiGraphics gfx, int left, int top, int w, int h) {
            net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
            int color = isDisabled() ? 0x666666 : 0xFFFFFF;
            String prefix = "";
            if (!isDisabled()) {
                if (restartReq == 1) prefix = "§e[!] §r";
                else if (restartReq == 2) prefix = "§c[!] §r";
            } else {
                if (restartReq > 0) prefix = "[!] ";
            }
            String displayLabel = prefix + label;
            gfx.drawString(font, displayLabel, left, top + 6, color, false);
        }
    }

    public static class SectionHeaderEntry extends ConfigEntry {
        public SectionHeaderEntry(String title) { super(title, null, 0); }
        
        @Override public void save() {}
        
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
            int maxW = Math.max(20, w - 8);
            String text = "§6§l" + label;
            int textW = font.width(text);
            
            gfx.pose().pushPose();
            float scale = textW > maxW ? (float) maxW / textW : 1.0f;
            gfx.pose().translate(left + w / 2.0f, top + 4, 0);
            gfx.pose().scale(scale, scale, 1.0f);
            gfx.drawCenteredString(font, text, 0, 0, 0xFFFFFF);
            gfx.pose().popPose();
        }
        
        @Override public List<? extends GuiEventListener> children() { return Collections.emptyList(); }
        @Override public List<? extends NarratableEntry> narratables() { return Collections.emptyList(); }
    }

    public static class SectionDescEntry extends ConfigEntry {
        public SectionDescEntry(String text) { super(text, null, 0); }
        
        @Override public void save() {}
        
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            if (!label.isEmpty()) {
                net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
                int maxW = Math.max(20, w - 8);
                int textW = font.width(label);
                
                gfx.pose().pushPose();
                float scale = textW > maxW ? (float) maxW / textW : 1.0f;
                gfx.pose().translate(left + w / 2.0f, top - 4, 0);
                gfx.pose().scale(scale, scale, 1.0f);
                gfx.drawCenteredString(font, label, 0, 0, 0xAAAAAA);
                gfx.pose().popPose();
            }
            gfx.fill(left + 20, top + 8, left + w - 20, top + 9, 0x55FFFFFF);
        }
        
        @Override public List<? extends GuiEventListener> children() { return Collections.emptyList(); }
        @Override public List<? extends NarratableEntry> narratables() { return Collections.emptyList(); }
    }

    public static class SpacerEntry extends ConfigEntry {
        public SpacerEntry() { super("", null, 0); }
        
        @Override public void save() {}
        
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
        }
        
        @Override public List<? extends GuiEventListener> children() { return Collections.emptyList(); }
        @Override public List<? extends NarratableEntry> narratables() { return Collections.emptyList(); }
    }

    public static class ResetButton extends Button {
        private static final ResourceLocation TEX = ResourceLocation.fromNamespaceAndPath("peakstamina", "textures/gui/config/reset_to_default.png");
        
        public ResetButton(int x, int y, OnPress onPress) {
            super(x, y, 20, 20, Component.empty(), onPress, DEFAULT_NARRATION);
            this.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Component.literal("Reset to Default")));
        }

        @Override
        public void renderWidget(GuiGraphics gfx, int mouseX, int mouseY, float pt) {
            super.renderWidget(gfx, mouseX, mouseY, pt);
            com.mojang.blaze3d.systems.RenderSystem.enableBlend();
            gfx.blit(TEX, this.getX() + 2, this.getY() + 2, 0, 0, 16, 16, 16, 16);
            com.mojang.blaze3d.systems.RenderSystem.disableBlend();
        }
    }

    public static class BooleanEntry extends ConfigEntry {
        private final ModConfigSpec.ConfigValue<Boolean> config;
        private boolean currentValue;
        private final Button button;
        private final ResetButton resetBtn;

        public BooleanEntry(String category, String label, String comment, int restartReq, ModConfigSpec.ConfigValue<Boolean> config) {
            super(category, label, comment, restartReq);
            this.config = config; 
            this.currentValue = config.get();
            this.button = Button.builder(Component.literal(this.currentValue ? "§aTrue" : "§cFalse"), b -> {
                this.currentValue = !this.currentValue; 
                b.setMessage(Component.literal(this.currentValue ? "§aTrue" : "§cFalse"));
            }).bounds(0, 0, 80, 20).build();
            this.resetBtn = new ResetButton(0, 0, b -> {
                this.currentValue = this.config.getDefault();
                this.button.setMessage(Component.literal(this.currentValue ? "§aTrue" : "§cFalse"));
            });
        }

        public boolean getCurrentValue() { return this.currentValue; }
        
        @Override public void save() { config.set(this.currentValue); }
        
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            this.button.active = !isDisabled();
            this.resetBtn.active = !isDisabled();
            this.drawLabel(gfx, left, top, w, h); 
            this.button.setX(left + w - 104); 
            this.button.setY(top); 
            this.button.render(gfx, mX, mY, pt);
            this.resetBtn.setX(left + w - 20);
            this.resetBtn.setY(top);
            this.resetBtn.render(gfx, mX, mY, pt);
        }
        
        @Override public List<? extends GuiEventListener> children() { return List.of(button, resetBtn); }
        @Override public List<? extends NarratableEntry> narratables() { return List.of(button, resetBtn); }
    }

    public static class NumberEntry extends ConfigEntry {
        private final ModConfigSpec.ConfigValue<?> config;
        private final EditBox editBox;
        private final ResetButton resetBtn;

        public NumberEntry(String category, String label, String comment, int restartReq, ModConfigSpec.ConfigValue<?> config) {
            super(category, label, comment, restartReq);
            this.config = config; 
            this.editBox = new EditBox(Minecraft.getInstance().font, 0, 0, 80, 20, Component.empty());
            this.editBox.setMaxLength(32); 
            this.editBox.setValue(String.valueOf(config.get()));
            this.resetBtn = new ResetButton(0, 0, b -> {
                this.editBox.setValue(String.valueOf(this.config.getDefault()));
            });
        }

        @Override @SuppressWarnings("unchecked") public void save() {
            try {
                String val = editBox.getValue().trim();
                if (config.get() instanceof Double || config.getDefault() instanceof Double) ((ModConfigSpec.ConfigValue<Double>) config).set(Double.parseDouble(val));
                else if (config.get() instanceof Integer || config.getDefault() instanceof Integer) ((ModConfigSpec.ConfigValue<Integer>) config).set(Integer.parseInt(val));
            } catch (NumberFormatException ignored) {}
        }
        
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            this.editBox.setEditable(!isDisabled());
            this.resetBtn.active = !isDisabled();
            this.drawLabel(gfx, left, top, w, h); 
            this.editBox.setX(left + w - 104); 
            this.editBox.setY(top); 
            this.editBox.render(gfx, mX, mY, pt);
            this.resetBtn.setX(left + w - 20);
            this.resetBtn.setY(top);
            this.resetBtn.render(gfx, mX, mY, pt);
        }
        
        @Override public List<? extends GuiEventListener> children() { return List.of(editBox, resetBtn); }
        @Override public List<? extends NarratableEntry> narratables() { return List.of(editBox, resetBtn); }
    }

    public static class StringConfigEntry extends ConfigEntry {
        private final ModConfigSpec.ConfigValue<String> config;
        private final EditBox editBox;
        private final ResetButton resetBtn;

        public StringConfigEntry(String category, String label, String comment, int restartReq, ModConfigSpec.ConfigValue<String> config) {
            super(category, label, comment, restartReq);
            this.config = config; 
            this.editBox = new EditBox(Minecraft.getInstance().font, 0, 0, 130, 20, Component.empty());
            this.editBox.setMaxLength(128); 
            this.editBox.setValue(config.get() != null ? config.get() : "");
            this.resetBtn = new ResetButton(0, 0, b -> {
                this.editBox.setValue(this.config.getDefault() != null ? this.config.getDefault() : "");
            });
        }

        @Override public void save() { config.set(this.editBox.getValue()); }
        
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            this.editBox.setEditable(!isDisabled());
            this.resetBtn.active = !isDisabled();
            this.drawLabel(gfx, left, top, w, h); 
            this.editBox.setX(left + w - 154); 
            this.editBox.setY(top); 
            this.editBox.render(gfx, mX, mY, pt);
            this.resetBtn.setX(left + w - 20);
            this.resetBtn.setY(top);
            this.resetBtn.render(gfx, mX, mY, pt);
        }
        
        @Override public List<? extends GuiEventListener> children() { return List.of(editBox, resetBtn); }
        @Override public List<? extends NarratableEntry> narratables() { return List.of(editBox, resetBtn); }
    }

    public static class EnumEntry<T extends Enum<T>> extends ConfigEntry {
        private final ModConfigSpec.EnumValue<T> config;
        private T currentValue;
        private final Button button;
        private final ResetButton resetBtn;

        public EnumEntry(String category, String label, String comment, int restartReq, ModConfigSpec.EnumValue<T> config, Class<T> enumClass) {
            super(category, label, comment, restartReq);
            this.config = config; 
            this.currentValue = config.get();
            T[] constants = enumClass.getEnumConstants();
            this.button = Button.builder(Component.literal(this.currentValue.name()), b -> {
                int nextIdx = (this.currentValue.ordinal() + 1) % constants.length;
                this.currentValue = constants[nextIdx]; 
                b.setMessage(Component.literal(this.currentValue.name()));
            }).bounds(0, 0, 80, 20).build();
            this.resetBtn = new ResetButton(0, 0, b -> {
                this.currentValue = (T) this.config.getDefault();
                this.button.setMessage(Component.literal(this.currentValue.name()));
            });
        }

        @Override public void save() { config.set(this.currentValue); }
        
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            this.button.active = !isDisabled();
            this.resetBtn.active = !isDisabled();
            this.drawLabel(gfx, left, top, w, h); 
            this.button.setX(left + w - 104); 
            this.button.setY(top); 
            this.button.render(gfx, mX, mY, pt);
            this.resetBtn.setX(left + w - 20);
            this.resetBtn.setY(top);
            this.resetBtn.render(gfx, mX, mY, pt);
        }
        
        @Override public List<? extends GuiEventListener> children() { return List.of(button, resetBtn); }
        @Override public List<? extends NarratableEntry> narratables() { return List.of(button, resetBtn); }
    }

    public static class ListEntry extends ConfigEntry {
        private final ModConfigSpec.ConfigValue<List<? extends String>> config;
        private final Button button;
        private final ResetButton resetBtn;

        public ListEntry(String category, String label, String comment, int restartReq, ModConfigSpec.ConfigValue<List<? extends String>> config) {
            super(category, label, comment, restartReq);
            this.config = config;
            this.button = Button.builder(Component.literal("Edit List..."), b -> {
                Minecraft.getInstance().setScreen(new SubListScreen(label, config, comment, Minecraft.getInstance().screen));
            }).bounds(0, 0, 80, 20).build();
            this.resetBtn = new ResetButton(0, 0, b -> {
                @SuppressWarnings("unchecked")
                ModConfigSpec.ConfigValue<List<String>> listConfig = (ModConfigSpec.ConfigValue<List<String>>) (Object) this.config;
                @SuppressWarnings("unchecked")
                List<String> defaultVal = (List<String>) this.config.getDefault();
                listConfig.set(defaultVal);
            });
        }

        @Override public void save() { }
        
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            this.button.active = !isDisabled();
            this.resetBtn.active = !isDisabled();
            this.drawLabel(gfx, left, top, w, h); 
            this.button.setX(left + w - 104); 
            this.button.setY(top); 
            this.button.render(gfx, mX, mY, pt);
            this.resetBtn.setX(left + w - 20);
            this.resetBtn.setY(top);
            this.resetBtn.render(gfx, mX, mY, pt);
        }
        
        @Override public List<? extends GuiEventListener> children() { return List.of(button, resetBtn); }
        @Override public List<? extends NarratableEntry> narratables() { return List.of(button, resetBtn); }
    }

    public static class SubListScreen extends Screen {
        private final ModConfigSpec.ConfigValue<List<? extends String>> config;
        private final Screen parent;
        public final String formatGuideText;
        public final SchemaInfo schema;
        private SubListWidget listWidget;

        public SubListScreen(String title, ModConfigSpec.ConfigValue<List<? extends String>> config, String formatGuideText, Screen parent) {
            super(Component.literal(title));
            this.config = config;
            this.formatGuideText = formatGuideText;
            this.schema = SchemaInfo.parse(formatGuideText);
            this.parent = parent;
        }

        @Override protected void init() {
            this.clearWidgets();
            this.listWidget = new SubListWidget(this.minecraft, this.width, this.height - 80, 45, 25);
            for (String s : config.get()) this.listWidget.addEntry(new StringEntry(s, this.listWidget, this));
            this.addWidget(this.listWidget);

            this.addRenderableWidget(Button.builder(Component.literal("Add New Row"), b -> {
                Minecraft.getInstance().setScreen(new EntryEditScreen(this, "", this.schema, this.formatGuideText, val -> {
                    this.listWidget.addEntry(new StringEntry(val, this.listWidget, this));
                    this.listWidget.setScrollAmount(this.listWidget.getMaxScroll());
                    this.saveListToConfig();
                }));
            }).bounds(this.width / 2 - 155, this.height - 28, 150, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal("Save & Back"), b -> {
                saveListToConfig();
                this.onClose();
            }).bounds(this.width / 2 + 5, this.height - 28, 150, 20).build());
        }

        public void saveListToConfig() {
            List<String> newValues = new ArrayList<>();
            for (StringEntry entry : this.listWidget.children()) {
                if (!entry.getValue().trim().isEmpty()) newValues.add(entry.getValue());
            }
            ((ModConfigSpec.ConfigValue<List<String>>) (Object) config).set(newValues);
        }

        @Override
        public void renderBackground(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
            super.renderBackground(gfx, mouseX, mouseY, partialTick);
            gfx.fill(0, 0, this.width, this.height, 0xFF181818); 
            gfx.fill(0, 45, this.width, this.height - 35, 0xFF0A0A0A);
        }

        @Override public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
            super.render(gfx, mouseX, mouseY, partialTick);
            
            this.listWidget.render(gfx, mouseX, mouseY, partialTick);
            
            gfx.fillGradient(0, 45, this.width, 45 + 6, 0xFF000000, 0x00000000);
            gfx.fillGradient(0, this.height - 35 - 6, this.width, this.height - 35, 0x00000000, 0xFF000000);

            gfx.drawCenteredString(this.font, this.title, this.width / 2, 20, 0xFFFFFF);
        }

        @Override public void onClose() { this.minecraft.setScreen(parent); }
    }

    public static class SubListWidget extends ContainerObjectSelectionList<StringEntry> {
        private final int itemHeight;
        public SubListWidget(Minecraft mc, int w, int h, int y, int ih) { super(mc, w, h, y, ih); this.itemHeight = ih; }
        public int getItemHeight() { return this.itemHeight; }
        @Override public int addEntry(StringEntry entry) { return super.addEntry(entry); }
        @Override public boolean removeEntry(StringEntry entry) { 
            boolean rem = super.removeEntry(entry); 
            if(this.minecraft.screen instanceof SubListScreen screen) screen.saveListToConfig();
            return rem; 
        }
        @Override public int getRowWidth() { return this.width - 80; }
        @Override protected int getScrollbarPosition() { return this.width - 20; }
        @Override public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
            this.setScrollAmount(this.getScrollAmount() - scrollY * this.itemHeight * 3.0); return true;
        }
    }

    public static class StringEntry extends ContainerObjectSelectionList.Entry<StringEntry> {
        private final EditBox editBox;
        private final Button removeButton;
        private final Button wizardButton;

        public StringEntry(String value, SubListWidget parent, SubListScreen parentScreen) {
            this.editBox = new EditBox(Minecraft.getInstance().font, 0, 0, parent.getRowWidth() - 55, 20, Component.empty());
            this.editBox.setMaxLength(2000); 
            this.editBox.setValue(value);
            
            this.wizardButton = Button.builder(Component.literal("✎"), b -> {
                Minecraft.getInstance().setScreen(new EntryEditScreen(parentScreen, this.editBox.getValue(), parentScreen.schema, parentScreen.formatGuideText, val -> {
                    this.editBox.setValue(val);
                    parentScreen.saveListToConfig();
                }));
            }).bounds(0, 0, 20, 20).build();
            
            this.removeButton = Button.builder(Component.literal("X"), b -> parent.removeEntry(this))
                    .bounds(0, 0, 20, 20).build();
        }
        public String getValue() { return this.editBox.getValue(); }
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            this.editBox.setX(left); this.editBox.setY(top); this.editBox.render(gfx, mX, mY, pt);
            this.wizardButton.setX(left + w - 45); this.wizardButton.setY(top); this.wizardButton.render(gfx, mX, mY, pt);
            this.removeButton.setX(left + w - 20); this.removeButton.setY(top); this.removeButton.render(gfx, mX, mY, pt);
        }
        @Override public List<? extends GuiEventListener> children() { return List.of(editBox, wizardButton, removeButton); }
        @Override public List<? extends NarratableEntry> narratables() { return List.of(editBox, wizardButton, removeButton); }
    }

    public static class EntryEditScreen extends Screen {
        private final Screen parent;
        private final Consumer<String> onSave;
        private final String formatGuideText;
        private final SchemaInfo schema;
        
        private EditBox editBox;
        private HelpTextWidget helpWidget;
        private boolean showHelp = false;
        private String validationError = "";
        private SuggestionBox suggestionBox;
        private String savedBoxValue;

        public EntryEditScreen(Screen parent, String initialValue, SchemaInfo schema, String formatGuideText, Consumer<String> onSave) {
            super(Component.literal("Edit Entry"));
            this.parent = parent;
            this.schema = schema;
            this.formatGuideText = formatGuideText;
            this.onSave = onSave;
            this.savedBoxValue = initialValue;
        }

        @Override 
        protected void init() {
            this.clearWidgets();
            int boxWidth = Math.min(400, this.width - 40);
            
            boolean hasIcon = (schema.varargType != null && schema.varargType.contains("ICON")) 
                           || schema.strictTypes.values().stream().anyMatch(t -> t != null && t.contains("ICON"));

            int editBoxW = hasIcon ? boxWidth - 105 : boxWidth;
            int editBoxX = this.width / 2 - boxWidth / 2;
            
            this.editBox = new EditBox(Minecraft.getInstance().font, editBoxX, 45, editBoxW, 20, Component.empty());
            this.editBox.setMaxLength(2000);
            this.editBox.setValue(this.savedBoxValue);
            this.addRenderableWidget(this.editBox); 
            this.setInitialFocus(this.editBox);
            
            this.suggestionBox = new SuggestionBox(this.editBox, this.schema, this.font);
            this.addWidget(suggestionBox); 

            if (hasIcon) {
                this.addRenderableWidget(Button.builder(Component.literal("🖼 Select Icon"), b -> {
                    int activeArg = this.suggestionBox.getActiveArgIndex();
                    final String textSnapshot = this.editBox.getValue();
                    
                    Screen current = Minecraft.getInstance().screen;
                    Minecraft.getInstance().setScreen(
                        new com.peakstamina.client.gui.IconPickerScreen(current, savedKey -> {
                            String t = textSnapshot;
                            int delimCount = 0;
                            int aStart = 0;
                            for (int i = 0; i < t.length(); i++) {
                                char c = t.charAt(i);
                                if (c == '=' || c == ',' || c == ';') {
                                    if (delimCount == activeArg) break;
                                    delimCount++;
                                    aStart = i + 1;
                                }
                            }
                            int aEnd = t.length();
                            for (int i = aStart; i < t.length(); i++) {
                                char c = t.charAt(i);
                                if (c == '=' || c == ',' || c == ';') { aEnd = i; break; }
                            }
                            String newVal = t.substring(0, aStart) + savedKey + t.substring(aEnd);

                            if (current instanceof EntryEditScreen ees) {
                                ees.savedBoxValue = newVal;
                            }
                        })
                    );
                })
                .bounds(editBoxX + editBoxW + 5, 45, 100, 20)
                .build());
            }

            this.helpWidget = new HelpTextWidget(this.minecraft, this.width, this.height - 145, 105, 14);
            if (formatGuideText != null) {
                List<Float> colWidths = new ArrayList<>();
                boolean headerRow = true;
                for (String line : formatGuideText.split("\n")) {
                    line = line.trim();
                    if (line.startsWith("@SUGGEST")) continue;
                    
                    if (line.isEmpty()) {
                        colWidths.clear(); 
                        headerRow = true;
                        this.helpWidget.addEntry(new GuideLineEntry(Component.empty().getVisualOrderText()));
                        continue;
                    }

                    if (line.startsWith("|")) {
                        String[] cols = line.substring(1, line.length() - (line.endsWith("|") ? 1 : 0)).split("\\|");
                        if (line.contains("---")) {
                            headerRow = false;
                            this.helpWidget.addEntry(new TableSeparatorEntry(new ArrayList<>(colWidths)));
                            continue;
                        }
                        if (colWidths.isEmpty()) {
                            for (int i = 0; i < cols.length; i++) colWidths.add(1.0f / cols.length);
                        }
                        
                        String[] safeCols = new String[colWidths.size()];
                        for(int i = 0; i < colWidths.size(); i++) safeCols[i] = i < cols.length ? cols[i].trim() : "";
                        
                        int totalWidth = this.helpWidget.getRowWidth() - 20;
                        List<List<net.minecraft.util.FormattedCharSequence>> wrappedCols = new ArrayList<>();
                        int maxLines = 1;
                        for(int i = 0; i < safeCols.length; i++) {
                            int colW = (int)(totalWidth * colWidths.get(i)) - 6;
                            List<net.minecraft.util.FormattedCharSequence> wrapped = this.font.split(Component.literal(safeCols[i]), Math.max(10, colW));
                            wrappedCols.add(wrapped);
                            maxLines = Math.max(maxLines, wrapped.size());
                        }
                        
                        for(int l = 0; l < maxLines; l++) {
                            net.minecraft.util.FormattedCharSequence[] rowLine = new net.minecraft.util.FormattedCharSequence[colWidths.size()];
                            for(int c = 0; c < colWidths.size(); c++) {
                                rowLine[c] = l < wrappedCols.get(c).size() ? wrappedCols.get(c).get(l) : null;
                            }
                            this.helpWidget.addEntry(new TableRowEntry(rowLine, new ArrayList<>(colWidths), headerRow && l == 0, this.schema));
                        }
                        continue;
                    }

                    boolean isHeader = line.startsWith("Format:") || line.startsWith("Types:") || 
                                       line.startsWith("Examples:") || line.startsWith("Priority") || line.startsWith("Note:");
                    String displayLine = isHeader ? "§e" + line : "§7" + line;
                    for (net.minecraft.util.FormattedCharSequence seq : this.font.split(Component.literal(displayLine), this.helpWidget.getRowWidth() - 15)) {
                        this.helpWidget.addEntry(new GuideLineEntry(seq));
                    }
                }
            }

            if (showHelp) {
                this.addWidget(this.helpWidget);
            }

            this.addRenderableWidget(Button.builder(Component.literal(showHelp ? "Hide Format Guide" : "View Format Guide"), b -> {
                this.savedBoxValue = this.editBox.getValue();
                int savedCursorPos = this.editBox.getCursorPosition();
                this.showHelp = !this.showHelp;
                this.init(); 
                this.editBox.setCursorPosition(savedCursorPos);
            }).bounds(this.width - 125, 10, 115, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> this.onClose())
                    .bounds(this.width / 2 - 155, this.height - 28, 150, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal("Save & Add"), b -> {
                String error = schema.validate(this.editBox.getValue());
                if (error != null) {
                    this.validationError = error;
                } else {
                    onSave.accept(this.editBox.getValue());
                    this.onClose();
                }
            }).bounds(this.width / 2 + 5, this.height - 28, 150, 20).build());
        }

        private String getFriendlyTypeDesc(String type) {
            if (type.equals("ITEM")) return "an Item Registry Name (e.g. minecraft:apple)";
            if (type.equals("BLOCK")) return "a Block Registry Name (e.g. minecraft:stone)";
            if (type.equals("EFFECT")) return "a Status Effect Registry Name (e.g. minecraft:speed)";
            if (type.equals("ATTRIBUTE")) return "an Attribute Registry Name (e.g. minecraft:generic.attack_damage)";
            if (type.equals("ENTITY")) return "an Entity Registry Name (e.g. minecraft:zombie)";
            if (type.equals("FLOAT")) return "a Decimal Number (e.g. 1.5)";
            if (type.equals("INT")) return "a Whole Number (e.g. 5)";
            if (type.equals("COLOR")) return "a Decimal Integer (e.g. 16711680 for Red)";
            if (type.equals("ICON")) return "Supports OS Emojis, or you can draw your own Custom Icon";
            if (type.startsWith("ENUM(")) return "Select an option from the dropdown menu.";
            if (type.equals("ANY")) return "Any string value or match parameter";
            return type;
        }
        
        @Override
        public void renderBackground(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
            super.renderBackground(gfx, mouseX, mouseY, partialTick);
            gfx.fill(0, 0, this.width, this.height, 0xFF181818);
            if (showHelp) {
                gfx.fill(0, 105, this.width, this.height - 40, 0xFF0A0A0A);
            }
        }

        @Override 
        public void render(GuiGraphics gfx, int mouseX, int mouseY, float partialTick) {
            if (this.getFocused() == this.suggestionBox) {
                this.setFocused(this.editBox);
                this.editBox.setFocused(true);
            }
            
            super.render(gfx, mouseX, mouseY, partialTick);
            
            if (showHelp) {
                this.helpWidget.render(gfx, mouseX, mouseY, partialTick);
                gfx.fillGradient(0, 105, this.width, 105 + 6, 0xFF000000, 0x00000000);
                gfx.fillGradient(0, this.height - 40 - 6, this.width, this.height - 40, 0x00000000, 0xFF000000);
            }
            
            gfx.drawCenteredString(this.font, "§eEdit Config Entry", this.width / 2, 20, 0xFFFFFF);
            
            this.suggestionBox.updateSuggestions();
            int activeArg = suggestionBox.getActiveArgIndex();
            
            int textY = 70;
            if (!showHelp && this.suggestionBox.isActive()) {
                int visibleCount = Math.min(this.suggestionBox.currentSuggestions.size(), this.suggestionBox.maxVisible);
                textY = 65 + (visibleCount * 14) + 10;
            }
            
            int WINDOW_SIZE = 5;
            int maxDefined = schema.strictTypes.isEmpty() ? -1 : Collections.max(schema.strictTypes.keySet());
            int displayMax = schema.hasVarargs ? Math.max(maxDefined, activeArg + 1) : maxDefined;

            String[] currentParts = this.editBox.getValue().split("[=,;]", -1);
            
            if (displayMax >= 0) {
                int startIdx = Math.max(0, activeArg - 2);
                int endIdx = Math.min(displayMax, startIdx + WINDOW_SIZE - 1);
                
                if (endIdx - startIdx < WINDOW_SIZE - 1) {
                    startIdx = Math.max(0, endIdx - WINDOW_SIZE + 1);
                }
                
                List<String> activeNames = new ArrayList<>();
                List<String> activeSubtexts = new ArrayList<>();
                List<Integer> activeIndices = new ArrayList<>();
                
                for (int i = startIdx; i <= endIdx; i++) { 
                    String type = schema.getTypeForIndex(i, this.editBox.getValue());
                    if (type != null && !type.equals("NONE")) {
                        int chainIdx = schema.getChainIndex(this.editBox.getValue(), i);
                        String rawName = schema.getNameForIndex(i, this.editBox.getValue()).replace("{C}", String.valueOf(chainIdx));
                        String sub = schema.getSubtextForIndex(i, this.editBox.getValue()).replace("{C}", String.valueOf(chainIdx));

                        boolean isUntouched = (i > activeArg) || (i == activeArg && (i >= currentParts.length || currentParts[i].trim().isEmpty()));
                        boolean isStarter = type.startsWith("ENUM(") && 
                            (type.contains("TICK") || type.contains("INSTANT") || type.contains("START") || type.contains("PASSIVE_OVER"));
                        
                        if (schema.hasVarargs && i > maxDefined && isUntouched && isStarter) {
                            rawName = "[OPTIONAL]";
                            sub = "";
                        }
          
                        if (rawName.equalsIgnoreCase("Optional") || rawName.equalsIgnoreCase("[OPTIONAL]")) rawName = "[OPTIONAL]";

                        activeNames.add(rawName);
                        activeSubtexts.add(sub.isEmpty() ? "" : "(" + sub + ")");
                        activeIndices.add(i);
                    }
                }
                
                if (!activeNames.isEmpty()) {
                    int actualStart = activeIndices.get(0);
                    int actualEnd = activeIndices.get(activeIndices.size() - 1);

                    int totalWidth = font.width("Format: ");
                    if (actualStart > 0) {
                        char preDelim = schema.getDelimiterAfter(actualStart - 1);
                        totalWidth += font.width("... " + preDelim + " ");
                    }
                    
                    for(int i = 0; i < activeNames.size(); i++) {
                        totalWidth += Math.max(font.width(activeNames.get(i)), font.width(activeSubtexts.get(i)));
                        if(i < activeNames.size() - 1) {
                            char delim = schema.getDelimiterAfter(activeIndices.get(i));
                            totalWidth += font.width(" " + delim + " ");
                        }
                    }
                    
                    boolean hasNextArg = schema.getTypeForIndex(actualEnd + 1, this.editBox.getValue()) != null && !schema.getTypeForIndex(actualEnd + 1, this.editBox.getValue()).equals("NONE");
                    if (hasNextArg) {
                        char postDelim = schema.getDelimiterAfter(actualEnd);
                        totalWidth += font.width(" " + postDelim + " ...");
                    }
                    
                    int drawX = (this.width / 2) - (totalWidth / 2);
                    gfx.drawString(this.font, "§8Format: ", drawX, textY, 0xFFFFFF, false);
                    drawX += font.width("Format: ");
      
                    if (actualStart > 0) {
                        char preDelim = schema.getDelimiterAfter(actualStart - 1);
                        gfx.drawString(this.font, "§7... §8" + preDelim + " ", drawX, textY, 0xFFFFFF, false);
                        drawX += font.width("... " + preDelim + " ");
                    }
                    
                    for(int i = 0; i < activeNames.size(); i++) {
                        String n = activeNames.get(i);
                        String s = activeSubtexts.get(i);
                        int globalIndex = activeIndices.get(i);
                        
                        int wName = font.width(n);
                        int wSub = font.width(s);
                        int colW = Math.max(wName, wSub);
                        int nameX = drawX + (colW - wName) / 2;
                        
                        String nameColor = (globalIndex == activeArg ? "§e" : "§7");
                        if (n.equals("[OPTIONAL]")) nameColor = (globalIndex == activeArg ? "§6" : "§c");
                        gfx.drawString(this.font, nameColor + n, nameX, textY, 0xFFFFFF, false);
                        
                        if (!s.isEmpty()) {
                            int subX = drawX + (colW - wSub) / 2;
                            gfx.drawString(this.font, "§8" + s, subX, textY + 10, 0xFFFFFF, false);
                        }
                        
                        drawX += colW;
                        if(i < activeNames.size() - 1) {
                            char delim = schema.getDelimiterAfter(globalIndex);
                            gfx.drawString(this.font, " §8" + delim + " ", drawX, textY, 0xFFFFFF, false);
                            drawX += font.width(" " + delim + " ");
                        }
                    }
                    
                    if (hasNextArg) {
                        char postDelim = schema.getDelimiterAfter(actualEnd);
                        gfx.drawString(this.font, " §8" + postDelim + " §7...", drawX, textY, 0xFFFFFF, false);
                    }
                } else {
                    gfx.drawCenteredString(this.font, "§8Format: " + (schema.baseFormat.isEmpty() ? "..." : schema.baseFormat), this.width / 2, textY, 0xFFFFFF);
                }
            } else {
                gfx.drawCenteredString(this.font, "§8Format: " + (schema.baseFormat.isEmpty() ? "..." : schema.baseFormat), this.width / 2, textY, 0xFFFFFF);
            }
            
            int statusY = textY + 25;
            if (!validationError.isEmpty()) {
                gfx.drawCenteredString(this.font, "§cError: " + validationError, this.width / 2, statusY, 0xFFFFFF);
            } else {
                String activeType = schema.getTypeForIndex(activeArg, this.editBox.getValue());
                if (activeType == null || activeType.equals("NONE")) {
                    gfx.drawCenteredString(this.font, "§cExpects: No further arguments allowed.", this.width / 2, statusY, 0xFFFFFF);
                } else {
                    String friendly = getFriendlyTypeDesc(activeType);
                    String activeName = schema.getNameForIndex(activeArg, this.editBox.getValue());
                    
                    boolean isActiveUntouched = (activeArg >= currentParts.length || currentParts[activeArg].trim().isEmpty());
                    boolean isStarterActive = activeType.startsWith("ENUM(") && 
                        (activeType.contains("TICK") || activeType.contains("INSTANT") || activeType.contains("START") || activeType.contains("PASSIVE_OVER"));
                    
                    if (schema.hasVarargs && activeArg > maxDefined && isActiveUntouched && isStarterActive) {
                        activeName = "[OPTIONAL]";
                    } else {
                        activeName = activeName.replace("{C}", String.valueOf(schema.getChainIndex(this.editBox.getValue(), activeArg)));
                    }
                   
                    if (activeName.equalsIgnoreCase("Optional")) activeName = "[OPTIONAL]";
                    
                    gfx.drawCenteredString(this.font, "§7" + activeName + " Expects: §a" + friendly, this.width / 2, statusY, 0xFFFFFF);
                }
            }

            if (!showHelp) this.suggestionBox.render(gfx, mouseX, mouseY, partialTick);
        }

        @Override 
        public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
            if (this.showHelp) {
                return this.helpWidget.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
            }
            if (this.suggestionBox.isActive()) {
                return this.suggestionBox.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
            }
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }

        @Override 
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            this.validationError = ""; 
            this.savedBoxValue = this.editBox.getValue();

            if (!this.showHelp && this.suggestionBox.isActive() && this.suggestionBox.keyPressed(keyCode, scanCode, modifiers)) {
                return true; 
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override 
        public void onClose() { this.minecraft.setScreen(parent); }
    }
    
    public static class SchemaInfo {
        public String baseFormat = "";
        public String note = ""; 
        public boolean hasVarargs = false;
        public String varargType = "NONE", varargName = "[OPTIONAL]", varargSubtext = "";
        
        public Map<Integer, String> strictTypes = new HashMap<>(); 
        public Map<Integer, String> names = new HashMap<>();
        public Map<Integer, String> subtexts = new HashMap<>();       
        public List<Character> delimiters = new ArrayList<>();

        public static class Suggestion {
            public final String value, description;
            public final Integer colorPreview;
            public Suggestion(String v, String d, Integer c) { this.value = v; this.description = d; this.colorPreview = c; }
        }

        public static SchemaInfo parse(String text) {
            SchemaInfo schema = new SchemaInfo();
            if (text == null) return schema;
            for (String line : text.split("\n")) {
                line = line.trim();
                if (line.toLowerCase().startsWith("format:")) {
                    schema.baseFormat = line.substring(7).trim();
                    for (char c : schema.baseFormat.toCharArray()) {
                        if (c == '=' || c == ',' || c == ';') {
                            schema.delimiters.add(c);
                        }
                    }
                }
                if (line.toUpperCase().startsWith("NOTE:")) schema.note = line;
                if (line.startsWith("@SUGGEST")) {
                    try {
                        int endBracket = line.indexOf(']');
                        String idxStr = line.substring(9, endBracket);
                        String raw = line.substring(line.indexOf(":") + 1).trim();
                        
                        String namePart = raw;
                        String typePart = raw;
                        if (raw.contains("|")) {
                            String[] split = raw.split("\\|");
                            namePart = split[0].trim();
                            typePart = split[1].trim();
                        }
                        
                        String name = namePart;
                        String subtext = "";
                        if (namePart.contains("//")) {
                            String[] nameSplit = namePart.split("//");
                            name = nameSplit[0].trim();
                            subtext = nameSplit[1].trim();
                        }
                        
                        if (idxStr.equals("*")) {
                            schema.hasVarargs = true;
                            schema.varargType = typePart;
                            schema.varargName = name;
                            schema.varargSubtext = subtext;
                        } else {
                            int idx = Integer.parseInt(idxStr);
                            schema.strictTypes.put(idx, typePart);
                            schema.names.put(idx, name);
                            schema.subtexts.put(idx, subtext);
                        }
                    } catch (Exception ignored) {}
                }
            }
            return schema;
        }

        public char getDelimiterAfter(int argIndex) {
            if (delimiters.isEmpty()) return ';'; 
            if (argIndex >= 0 && argIndex < delimiters.size()) return delimiters.get(argIndex);
            return delimiters.get(delimiters.size() - 1); 
        }

        public int getChainIndex(String fullString, int currentIdx) {
            int count = 0;
            for (int i = 0; i <= currentIdx; i++) {
                String type = getTypeForIndex(i, fullString);
                if (type != null && type.startsWith("ENUM(") && 
                    (type.contains("TICK") || type.contains("INSTANT") || type.contains("START") || type.contains("PASSIVE_OVER"))) {
                    count++;
                }
            }
            return Math.max(1, count);
        }
        
        public String resolveDynamic(String base, String fullString, int currentIdx) {
            if (base != null && base.startsWith("DYNAMIC(")) {
                String[] parts = fullString.split("[=,;]", -1);
                String inner = base.substring(8, base.length() - 1); 
           
                for(String condition : inner.split("#")) { 
                    String[] condSplit = condition.split("=");
                    if (condSplit.length != 2) continue;
                    
                    String leftSide = condSplit[0].trim();
                    if (leftSide.equals("ANY")) return condSplit[1].trim();
                    
                    String[] leftSplit = leftSide.split(":");
                    if (leftSplit.length != 2) continue;
                    
                    int checkIdx = Integer.parseInt(leftSplit[0].trim());
                    String checkVal = leftSplit[1].trim();
                    
                    if (checkVal.equals("ANY")) return condSplit[1].trim();
                    int actualCheckIdx = checkIdx < 0 ? (currentIdx + checkIdx) : checkIdx;
                    if (actualCheckIdx >= 0 && actualCheckIdx < parts.length) {
                        if (parts[actualCheckIdx].trim().equals(checkVal)) {
                            return condSplit[1].trim();
                        }
                    }
                }
                return "NONE";
            }
            return base != null ? base : "NONE";
        }

        public String getNameForIndex(int idx, String fullString) { 
            int maxKey = strictTypes.isEmpty() ? -1 : Collections.max(strictTypes.keySet());
            if (strictTypes.containsKey(idx)) return resolveDynamic(names.get(idx), fullString, idx);
            if (hasVarargs && idx > maxKey) return resolveDynamic(varargName, fullString, idx);
            return "Arg " + (idx + 1);
        }

        public String getSubtextForIndex(int idx, String fullString) { 
            int maxKey = strictTypes.isEmpty() ? -1 : Collections.max(strictTypes.keySet());
            if (strictTypes.containsKey(idx)) return resolveDynamic(subtexts.get(idx), fullString, idx);
            if (hasVarargs && idx > maxKey) return resolveDynamic(varargSubtext, fullString, idx);
            return ""; 
        }

        public String getTypeForIndex(int idx, String fullString) {
            int maxKey = strictTypes.isEmpty() ? -1 : Collections.max(strictTypes.keySet());
            if (strictTypes.containsKey(idx)) return resolveDynamic(strictTypes.get(idx), fullString, idx);
            if (hasVarargs && idx > maxKey) return resolveDynamic(varargType, fullString, idx);
            return "NONE";
        }

        public String validate(String input) {
            String[] parts = input.split("[=,;]", -1);
            int maxKey = strictTypes.isEmpty() ? -1 : Collections.max(strictTypes.keySet());
            
            for (int i = 0; i < parts.length; i++) {
                String p = parts[i].trim();
                String type = getTypeForIndex(i, input);
                
                if (type == null || type.equals("NONE")) {
                    if (!p.isEmpty() || i < parts.length - 1) return "Too many arguments! Argument " + (i + 1) + " is not required here.";
                    continue;
                }

                if (p.isEmpty()) return "Argument " + (i + 1) + " (" + getNameForIndex(i, input) + ") cannot be empty.";
                
                String idToCheck = p;
                if (idToCheck.contains("[")) {
                    idToCheck = idToCheck.substring(0, idToCheck.indexOf('['));
                }
                if (idToCheck.contains("{")) {
                    idToCheck = idToCheck.substring(0, idToCheck.indexOf('{'));
                }

                ResourceLocation res = ResourceLocation.tryParse(idToCheck);
                if (type.equals("ITEM")) {
                    if (res == null || !BuiltInRegistries.ITEM.containsKey(res)) return "'" + p + "' is not a valid Item ID.";
                } else if (type.equals("BLOCK")) {
                    if (res == null || !BuiltInRegistries.BLOCK.containsKey(res)) return "'" + p + "' is not a valid Block ID.";
                } else if (type.equals("EFFECT")) {
                    if (res == null || !BuiltInRegistries.MOB_EFFECT.containsKey(res)) return "'" + p + "' is not a valid Effect ID.";
                } else if (type.equals("ATTRIBUTE")) {
                    if (res == null || !BuiltInRegistries.ATTRIBUTE.containsKey(res)) return "'" + p + "' is not a valid Attribute ID.";
                } else if (type.equals("ENTITY")) {
                    if (res == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(res)) return "'" + p + "' is not a valid Entity ID.";
                } else if (type.equals("FLOAT")) {
                    try { Float.parseFloat(p);
                    } catch (Exception e) { return "'" + p + "' must be a number.";
                    }
                } else if (type.equals("INT")) {
                    try { Integer.parseInt(p);
                    } catch (Exception e) { return "'" + p + "' must be a whole number.";
                    }
                } else if (type.equals("COLOR")) {
                    try { Integer.parseInt(p);
                    } catch (Exception e) { return "'" + p + "' must be an Integer Color Code.";
                    }
                } else if (type.startsWith("ENUM(")) {
                    String allowed = type.substring(5, type.length() - 1);
                    boolean found = false;
                    for (String a : allowed.split(",")) {
                        String expected = a.split(":")[0].trim();
                        if (expected.equals(p)) found = true;
                    }
                    if (!found) return "'" + p + "' is not a valid predefined option.";
                }
            }
            
            for (int i = parts.length; i <= maxKey; i++) {
                String type = getTypeForIndex(i, input);
                if (type != null && !type.equals("NONE")) {
                    return "Missing required argument: " + getNameForIndex(i, input);
                }
            }
            
            return null;
        }
        
        public List<Suggestion> getSuggestions(String type, String currentText) {
            List<Suggestion> list = new ArrayList<>();
            if (type.equals("ITEM")) {
                BuiltInRegistries.ITEM.entrySet().forEach(entry -> {
                    net.minecraft.world.item.Item item = entry.getValue();
                    String desc = item instanceof net.minecraft.world.item.BlockItem ? "Block" : "Item";
                    list.add(new Suggestion(entry.getKey().location().toString(), desc, null));
                });
            }
            else if (type.equals("BLOCK")) BuiltInRegistries.BLOCK.keySet().forEach(k -> list.add(new Suggestion(k.toString(), "Block", null)));
            else if (type.equals("TAG")) BuiltInRegistries.ITEM.getTags().forEach(tag -> list.add(new Suggestion(tag.getFirst().location().toString(), "Item Tag", null)));
            else if (type.equals("EFFECT")) BuiltInRegistries.MOB_EFFECT.keySet().forEach(k -> list.add(new Suggestion(k.toString(), "Effect", null)));
            else if (type.equals("ATTRIBUTE")) BuiltInRegistries.ATTRIBUTE.keySet().forEach(k -> list.add(new Suggestion(k.toString(), "Attribute", null)));
            else if (type.equals("ENTITY")) BuiltInRegistries.ENTITY_TYPE.keySet().forEach(k -> list.add(new Suggestion(k.toString(), "Entity", null)));
            else if (type.equals("COLOR")) {
                list.add(new Suggestion("16711680", "Red", 16711680)); list.add(new Suggestion("65280", "Green", 65280)); list.add(new Suggestion("255", "Blue", 255));
                list.add(new Suggestion("16776960", "Yellow", 16776960)); list.add(new Suggestion("16777215", "White", 16777215)); list.add(new Suggestion("0", "Black", 0));
                list.add(new Suggestion("8421504", "Gray", 8421504)); list.add(new Suggestion("5592405", "Dark Gray", 5592405)); list.add(new Suggestion("11184810", "Light Gray", 11184810));
                list.add(new Suggestion("16747520", "Orange", 16747520)); list.add(new Suggestion("11141375", "Purple", 11141375)); list.add(new Suggestion("16711935", "Magenta", 16711935));
                list.add(new Suggestion("16738740", "Pink", 16738740)); list.add(new Suggestion("65535", "Cyan", 65535)); list.add(new Suggestion("32768", "Lime", 32768));
                list.add(new Suggestion("9127187", "Brown", 9127187)); list.add(new Suggestion("16755200", "Gold", 16755200));
            } else if (type.equals("ICON")) {
                list.add(new Suggestion("\u0000HEADER", "👆 Click 'Select Icon' above", null));
            } else if (type.startsWith("ENUM(")) {
                String inner = type.substring(5, type.length() - 1);
                for (String a : inner.split(",")) {
                    String[] parts = a.split(":", 2);
                    String val = parts[0].trim();
                    String desc = parts.length > 1 ? parts[1].trim() : "";
                    list.add(new Suggestion(val, desc, null));
                }
            }
            
            String lower = currentText.toLowerCase();
            if (type.equals("ICON")) {
                return list.stream()
                           .filter(s -> s.value.startsWith("\u0000") || s.value.toLowerCase().contains(lower) || s.description.toLowerCase().contains(lower))
                           .collect(Collectors.toList());
            } else {
                return list.stream()
                           .filter(s -> s.value.toLowerCase().contains(lower) || s.description.toLowerCase().contains(lower))
                           .sorted(Comparator.comparing(s -> s.value))
                           .collect(Collectors.toList());
            }
        }
    }

    public static class SuggestionBox implements GuiEventListener, NarratableEntry {
        private final EditBox editBox;
        private final SchemaInfo schema;
        private final net.minecraft.client.gui.Font font;
        private List<SchemaInfo.Suggestion> currentSuggestions = new ArrayList<>();
        private int selectedIndex = 0;
        private int activeArgIndex = 0;
        private String currentArgText = "";
        
        private int scrollOffset = 0;
        private final int maxVisible = 8;
        
        private double lastMouseX = -1;
        private double lastMouseY = -1;
        
        public SuggestionBox(EditBox editBox, SchemaInfo schema, net.minecraft.client.gui.Font font) {
            this.editBox = editBox; this.schema = schema; this.font = font;
        }

        public int getActiveArgIndex() { return activeArgIndex; }
        public boolean isActive() { return !currentSuggestions.isEmpty(); }

        public void updateSuggestions() {
            String text = editBox.getValue();
            int cursor = editBox.getCursorPosition();
            String beforeCursor = text.substring(0, Math.min(cursor, text.length()));
            
            this.activeArgIndex = beforeCursor.length() - beforeCursor.replaceAll("[=,;]", "").length();
            String[] parts = text.split("[=,;]", -1);
            if (activeArgIndex < parts.length) {
                this.currentArgText = parts[activeArgIndex].trim();
            } else {
                this.currentArgText = "";
            }
            
            String type = schema.getTypeForIndex(activeArgIndex, text);
            if (type.isEmpty() || type.equals("ANY") || type.equals("FLOAT") || type.equals("INT")) {
                currentSuggestions.clear();
            } else {
                List<SchemaInfo.Suggestion> newSug = schema.getSuggestions(type, currentArgText);
                boolean differs = currentSuggestions.size() != newSug.size();
                if(!differs) {
                    for(int i=0; i<newSug.size(); i++) {
                        if(!currentSuggestions.get(i).value.equals(newSug.get(i).value)) differs = true;
                    }
                }
                
                if (differs) {
                    currentSuggestions = newSug;
                    selectedIndex = 0;
                    while (selectedIndex < currentSuggestions.size() && currentSuggestions.get(selectedIndex).value.startsWith("\u0000HEADER")) {
                        selectedIndex++;
                    }
                    scrollOffset = 0;
                }
            }
        }

        @Override 
        public boolean mouseScrolled(double mX, double mY, double scrollX, double scrollY) {
            if(currentSuggestions.size() > maxVisible) {
                scrollOffset = (int) Math.max(0, Math.min(currentSuggestions.size() - maxVisible, scrollOffset - scrollY));
                return true;
            }
            return false;
        }

        @Override 
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (!isActive()) return false;
            if (keyCode == GLFW.GLFW_KEY_DOWN) {
                int nextIndex = selectedIndex;
                do {
                    nextIndex = Math.min(currentSuggestions.size() - 1, nextIndex + 1);
                } while (nextIndex < currentSuggestions.size() - 1 && currentSuggestions.get(nextIndex).value.startsWith("\u0000HEADER"));
                
                if (!currentSuggestions.get(nextIndex).value.startsWith("\u0000HEADER")) {
                    selectedIndex = nextIndex;
                }
                
                if (selectedIndex >= scrollOffset + maxVisible) scrollOffset = selectedIndex - maxVisible + 1;
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_UP) {
                int prevIndex = selectedIndex;
                do {
                    prevIndex = Math.max(0, prevIndex - 1);
                } while (prevIndex > 0 && currentSuggestions.get(prevIndex).value.startsWith("\u0000HEADER"));
                
                if (!currentSuggestions.get(prevIndex).value.startsWith("\u0000HEADER")) {
                    selectedIndex = prevIndex;
                }

                if (selectedIndex < scrollOffset) scrollOffset = selectedIndex;
                return true;
            }

            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER || keyCode == GLFW.GLFW_KEY_TAB) {
                applySuggestion();
                return true;
            }
            return false;
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (!isActive() || button != 0) return false; 
            int x = editBox.getX();
            int y = editBox.getY() + editBox.getHeight();
            int w = editBox.getWidth();
            int visibleCount = Math.min(currentSuggestions.size(), maxVisible);
            int h = visibleCount * 14 + 4;
            
            if (mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h) {
                int clickedIndex = (int) ((mouseY - y - 2) / 14);
                if (clickedIndex >= 0 && clickedIndex < visibleCount) {
                    int actualIndex = clickedIndex + scrollOffset;
                    if (!currentSuggestions.get(actualIndex).value.startsWith("\u0000HEADER")) {
                        selectedIndex = actualIndex;
                        applySuggestion();
                        return true; 
                    }
                }
            }
            return false;
        }
        
        private void applySuggestion() {
            if (currentSuggestions.isEmpty()) return;
            String sug = currentSuggestions.get(selectedIndex).value;
 
            String text = editBox.getValue();
            
            int delimiterCount = 0;
            int argStart = 0;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '=' || c == ',' || c == ';') {
                    if (delimiterCount == activeArgIndex) break;
                    delimiterCount++;
                    argStart = i + 1;
                }
            }
            
            int argEnd = text.length();
            for (int i = argStart; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '=' || c == ',' || c == ';') {
                    argEnd = i;
                    break;
                }
            }
            
            String fullSoFar = text.substring(0, argStart) + sug + text.substring(argEnd);
            
            String nextType = schema.getTypeForIndex(activeArgIndex + 1, fullSoFar);
            boolean hasNext = nextType != null && !nextType.equals("NONE");
            int totalDelimiters = text.length() - text.replaceAll("[=,;]", "").length();
            
            if (activeArgIndex >= totalDelimiters && hasNext) {
                char appendChar = schema.getDelimiterAfter(activeArgIndex);
                editBox.setValue(fullSoFar + appendChar);
            } else {
                editBox.setValue(fullSoFar);
            }
            
            editBox.setCursorPosition(editBox.getValue().length());
            currentSuggestions.clear();
        }

        public void render(GuiGraphics gfx, int mX, int mY, float partialTick) {
            if (!isActive()) return;
            int x = editBox.getX();
            int y = editBox.getY() + editBox.getHeight();
            int w = editBox.getWidth();
            int visibleCount = Math.min(currentSuggestions.size(), maxVisible);
            int h = visibleCount * 14 + 4;
            
            gfx.fill(x, y, x + w, y + h, 0xFA000000); 
            gfx.renderOutline(x, y, w, h, 0xFF555555);
            
            boolean mouseMoved = (mX != lastMouseX || mY != lastMouseY);
            lastMouseX = mX;
            lastMouseY = mY;
            
            for (int i = 0; i < visibleCount; i++) {
                int actualIndex = i + scrollOffset;
                if(actualIndex >= currentSuggestions.size()) break;
                
                SchemaInfo.Suggestion sug = currentSuggestions.get(actualIndex);
                int rowY = y + 2 + i * 14;
                
                boolean isHovered = mX >= x && mX <= x + w && mY >= rowY && mY < rowY + 14;
                
                if (isHovered && mouseMoved && !sug.value.startsWith("\u0000HEADER")) {
                    selectedIndex = actualIndex;
                }

                if (sug.value.startsWith("\u0000HEADER")) {
                    gfx.fill(x + 1, rowY, x + w - (currentSuggestions.size() > maxVisible ? 6 : 1), rowY + 14, 0xFF222222);
                    gfx.drawCenteredString(font, sug.description, x + w / 2, rowY + 3, 0xFFFFAA00);
                    continue;
                }
                
                if (actualIndex == selectedIndex) {
                    gfx.fill(x + 1, rowY, x + w - (currentSuggestions.size() > maxVisible ? 6 : 1), rowY + 14, 0xAA0055AA);
                }
                
                int drawX = x + 4;
                if (sug.colorPreview != null) {
                    gfx.fill(drawX, rowY + 3, drawX + 8, rowY + 11, 0xFF000000 | sug.colorPreview);
                    gfx.renderOutline(drawX, rowY + 3, 8, 8, 0xFF888888);
                    drawX += 12;
                }
 
                if (sug.value.startsWith("CUSTOM:")) {
                    String iconName = sug.value.substring(7);
                    com.peakstamina.client.gui.CustomIconRegistry.CustomIcon ci =
                            com.peakstamina.client.gui.CustomIconRegistry.getAllIcons().stream()
                                    .filter(ic -> ic.name.equals(iconName)).findFirst().orElse(null);
                    if (ci != null) {
                        int previewSz = 10;
                        float scale = (float) previewSz / com.peakstamina.client.gui.CustomIconRegistry.CANVAS_SIZE;
                        int previewY2 = rowY + (14 - previewSz) / 2;
                        
                        gfx.pose().pushPose();
                        gfx.pose().translate(drawX, previewY2, 0);
                        gfx.pose().scale(scale, scale, 1.0f);
                        com.peakstamina.client.gui.CustomIconRegistry.drawPreview(
                                gfx, ci.pixels, 0, 0, 1, 0xFFFFFF);
                        gfx.pose().popPose();
                        
                        drawX += previewSz + 4;
                    }
                    
                    int nameColor = (actualIndex == selectedIndex) ? 0xFFFFFF : 0xAAAAAA;
                    gfx.drawString(font, sug.value, drawX, rowY + 3, nameColor, false);
                    if (!sug.description.isEmpty()) {
                        gfx.drawString(font, "- " + sug.description,
                                drawX + font.width(sug.value) + 5, rowY + 3, 0xFF888888, false);
                    }
 
                } else {
                    gfx.drawString(font, sug.value, drawX, rowY + 3,
                            (actualIndex == selectedIndex) ? 0xFFFFFF : 0xAAAAAA, false);
                    if (!sug.description.isEmpty()) {
                        gfx.drawString(font, "- " + sug.description,
                                drawX + font.width(sug.value) + 5, rowY + 3, 0xFF888888, false);
                    }
                }
            }
            
            if (currentSuggestions.size() > maxVisible) {
                int scrollBarH = (int) (((float)maxVisible / currentSuggestions.size()) * h);
                int scrollBarY = y + (int) (((float)scrollOffset / (currentSuggestions.size() - maxVisible)) * (h - scrollBarH));
                gfx.fill(x + w - 5, y + 1, x + w - 1, y + h - 1, 0xFF222222);
                gfx.fill(x + w - 5, scrollBarY + 1, x + w - 1, scrollBarY + scrollBarH - 1, 0xFF888888);
            }
        }

        @Override public void setFocused(boolean p_265728_) {}
        @Override public boolean isFocused() { return false; }
        @Override public NarrationPriority narrationPriority() { return NarrationPriority.NONE; }
        @Override public void updateNarration(NarrationElementOutput output) {}
    }

    public static class HelpTextWidget extends ContainerObjectSelectionList<GuideLineEntry> {
        public HelpTextWidget(Minecraft mc, int w, int h, int y, int ih) { super(mc, w, h, y, ih); }
        @Override public int addEntry(GuideLineEntry entry) { return super.addEntry(entry); } 
        @Override public int getRowWidth() { return this.width - 80; }
        @Override protected int getScrollbarPosition() { return this.width - 20; }
    }

    public static class GuideLineEntry extends ContainerObjectSelectionList.Entry<GuideLineEntry> {
        protected net.minecraft.util.FormattedCharSequence text;
        public GuideLineEntry(net.minecraft.util.FormattedCharSequence text) { this.text = text; }
        public GuideLineEntry() {}
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            if(text != null) gfx.drawString(Minecraft.getInstance().font, text, left, top + 2, 0xDDDDDD, false);
        }
        @Override public List<? extends GuiEventListener> children() { return Collections.emptyList(); }
        @Override public List<? extends NarratableEntry> narratables() { return Collections.emptyList(); }
    }
    
    public static class TableRowEntry extends GuideLineEntry {
        private final net.minecraft.util.FormattedCharSequence[] columns;
        private final List<Float> widthRatios;
        private final boolean isHeader;
        private final SchemaInfo schema;

        public TableRowEntry(net.minecraft.util.FormattedCharSequence[] columns, List<Float> widthRatios, boolean isHeader, SchemaInfo schema) { 
            this.columns = columns; 
            this.widthRatios = widthRatios; 
            this.isHeader = isHeader;
            this.schema = schema;
        }
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            int currentX = left + 5;
            for (int i = 0; i < columns.length; i++) {
                if (i >= widthRatios.size()) break;
                if(columns[i] != null) gfx.drawString(Minecraft.getInstance().font, columns[i], currentX, top + 2, isHeader ? 0xFFFFAA : 0xAAAAAA, false);
                currentX += (int) (w * widthRatios.get(i));
            }
        }
    }

    public static class TableSeparatorEntry extends GuideLineEntry {
        private final List<Float> widthRatios;
        public TableSeparatorEntry(List<Float> widthRatios) { this.widthRatios = widthRatios; }
        @Override public void render(GuiGraphics gfx, int idx, int top, int left, int w, int h, int mX, int mY, boolean hover, float pt) {
            gfx.fill(left, top + h/2, left + w, top + h/2 + 1, 0xFF555555);
        }
    }
}