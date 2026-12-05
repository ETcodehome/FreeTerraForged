package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import etcodehome.freeterraforged.client.data.FTFTranslationKeys;
import etcodehome.freeterraforged.client.gui.Tooltips;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.Page;
import etcodehome.freeterraforged.client.gui.screen.page.LinkedPageScreen.SaveResult;
import etcodehome.freeterraforged.client.gui.widget.Slider;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Decoration;
import etcodehome.freeterraforged.data.worldgen.preset.settings.GeologySettings.Layers;
import etcodehome.freeterraforged.data.worldgen.preset.settings.Preset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Optional;
import java.util.function.Consumer;

final class StrataSettingsPage extends PresetEditorPage {
    private final @Nullable Preset draft;
    private StrataPreview preview;
    private int span = 640;
    private int slice;
    private Integer centerY;

    StrataSettingsPage(PresetConfigScreen screen) {
        this(screen, null);
    }

    StrataSettingsPage(PresetConfigScreen screen, @Nullable Preset draft) {
        super(screen);
        this.draft = draft;
    }

    @Override
    protected boolean showTerrainPreviews() {
        return false;
    }

    @Override
    public void init() {
        this.closePreview();
        super.init();
        var preset = this.draft != null ? this.draft : this.preset.getPreset();
        var settings = preset.miscellaneous();
        var layers = settings.geology.layers();
        var decoration = settings.geology.decoration();
        var outcrops = decoration.outcrops();
        var igneous = settings.geology.igneous();

        this.screen.removeWidgetFromScreen(this.right);
        int gap = 12;
        this.left.setWidth((this.screen.width - 2 * this.left.getX() - gap) * 43 / 100);
        int x = this.left.getX() + this.left.getWidth() + gap;
        int width = this.screen.width - x - 10;
        int top = this.left.getY() + 4;

        this.addToggle(settings.strataDecorator, FTFTranslationKeys.GUI_BUTTON_STRATA_DECORATOR,
            value -> settings.strataDecorator = value);
        this.addToggle(settings.structuredStrata, FTFTranslationKeys.GUI_BUTTON_STRUCTURED_STRATA,
            value -> settings.structuredStrata = value);
        this.addToggle(settings.oreCompatibleStoneOnly, FTFTranslationKeys.GUI_BUTTON_ORE_COMPATIBLE_STONE_ONLY,
            value -> settings.oreCompatibleStoneOnly = value);
        this.left.addWidget(Button.builder(RegionalPalettesScreen.label("title"), button -> {
            this.closePreview();
            Minecraft.getInstance().setScreen(new RegionalPalettesScreen(this.screen, preset,
                this.screen.getSettings().options().seed(), geology -> settings.geology = geology));
        }).size(150, 20).build());
        this.addSlider(decoration.cliffAccents(), 0, 1, FTFTranslationKeys.GUI_SLIDER_CLIFF_ACCENTS, value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withCliffAccents(value)));
        this.addSlider(decoration.regionalBeds(), 0, 1, FTFTranslationKeys.GUI_SLIDER_REGIONAL_BEDS, value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withRegionalBeds(value)));
        this.addSlider(decoration.terrainPalettes(), 0, 1, FTFTranslationKeys.GUI_SLIDER_TERRAIN_PALETTES, value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withTerrainPalettes(value)));
        this.left.addWidget(PresetWidgets.createIntSlider(decoration.mesaDepth(), 0, Decoration.MAX_MESA_DEPTH,
            FTFTranslationKeys.GUI_SLIDER_MESA_DEPTH, (slider, value) -> {
                settings.geology = settings.geology.withDecoration(settings.geology.decoration().withMesaDepth((int) slider.scaleValue(value)));
                this.regenerate();
                return value;
            }));
        this.addSlider(outcrops.weathering(), 0, 1, FTFTranslationKeys.GUI_SLIDER_BEDDING_WEATHERING, value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withOutcrops(
                settings.geology.decoration().outcrops().withWeathering(value))));
        this.addSlider(outcrops.partings(), 0, 1, FTFTranslationKeys.GUI_SLIDER_LEDGE_PARTINGS, value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withOutcrops(
                settings.geology.decoration().outcrops().withPartings(value))));
        this.addSlider(outcrops.crossBedding(), 0, 1, FTFTranslationKeys.GUI_SLIDER_SANDSTONE_CROSS_BEDDING, value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withOutcrops(
                settings.geology.decoration().outcrops().withCrossBedding(value))));
        this.left.addWidget(PresetWidgets.createIntSlider(settings.strataRegionSize, 50, 1000,
            FTFTranslationKeys.GUI_SLIDER_STRATA_REGION_SIZE, (slider, value) -> {
                settings.strataRegionSize = (int) slider.scaleValue(value);
                this.regenerate();
                return value;
            }));
        this.addSlider(settings.geologicalTilt, 0, 1, FTFTranslationKeys.GUI_SLIDER_GEOLOGICAL_TILT,
            value -> settings.geologicalTilt = value);
        this.addSlider(settings.geologicalFolding, 0, 2, FTFTranslationKeys.GUI_SLIDER_GEOLOGICAL_FOLDING,
            value -> settings.geologicalFolding = value);
        this.addSlider(settings.geology.faultThrow(), 0, 96, FTFTranslationKeys.GUI_SLIDER_FAULT_THROW,
            value -> settings.geology = settings.geology.withFaultThrow(value));
        this.addToggle(settings.geology.intrusions(), FTFTranslationKeys.GUI_BUTTON_GEOLOGICAL_INTRUSIONS,
            value -> settings.geology = settings.geology.withIntrusions(value));
        this.addToggle(igneous.plutons(), FTFTranslationKeys.GUI_BUTTON_PLUTONS,
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withPlutons(value)));
        this.addToggle(igneous.diapirs(), FTFTranslationKeys.GUI_BUTTON_DIAPIRS,
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withDiapirs(value)));
        this.addToggle(igneous.sills(), FTFTranslationKeys.GUI_BUTTON_SILLS,
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withSills(value)));
        this.addToggle(igneous.regionalHistory(), FTFTranslationKeys.GUI_BUTTON_REGIONAL_HISTORY,
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withRegionalHistory(value)));
        this.addToggle(igneous.volcanicSystems(), FTFTranslationKeys.GUI_BUTTON_VOLCANIC_SYSTEMS,
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withVolcanicSystems(value)));
        this.addToggle(igneous.xenoliths(), FTFTranslationKeys.GUI_BUTTON_XENOLITHS,
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withXenoliths(value)));
        this.addToggle(settings.geology.unconformities(), FTFTranslationKeys.GUI_BUTTON_UNCONFORMITIES,
            value -> settings.geology = settings.geology.withUnconformities(value));
        this.addSlider(layers.bedThicknessScale(), Layers.MIN_BED_SCALE, Layers.MAX_BED_SCALE,
            FTFTranslationKeys.GUI_SLIDER_BED_THICKNESS, value ->
                settings.geology = settings.geology.withLayers(settings.geology.layers().withBedThicknessScale(value)));
        this.addSlider(layers.contrastFrequency(), 0, 1, FTFTranslationKeys.GUI_SLIDER_CONTRAST_FREQUENCY, value ->
            settings.geology = settings.geology.withLayers(settings.geology.layers().withContrastFrequency(value)));
        this.addSlider(layers.contrastThickness(), 0, Layers.MAX_CONTRAST_THICKNESS,
            FTFTranslationKeys.GUI_SLIDER_CONTRAST_THICKNESS, value ->
                settings.geology = settings.geology.withLayers(settings.geology.layers().withContrastThickness(value)));
        this.addSlider(layers.gravelThickness(), 0, Layers.MAX_GRAVEL_THICKNESS,
            FTFTranslationKeys.GUI_SLIDER_GRAVEL_THICKNESS, value ->
                settings.geology = settings.geology.withLayers(settings.geology.layers().withGravelThickness(value)));
        this.addSlider(layers.lensThickness(), 0, Layers.MAX_LENS_THICKNESS, FTFTranslationKeys.GUI_SLIDER_LENS_THICKNESS,
            value -> settings.geology = settings.geology.withLayers(settings.geology.layers().withLensThickness(value)));

        var spanSlider = PresetWidgets.createIntSlider(this.span, 64, 2048, FTFTranslationKeys.GUI_SLIDER_STRATA_PREVIEW_SPAN,
            (slider, value) -> {
                this.span = (int) slider.scaleValue(value);
                return value;
            });
        this.placePreviewSlider(spanSlider, x, top + 24, width);
        var world = preset.world().properties;
        if (this.centerY == null) {
            this.centerY = Math.clamp(world.seaLevel + 40, -world.worldDepth, world.worldHeight - 1);
        }
        var elevationSlider = PresetWidgets.createIntSlider(this.centerY, -world.worldDepth, world.worldHeight - 1,
            FTFTranslationKeys.GUI_SLIDER_STRATA_PREVIEW_Y, (slider, value) -> {
                this.centerY = (int) slider.scaleValue(value);
                return value;
            });
        this.placePreviewSlider(elevationSlider, x, top + 48, width);

        int previewY = top + 74;
        int height = Math.max(16, Math.min(width * 2 / 3, this.screen.height - previewY - 56));
        this.preview = new StrataPreview(preset, this.screen.getSettings().options().seed(),
            () -> this.span, () -> this.centerY, () -> this.slice, x, previewY, width, height);
        this.screen.addWidgetToScreen(this.preview);
        this.screen.addWidgetToScreen(Button.builder(Component.translatable(FTFTranslationKeys.GUI_BUTTON_NEXT_STRATA_SLICE),
            button -> {
                this.slice = StrataPreview.nextSlice(this.slice, settings.geology);
                var focus = this.preview.focusForSlice(this.slice);
                if (focus != null) {
                    this.span = StrataPreview.focusedWidth(this.slice);
                    this.centerY = focus.y();
                    spanSlider.setValue(spanSlider.getSliderValue(this.span));
                    elevationSlider.setValue(elevationSlider.getSliderValue(this.centerY));
                }
            }).bounds(x, top, width, 20).tooltip(Tooltips.create(FTFTranslationKeys.GUI_BUTTON_NEXT_STRATA_SLICE)).build());
    }

    private void placePreviewSlider(Slider slider, int x, int y, int width) {
        slider.setX(x);
        slider.setY(y);
        slider.setWidth(width);
        slider.setHeight(20);
        this.screen.addWidgetToScreen(slider);
    }

    private void addToggle(boolean initial, String key, Consumer<Boolean> setter) {
        this.left.addWidget(PresetWidgets.createToggle(initial, key, (button, value) -> {
            setter.accept(value);
            this.regenerate();
        }));
    }

    private void addSlider(float initial, float min, float max, String key, Consumer<Float> setter) {
        this.left.addWidget(PresetWidgets.createFloatSlider(initial, min, max, key, (slider, value) -> {
            setter.accept((float) slider.scaleValue(value));
            this.regenerate();
            return value;
        }));
    }

    private void closePreview() {
        if (this.preview != null) {
            this.preview.close();
            this.preview = null;
        }
    }

    @Override
    public void onCancel() {
        this.closePreview();
        super.onCancel();
    }

    @Override
    public Component title() {
        return Component.translatable(FTFTranslationKeys.GUI_STRATA_SETTINGS_TITLE);
    }

    @Override
    public Optional<Page> previous() {
        return this.draft == null ? Optional.of(new ErosionFilterSettingsPage(this.screen)) : Optional.empty();
    }

    @Override
    public Optional<Page> next() {
        return this.draft == null ? Optional.of(new MiscellaneousPage(this.screen)) : Optional.empty();
    }

    @Override
    public SaveResult onSave() {
        if (this.draft == null) {
            return super.onSave();
        }
        try {
            return this.screen.applyPreset(this.draft, this.draft.presentation().presetName);
        } catch (IOException exception) {
            return this.screen.reportPresetApplyFailure(exception);
        }
    }
}
