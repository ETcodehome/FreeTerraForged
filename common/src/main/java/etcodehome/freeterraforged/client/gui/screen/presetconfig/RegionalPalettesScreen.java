package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette.Role;
import etcodehome.freeterraforged.world.worldgen.geology.RegionalSequence;
import etcodehome.freeterraforged.world.worldgen.surface.rule.GeologicalSurfaceRules;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

final class RegionalPalettesScreen extends Screen {
    private final Screen parent;
    private final Preset draft;
    private final long seed;
    private final Consumer<GeologySettings> apply;
    private final Map<RegionalSequence, EnumMap<Role, String>> inputs = new EnumMap<>(RegionalSequence.class);
    private final Map<RegionalSequence, EnumSet<Role>> errors = new EnumMap<>(RegionalSequence.class);
    private RegionalSequence sequence = RegionalSequence.CARBONATE_SHELF;
    private @Nullable StrataPreview preview;
    private @Nullable Button done;
    private int contentX, editorY, rowHeight, previewX, previewY;

    RegionalPalettesScreen(Screen parent, Preset preset, long seed, Consumer<GeologySettings> apply) {
        super(label("title"));
        this.parent = parent;
        this.draft = preset.copy();
        this.seed = seed;
        this.apply = apply;
    }

    static Component label(String name) {
        return Component.translatable("freeterraforged.gui.regionalPalettes." + name);
    }

    @Override
    protected void init() {
        this.releasePreview();
        int contentWidth = Math.min(this.width - 20, 660);
        this.contentX = (this.width - contentWidth) / 2;
        int tabWidth = (contentWidth - 8) / 3;
        RegionalSequence[] sequences = RegionalSequence.values();
        for (int index = 0; index < sequences.length; index++) {
            var target = sequences[index];
            Button tab = this.addRenderableWidget(Button.builder(label("sequence." + target.getSerializedName()), button -> {
                this.sequence = target;
                this.rebuildWidgets();
            }).bounds(this.contentX + (index % 3) * (tabWidth + 4), 21 + (index / 3) * 18, tabWidth, 17).build());
            tab.active = target != this.sequence;
        }

        this.editorY = 80;
        this.rowHeight = this.height < 236 ? 25 : 30;
        int editorWidth = contentWidth / 2;
        int addWidth = 46;
        var fields = this.inputs.computeIfAbsent(this.sequence, ignored -> new EnumMap<>(Role.class));
        for (Role role : Role.values()) {
            int row = this.editorY + role.ordinal() * this.rowHeight + 9;
            var field = new EditBox(this.font, this.contentX, row, editorWidth - addWidth - 4, 15, roleLabel(role));
            field.setMaxLength(4096);
            if (role == Role.SHADING) {
                field.setHint(label("shadingHint"));
            }
            field.setValue(fields.computeIfAbsent(role, this::currentText));
            field.setResponder(text -> this.updateRole(role, field, text));
            this.markField(field, role, this.errors.getOrDefault(this.sequence, EnumSet.noneOf(Role.class)).contains(role));
            this.addRenderableWidget(field);
            this.addRenderableWidget(Button.builder(label("add"), button -> this.minecraft.setScreen(
                new PaletteBlockPicker(this, role, id -> this.append(role, id))))
                .bounds(this.contentX + editorWidth - addWidth, row, addWidth, 15).build());
        }
        this.previewX = this.contentX + editorWidth + 10;
        int previewWidth = contentWidth - editorWidth - 10;
        int footerY = this.height - 24;
        boolean biomeDriven = this.sequence.isBiomeDriven();
        boolean canDisable = RegionalSequence.hasSedimentaryPalette(this.draft.miscellaneous().geology.regionalPalettes(),
            this.sequence);
        Component weightLabel = label("weight");
        var weight = new EditBox(this.font, this.previewX + previewWidth - 36, this.editorY, 36, 15, weightLabel);
        weight.setMaxLength(3);
        if (biomeDriven) {
            weight.setValue("—");
            weight.setEditable(false);
            weight.active = false;
            weight.setTooltip(Tooltip.create(label("weightBiomeDriven")));
        } else {
            weight.setFilter(text -> text.isEmpty() || (text.matches("[0-9]{1,3}")
                && Integer.parseInt(text) <= RegionalPalette.MAX_WEIGHT && (canDisable || Integer.parseInt(text) > 0)));
            weight.setValue(Integer.toString(this.currentPalette().weight()));
            weight.setResponder(text -> this.savePalette(this.currentPalette().withWeight(
                text.isEmpty() ? RegionalPalette.DEFAULT_WEIGHT : Integer.parseInt(text))));
            weight.setTooltip(Tooltip.create(label(canDisable ? "weightHelp" : "weightRequired")));
        }
        this.addRenderableWidget(weight);

        this.previewY = this.editorY + 21;
        this.preview = this.addRenderableWidget(new StrataPreview(this.draft, this.seed, () -> 220,
            () -> this.draft.world().properties.seaLevel + 24, () -> 0, () -> this.sequence,
            this.previewX, this.previewY + 11, previewWidth, Math.max(12, Math.min(previewWidth * 2 / 3, footerY - this.previewY - 16))));

        int center = this.width / 2;
        this.addRenderableWidget(Button.builder(label("reset"), button -> {
            this.savePalette(GeologySettings.defaultRegionalPalette(this.sequence));
            this.inputs.remove(this.sequence);
            this.errors.remove(this.sequence);
            this.rebuildWidgets();
        }).bounds(center - 126, footerY, 104, 20).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
            .bounds(center - 18, footerY, 70, 20).build());
        this.done = this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> {
            this.apply.accept(this.draft.miscellaneous().geology);
            this.onClose();
        }).bounds(center + 56, footerY, 70, 20).build());
        this.updateDone();
    }

    private String currentText(Role role) {
        var palette = this.currentPalette();
        var ids = palette.blocks(role);
        return format(ids.isEmpty() ? this.defaultBlocks(role) : ids);
    }

    private RegionalPalette currentPalette() {
        return this.draft.miscellaneous().geology.regionalPalettes().getOrDefault(this.sequence, RegionalPalette.DEFAULT);
    }

    private List<ResourceLocation> defaultBlocks(Role role) {
        return this.sequence.defaultRocks(role).stream()
            .map(rock -> BuiltInRegistries.BLOCK.getKey(GeologicalSurfaceRules.materialFor(rock, false).getBlock())).toList();
    }

    private static String format(List<ResourceLocation> ids) {
        return ids.stream().map(ResourceLocation::toString).collect(Collectors.joining(", "));
    }

    private void append(Role role, ResourceLocation id) {
        var entry = this.inputs.get(this.sequence).get(role).trim();
        String next = entry.isEmpty() ? id.toString() : entry + ", " + id;
        this.updateRole(role, null, next);
    }

    private void updateRole(Role role, @Nullable EditBox field, String text) {
        this.inputs.get(this.sequence).put(role, text);
        var invalid = this.errors.computeIfAbsent(this.sequence, ignored -> EnumSet.noneOf(Role.class));
        List<ResourceLocation> blocks = new ArrayList<>();
        invalid.remove(role);
        if (!text.isBlank()) {
            for (String name : text.trim().split("[,\\s]+")) {
                var id = ResourceLocation.tryParse(name);
                if (id == null || RegionalPalette.resolve(id, role) == null) {
                    invalid.add(role);
                    break;
                }
                blocks.add(id);
            }
        }
        if (!invalid.contains(role)) {
            this.savePalette(this.currentPalette().with(role, blocks.equals(this.defaultBlocks(role)) ? List.of() : blocks));
        }
        if (field != null) this.markField(field, role, invalid.contains(role));
        this.updateDone();
    }

    private void savePalette(RegionalPalette palette) {
        var settings = this.draft.miscellaneous();
        settings.geology = settings.geology.withRegionalPalette(this.sequence, palette);
    }

    private void markField(EditBox field, Role role, boolean invalid) {
        field.setTextColor(invalid ? 0xFF7777 : 0xE0E0E0);
        field.setTooltip(invalid ? Tooltip.create(label("invalid"))
            : Tooltip.create(label(role == Role.SHADING ? "shadingInput" : "input")));
    }

    private void updateDone() {
        if (this.done != null) this.done.active = this.errors.values().stream().allMatch(EnumSet::isEmpty);
    }

    private static Component roleLabel(Role role) {
        return label(role.name().toLowerCase(Locale.ROOT));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 7, 0xFFFFFF);
        for (Role role : Role.values()) {
            graphics.drawString(this.font, roleLabel(role), this.contentX, this.editorY + this.rowHeight * role.ordinal(),
                0xE0E0E0);
        }
        graphics.drawString(this.font, label("weight"), this.previewX, this.editorY + 3, 0xE0E0E0);
        graphics.drawString(this.font, label("preview"), this.previewX, this.previewY, 0xE0E0E0);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    @Override
    public void removed() {
        this.releasePreview();
    }

    private void releasePreview() {
        if (this.preview != null) {
            this.preview.close();
            this.preview = null;
        }
    }
}
