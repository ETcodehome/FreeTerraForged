package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import etcodehome.freeterraforged.world.worldgen.search.BiomeSearchTarget;
import etcodehome.freeterraforged.world.worldgen.search.TerrainSearchTargets;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** Shared native input controls and command grammar for FTF preview navigation. */
final class PreviewNavigation implements PreviewSearchSession.NavigationView {
    private static final String KEY = "freeterraforged.gui.preset_preview.";
	private static final int BUTTON_WIDTH = 20;
    private static final int GAP = 4;
	private static final ResourceLocation SEARCH_ICON = ResourceLocation.withDefaultNamespace("icon/search");

    private final Handler handler;
	private final Context context;
	private final BooleanSupplier previewUpdating;
    private final EditBox input;
    private final Button submit;
	private final PreviewNavigationSuggestions suggestions;
    private final Component help;
	private final Tooltip searchTooltip;
	private final Tooltip updatingTooltip;
	private boolean lastBlockedByUpdate;
	private boolean suppressingResponder;

	static PreviewNavigation forPresetEditor(
		Font font,
		int x,
		int width,
		IntSupplier screenWidth,
		ColumnLayout layout,
		Supplier<RegistryAccess> registries,
		BooleanSupplier previewUpdating,
		Handler handler
	) {
        return new PreviewNavigation(
            font,
            x,
            layout.navigationY(),
            width,
            screenWidth,
			Context.PRESET_EDITOR,
			registries,
			previewUpdating,
            handler
        );
    }

	static PreviewNavigation forInWorldPreview(
		Font font,
		int x,
		int width,
		IntSupplier screenWidth,
		ColumnLayout layout,
		Supplier<RegistryAccess> registries,
		BooleanSupplier previewUpdating,
		Handler handler
	) {
		return new PreviewNavigation(
			font,
			x,
			layout.navigationY(),
			width,
			screenWidth,
			Context.IN_WORLD,
			registries,
			previewUpdating,
			handler
		);
	}

	private PreviewNavigation(
		Font font,
		int x,
		int y,
		int width,
		IntSupplier screenWidth,
		Context context,
		Supplier<RegistryAccess> registries,
		BooleanSupplier previewUpdating,
		Handler handler
	) {
        this.handler = handler;
		this.context = context;
		this.previewUpdating = previewUpdating;
		this.help = Component.translatable(KEY + (context == Context.IN_WORLD ? "navigation_help" : "editor_navigation_help"));
		Component search = Component.translatable(KEY + "search");
		this.searchTooltip = Tooltip.create(search);
		this.updatingTooltip = Tooltip.create(Component.translatable(KEY + "search_updating"));

        int inputWidth = Math.max(20, width - BUTTON_WIDTH - GAP);
        this.input = new EditBox(
            font, x, y, inputWidth, 20,
            Component.translatable(KEY + "navigation")
        ) {
            @Override
            public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
				if (PreviewNavigation.this.suggestions.handleInputKey(keyCode)) {
					return true;
				}
                if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
					if (canSubmitSearch(PreviewNavigation.this.isBlockedByPreviewUpdate())) {
						PreviewNavigation.this.submit();
					}
                    return true;
                }
				boolean handled = super.keyPressed(keyCode, scanCode, modifiers);
				PreviewNavigation.this.suggestions.refresh();
				return handled;
            }

			@Override
			public boolean mouseClicked(double mouseX, double mouseY, int button) {
				boolean handled = super.mouseClicked(mouseX, mouseY, button);
				PreviewNavigation.this.suggestions.refresh();
				return handled;
			}

			@Override
			public void setFocused(boolean focused) {
				super.setFocused(focused);
				if (PreviewNavigation.this.suggestions != null) {
					if (focused) {
						PreviewNavigation.this.suggestions.refresh();
					} else if (!PreviewNavigation.this.suggestions.isFocused()
						&& !PreviewNavigation.this.suggestions.isKeepingOpen()) {
						PreviewNavigation.this.suggestions.hide();
					}
				}
			}
        };
		this.input.setHint(ellipsize(
			font,
			Component.translatable(KEY + "short_hint"),
			inputWidth - 8
		));
		this.input.setTooltip(Tooltip.create(this.help));
        this.input.setMaxLength(128);
		this.suggestions = new PreviewNavigationSuggestions(
			font, this.input, context, registries, screenWidth, this::submit
		);
        this.input.setResponder(ignored -> {
            if (this.suppressingResponder) {
                return;
            }
            this.input.setTextColor(0xFFFFFF);
			this.input.setTooltip(Tooltip.create(this.help));
            this.handler.edited();
			this.suggestions.refresh();
        });
		this.submit = new SearchButton(
			x + inputWidth + GAP,
			y,
			search,
			ignored -> this.submit()
		);
		this.lastBlockedByUpdate = this.isBlockedByPreviewUpdate();
		this.submit.active = !this.lastBlockedByUpdate;
		this.submit.setTooltip(this.lastBlockedByUpdate ? this.updatingTooltip : this.searchTooltip);
    }

	boolean isBlockedByPreviewUpdate() {
		return this.previewUpdating.getAsBoolean();
	}

	static boolean canSubmitSearch(boolean previewUpdating) {
		return !previewUpdating;
	}

	void syncSubmissionState() {
		boolean blocked = this.isBlockedByPreviewUpdate();
		this.submit.active = !blocked;
		if (blocked != this.lastBlockedByUpdate) {
			this.lastBlockedByUpdate = blocked;
			this.submit.setTooltip(blocked ? this.updatingTooltip : this.searchTooltip);
		}
	}

    EditBox input() {
        return this.input;
    }

    Button submitButton() {
        return this.submit;
    }

	static final int OBSCURED_MOUSE_COORD = -1_000_000;

	PreviewNavigationSuggestions suggestionsWidget() {
		return this.suggestions;
	}

	boolean coversPoint(double mouseX, double mouseY) {
		return this.suggestions.coversPoint(mouseX, mouseY);
	}

	boolean shouldSuppressTooltip(double mouseX, double mouseY, boolean focusOverride) {
		return shouldSuppressTooltip(
			this.suggestions.visible,
			this.suggestions.coversPoint(mouseX, mouseY),
			this.input.isMouseOver(mouseX, mouseY),
			focusOverride
		);
	}

	static boolean shouldSuppressTooltip(
		boolean suggestionsVisible,
		boolean overSuggestions,
		boolean overInput,
		boolean focusOverride
	) {
		if (!suggestionsVisible) {
			return false;
		}
		if (overSuggestions) {
			return true;
		}
		return focusOverride && !overInput;
	}

	void renderSuggestions(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		this.suggestions.render(graphics, mouseX, mouseY, partialTick);
	}

	boolean mouseClicked(Screen screen, double mouseX, double mouseY, int button) {
		if (this.suggestions.mouseClicked(mouseX, mouseY, button)) {
			screen.setFocused(this.suggestions);
			if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
				screen.setDragging(true);
			}
			return true;
		}
		if (this.suggestions.dismissIfOutside(mouseX, mouseY)
			&& (screen.getFocused() == this.input || screen.getFocused() == this.suggestions)) {
			screen.clearFocus();
		}
		return false;
	}

	boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		return this.suggestions.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

    void clearFeedback() {
		this.input.setTextColor(0xFFFFFF);
		this.input.setTooltip(Tooltip.create(this.help));
	}

	@Override
	public void restoreSearchState(String query, PreviewSearchSession.FeedbackKind kind, @Nullable Component failure) {
		this.suppressingResponder = true;
		try {
			this.input.setValue(query == null ? "" : query);
			this.input.moveCursorToEnd(false);
			this.suggestions.hide();
		} finally {
			this.suppressingResponder = false;
		}
		this.applySearchFeedback(kind, failure);
	}

	@Override
	public void applySearchFeedback(PreviewSearchSession.FeedbackKind kind, @Nullable Component failure) {
		switch (kind) {
			case NONE -> this.clearFeedback();
			case PENDING -> this.pending();
			case SUCCEEDED -> this.succeeded();
			case SEARCH_SUCCEEDED -> this.searchSucceeded();
			case FAILED -> {
				if (failure != null && !failure.getString().isEmpty()) {
					this.failed(failure);
				} else {
					this.failed();
				}
			}
		}
	}

    void pending() {
		this.feedback(0xFFFF55, "search_pending");
    }

    void succeeded() {
		this.feedback(0x55FF55, "search_succeeded");
    }

	void searchSucceeded() {
		if (this.context == Context.PRESET_EDITOR) {
			this.feedback(0x55FF55, "search_spawn_selected");
		} else {
			this.succeeded();
		}
	}

    void failed() {
		this.feedback(0xFF5555, "search_failed");
	}

	void failed(Component status) {
		this.input.setTextColor(0xFF5555);
		this.input.setTooltip(Tooltip.create(Component.empty().append(status).append("\n").append(this.help)));
	}

	private void feedback(int color, String key) {
		this.input.setTextColor(color);
		Component status = Component.translatable(KEY + key);
		this.input.setTooltip(Tooltip.create(Component.empty().append(status).append("\n").append(this.help)));
    }

	private static Component ellipsize(Font font, Component text, int maxWidth) {
		String value = text.getString();
		if (font.width(value) <= maxWidth) {
			return text;
		}
		String ellipsis = "…";
		return Component.literal(
			font.plainSubstrByWidth(value, Math.max(0, maxWidth - font.width(ellipsis))) + ellipsis
		);
	}

	private final class SearchButton extends Button {
		private SearchButton(int x, int y, Component message, OnPress onPress) {
			super(x, y, BUTTON_WIDTH, 20, message, onPress, DEFAULT_NARRATION);
		}

		@Override
		protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
			PreviewNavigation.this.syncSubmissionState();
			super.renderWidget(graphics, mouseX, mouseY, partialTick);
			if (!this.active) {
				graphics.setColor(0.5F, 0.5F, 0.5F, 0.65F);
			}
			graphics.blitSprite(SEARCH_ICON, this.getX() + 4, this.getY() + 4, 12, 12);
			if (!this.active) {
				graphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
			}
		}

		@Override
		public void renderString(GuiGraphics graphics, Font font, int color) {
			// The native search sprite is the visible label. The component remains available to narration.
		}
	}

    private void submit() {
		this.syncSubmissionState();
		if (!canSubmitSearch(this.isBlockedByPreviewUpdate())) {
			return;
		}
        String value = this.input.getValue().trim();
		this.suggestions.hide();
		if (this.context.supportsHere() && value.equalsIgnoreCase("here")) {
            this.handler.here();
            return;
        }
		if (this.context.supportsSpawn() && value.equalsIgnoreCase("spawn")) {
            this.handler.spawn();
            return;
        }

        String[] operation = value.split("\\s+", 2);
        if (operation.length == 2 && operation[0].equalsIgnoreCase("terrain")) {
			String target = operation[1].trim();
			if (TerrainSearchTargets.get(target) == null) {
				this.reject(Component.translatable(KEY + "result.terrain.invalid", target));
				return;
			}
			this.handler.terrain(target);
            return;
        }
        if (operation.length == 2 && operation[0].equalsIgnoreCase("biome")) {
			String target = operation[1].trim();
			try {
				BiomeSearchTarget.parse(target);
			} catch (IllegalArgumentException invalid) {
				this.reject(Component.translatable(KEY + "result.biome.invalid", target));
				return;
			}
			this.handler.biome(target);
            return;
        }

        String[] coordinates = value.replace(',', ' ').trim().split("\\s+");
        if (coordinates.length == 2) {
            try {
                this.handler.coordinates(Integer.parseInt(coordinates[0]), Integer.parseInt(coordinates[1]));
                return;
            } catch (NumberFormatException ignored) {
            }
        }
		this.reject(Component.translatable(KEY + (this.context == Context.IN_WORLD ? "invalid_navigation" : "editor_invalid_navigation")));
    }

	private void reject(Component reason) {
		this.failed(reason);
		this.handler.invalid(reason);
	}

    interface Handler {
        default void edited() {
        }

        default void here() {
        }

		default void spawn() {
		}

        void coordinates(int x, int z);

        void terrain(String name);

        void biome(String id);

		default void invalid(Component reason) {
        }
    }

	enum Context {
		PRESET_EDITOR(false, false),
		IN_WORLD(true, true);

		private final boolean supportsHere;
		private final boolean supportsSpawn;

		Context(boolean supportsHere, boolean supportsSpawn) {
			this.supportsHere = supportsHere;
			this.supportsSpawn = supportsSpawn;
		}

		boolean supportsHere() {
			return this.supportsHere;
		}

		boolean supportsSpawn() {
			return this.supportsSpawn;
		}
	}

    record ColumnLayout(int navigationY, int zoomY, int modeY, int previewY) {
        private static final int ROW_STEP = 24;

        static ColumnLayout fromTop(int top) {
            return new ColumnLayout(top, top + ROW_STEP, top + ROW_STEP * 2, top + ROW_STEP * 3);
        }
    }
}
