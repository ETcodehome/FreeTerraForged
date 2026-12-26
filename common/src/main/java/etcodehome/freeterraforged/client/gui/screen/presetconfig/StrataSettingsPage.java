package etcodehome.freeterraforged.client.gui.screen.presetconfig;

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

        this.addToggle(settings.strataDecorator, "freeterraforged.gui.button.strataDecorator",
            value -> settings.strataDecorator = value);
        this.addToggle(settings.structuredStrata, "freeterraforged.gui.button.structuredStrata",
            value -> settings.structuredStrata = value);
        this.addToggle(settings.oreCompatibleStoneOnly, "freeterraforged.gui.button.oreCompatibleStoneOnly",
            value -> settings.oreCompatibleStoneOnly = value);
        this.left.addWidget(Button.builder(RegionalPalettesScreen.label("title"), button -> {
            this.closePreview();
            Minecraft.getInstance().setScreen(new RegionalPalettesScreen(this.screen, preset,
                this.screen.getSettings().options().seed(), geology -> settings.geology = geology));
        }).size(150, 20).build());
        this.addSlider(decoration.cliffAccents(), 0, 1, "freeterraforged.gui.slider.cliffAccents", value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withCliffAccents(value)));
        this.addSlider(decoration.regionalBeds(), 0, 1, "freeterraforged.gui.slider.regionalBeds", value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withRegionalBeds(value)));
        this.addSlider(decoration.terrainPalettes(), 0, 1, "freeterraforged.gui.slider.terrainPalettes", value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withTerrainPalettes(value)));
        this.left.addWidget(PresetWidgets.createIntSlider(decoration.mesaDepth(), 0, Decoration.MAX_MESA_DEPTH,
            "freeterraforged.gui.slider.mesaDepth", (slider, value) -> {
                settings.geology = settings.geology.withDecoration(settings.geology.decoration().withMesaDepth((int) slider.scaleValue(value)));
                this.regenerate();
                return value;
            }));
        this.addSlider(outcrops.weathering(), 0, 1, "freeterraforged.gui.slider.beddingWeathering", value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withOutcrops(
                settings.geology.decoration().outcrops().withWeathering(value))));
        this.addSlider(outcrops.creviceShading(), 0, 1, "freeterraforged.gui.slider.creviceShading", value ->
            settings.geology = settings.geology.withDecoration(settings.geology.decoration().withOutcrops(
                settings.geology.decoration().outcrops().withCreviceShading(value))));
        this.left.addWidget(PresetWidgets.createIntSlider(settings.strataRegionSize, 50, 1000,
            "freeterraforged.gui.slider.strataRegionSize", (slider, value) -> {
                settings.strataRegionSize = (int) slider.scaleValue(value);
                this.regenerate();
                return value;
            }));
        this.addSlider(settings.geologicalTilt, 0, 1, "freeterraforged.gui.slider.geologicalTilt",
            value -> settings.geologicalTilt = value);
        this.addSlider(settings.geologicalFolding, 0, 2, "freeterraforged.gui.slider.geologicalFolding",
            value -> settings.geologicalFolding = value);
        this.addSlider(settings.geology.faultThrow(), 0, 96, "freeterraforged.gui.slider.faultThrow",
            value -> settings.geology = settings.geology.withFaultThrow(value));
        this.addToggle(settings.geology.intrusions(), "freeterraforged.gui.button.geologicalIntrusions",
            value -> settings.geology = settings.geology.withIntrusions(value));
        this.addToggle(igneous.plutons(), "freeterraforged.gui.button.plutons",
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withPlutons(value)));
        this.addToggle(igneous.diapirs(), "freeterraforged.gui.button.diapirs",
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withDiapirs(value)));
        this.addToggle(igneous.sills(), "freeterraforged.gui.button.sills",
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withSills(value)));
        this.addToggle(igneous.regionalHistory(), "freeterraforged.gui.button.regional_history",
            value -> settings.geology = settings.geology.withIgneous(settings.geology.igneous().withRegionalHistory(value)));
        this.addToggle(settings.geology.unconformities(), "freeterraforged.gui.button.unconformities",
            value -> settings.geology = settings.geology.withUnconformities(value));
        this.addSlider(layers.bedThicknessScale(), Layers.MIN_BED_SCALE, Layers.MAX_BED_SCALE,
            "freeterraforged.gui.slider.bedThickness", value ->
                settings.geology = settings.geology.withLayers(settings.geology.layers().withBedThicknessScale(value)));
        this.addSlider(layers.contrastFrequency(), 0, 1, "freeterraforged.gui.slider.contrastFrequency", value ->
            settings.geology = settings.geology.withLayers(settings.geology.layers().withContrastFrequency(value)));
        this.addSlider(layers.contrastThickness(), 0, Layers.MAX_CONTRAST_THICKNESS,
            "freeterraforged.gui.slider.contrastThickness", value ->
                settings.geology = settings.geology.withLayers(settings.geology.layers().withContrastThickness(value)));
        this.addSlider(layers.gravelThickness(), 0, Layers.MAX_GRAVEL_THICKNESS,
            "freeterraforged.gui.slider.gravelThickness", value ->
                settings.geology = settings.geology.withLayers(settings.geology.layers().withGravelThickness(value)));
        this.addSlider(layers.lensThickness(), 0, Layers.MAX_LENS_THICKNESS, "freeterraforged.gui.slider.lensThickness",
            value -> settings.geology = settings.geology.withLayers(settings.geology.layers().withLensThickness(value)));

        var spanSlider = PresetWidgets.createIntSlider(this.span, 64, 2048, "freeterraforged.gui.slider.strataPreviewSpan",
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
            "freeterraforged.gui.slider.strataPreviewY", (slider, value) -> {
                this.centerY = (int) slider.scaleValue(value);
                return value;
            });
        this.placePreviewSlider(elevationSlider, x, top + 48, width);

        int previewY = top + 74;
        int height = Math.max(16, Math.min(width * 2 / 3, this.screen.height - previewY - 56));
        this.preview = new StrataPreview(preset, this.screen.getSettings().options().seed(),
            () -> this.span, () -> this.centerY, () -> this.slice, x, previewY, width, height);
        this.screen.addWidgetToScreen(this.preview);
        this.screen.addWidgetToScreen(Button.builder(Component.translatable("freeterraforged.gui.button.nextStrataSlice"),
            button -> {
                this.slice = StrataPreview.nextSlice(this.slice, settings.geology);
                var focus = this.preview.focusForSlice(this.slice);
                if (focus != null) {
                    this.span = StrataPreview.IMAGE_WIDTH;
                    this.centerY = focus.y();
                    spanSlider.setNormalizedValue(spanSlider.getSliderValue(this.span));
                    elevationSlider.setNormalizedValue(elevationSlider.getSliderValue(this.centerY));
                }
            }).bounds(x, top, width, 20).tooltip(Tooltips.create("freeterraforged.gui.button.nextStrataSlice")).build());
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
        return Component.translatable("freeterraforged.gui.strataSettings.title");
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
