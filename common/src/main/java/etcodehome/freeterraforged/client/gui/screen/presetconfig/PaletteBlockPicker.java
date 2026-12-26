package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import etcodehome.freeterraforged.data.worldgen.preset.settings.RegionalPalette;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

final class PaletteBlockPicker extends Screen {
    private final Screen parent;
    private final Consumer<ResourceLocation> select;
    private final List<Entry> available;
    private final List<Button> rows = new ArrayList<>();
    private String query = "";
    private int page, pageSize;
    private Button previous, next;

    PaletteBlockPicker(Screen parent, RegionalPalette.Role role, Consumer<ResourceLocation> select) {
        super(RegionalPalettesScreen.label("picker"));
        this.parent = parent;
        this.select = select;
        this.available = BuiltInRegistries.BLOCK.keySet().stream()
            .map(id -> new Entry(id, BuiltInRegistries.BLOCK.get(id)))
            .filter(entry -> RegionalPalette.resolve(entry.id(), role) != null)
            .sorted(Comparator.comparing(entry -> entry.id().toString()))
            .toList();
    }

    @Override
    protected void init() {
        int width = Math.min(this.width - 24, 430);
        int x = (this.width - width) / 2;
        var search = new EditBox(this.font, x, 25, width, 20, RegionalPalettesScreen.label("search"));
        search.setHint(RegionalPalettesScreen.label("search"));
        search.setValue(this.query);
        this.addRenderableWidget(search);
        int footer = this.height - 24;
        this.pageSize = Math.max(1, (footer - 47) / 20);
        this.rows.clear();
        for (int row = 0; row < this.pageSize; row++) {
            int index = row;
            this.rows.add(this.addRenderableWidget(Button.builder(Component.empty(), button -> this.pick(index))
                .bounds(x, 48 + 20 * row, width, 18).build()));
        }
        int center = this.width / 2;
        this.previous = this.addRenderableWidget(Button.builder(Component.literal("<"), button -> {
            this.page--;
            this.updateRows();
        }).bounds(center - 116, footer, 65, 20).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
            .bounds(center - 45, footer, 90, 20).build());
        this.next = this.addRenderableWidget(Button.builder(Component.literal(">"), button -> {
            this.page++;
            this.updateRows();
        }).bounds(center + 51, footer, 65, 20).build());
        search.setResponder(text -> {
            this.query = text;
            this.page = 0;
            this.updateRows();
        });
        this.setInitialFocus(search);
        this.updateRows();
    }

    private List<Entry> results = List.of();

    private void updateRows() {
        String term = this.query.strip().toLowerCase(Locale.ROOT);
        this.results = this.available.stream().filter(entry ->
            entry.id().toString().contains(term) || entry.block().getName().getString().toLowerCase(Locale.ROOT).contains(term)
        ).toList();
        this.page = Math.clamp(this.page, 0, Math.max(0, (this.results.size() - 1) / this.pageSize));
        for (int row = 0; row < this.rows.size(); row++) {
            var button = this.rows.get(row);
            int index = this.page * this.pageSize + row;
            button.visible = index < this.results.size();
            if (button.visible) {
                var entry = this.results.get(index);
                button.setMessage(entry.block().getName());
                button.setTooltip(Tooltip.create(Component.literal(entry.id().toString())));
            }
        }
        this.previous.active = this.page > 0;
        this.next.active = (this.page + 1) * this.pageSize < this.results.size();
    }

    private void pick(int row) {
        this.select.accept(this.results.get(this.page * this.pageSize + row).id());
        this.onClose();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics, mouseX, mouseY, partialTick);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 9, 0xFFFFFF);
        if (this.results.isEmpty()) {
            graphics.drawCenteredString(this.font, RegionalPalettesScreen.label("empty"), this.width / 2, 52, 0xCCCCCC);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(this.parent);
    }

    private record Entry(ResourceLocation id, Block block) {}
}
