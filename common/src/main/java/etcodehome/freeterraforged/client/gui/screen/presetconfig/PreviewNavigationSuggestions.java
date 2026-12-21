package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.lwjgl.glfw.GLFW;

import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;

import etcodehome.freeterraforged.world.worldgen.search.BiomeSearchTarget;
import etcodehome.freeterraforged.world.worldgen.search.TerrainSearchTargets;
import net.minecraft.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** Brigadier-backed completion popup for the preview navigation grammar. */
final class PreviewNavigationSuggestions extends AbstractWidget {
	static final int ROW_HEIGHT = 12;
	static final int MAX_VISIBLE = 7;
	private static final int BORDER = 1;
	private static final int TEXT_PADDING = 3;
	private static final int SCROLLBAR_WIDTH = 3;
	private static final int SCROLLBAR_MARGIN = 2;
	private static final int MIN_THUMB_HEIGHT = 10;
	private static final int SCREEN_MARGIN = 4;
	private static final int FOREGROUND_DEPTH = 400;

	private final Font font;
	private final EditBox input;
	private final PreviewNavigation.Context context;
	private final Supplier<RegistryAccess> registries;
	private final IntSupplier screenWidth;
	private final Runnable onResolvedSelection;
	private final ListState state = new ListState(MAX_VISIBLE);
	private List<Suggestion> matches = List.of();
	private boolean draggingScrollbar;
	private boolean keepOpenOnFocus;
	private long scrollAnimationStartMillis;

	PreviewNavigationSuggestions(
		Font font,
		EditBox input,
		PreviewNavigation.Context context,
		Supplier<RegistryAccess> registries,
		IntSupplier screenWidth,
		Runnable onResolvedSelection
	) {
		super(
			input.getX(), input.getBottom(), input.getWidth(), 0,
			Component.translatableWithFallback(
				"freeterraforged.gui.preset_preview.suggestions", "Preview navigation suggestions"
			)
		);
		this.font = font;
		this.input = input;
		this.context = context;
		this.registries = registries;
		this.screenWidth = screenWidth;
		this.onResolvedSelection = onResolvedSelection;
		this.visible = false;
	}

	void refresh() {
		if (!this.input.isFocused()) {
			this.hide();
			return;
		}
		String value = this.input.getValue();
		int cursor = this.input.getCursorPosition();
		List<Suggestion> nextMatches = this.findMatches(value, cursor).getList();
		boolean sameList = this.visible && sameSuggestionTexts(this.matches, nextMatches);
		this.matches = nextMatches;
		if (this.matches.isEmpty()) {
			this.hide();
			return;
		}
		if (sameList) {
			this.state.keepWindow(this.matches.size());
		} else {
			this.state.reset(this.matches.size());
			this.draggingScrollbar = false;
			this.scrollAnimationStartMillis = Util.getMillis();
		}
		this.visible = true;
		this.updateBounds();
	}

	void hide() {
		this.visible = false;
		this.matches = List.of();
		this.state.reset(0);
		this.draggingScrollbar = false;
		this.keepOpenOnFocus = false;
		this.setHeight(0);
	}

	boolean isKeepingOpen() {
		return this.keepOpenOnFocus || this.draggingScrollbar;
	}

	boolean coversPoint(double mouseX, double mouseY) {
		return this.visible && this.isMouseOver(mouseX, mouseY);
	}

	boolean dismissIfOutside(double mouseX, double mouseY) {
		if (!this.visible || this.input.isMouseOver(mouseX, mouseY) || this.isMouseOver(mouseX, mouseY)) {
			return false;
		}
		this.hide();
		return true;
	}

	boolean handleInputKey(int keyCode) {
		if (!this.visible) {
			return false;
		}
		switch (keyCode) {
			case GLFW.GLFW_KEY_UP -> {
				this.state.moveSelection(-1);
				return true;
			}
			case GLFW.GLFW_KEY_DOWN -> {
				this.state.moveSelection(1);
				return true;
			}
			case GLFW.GLFW_KEY_TAB -> {
				String completed = this.applySelected();
				if (completed != null && !isResolvedSelection(completed, this.context)) {
					this.refresh();
				} else {
					this.hide();
				}
				return true;
			}
			case GLFW.GLFW_KEY_ESCAPE -> {
				this.hide();
				return true;
			}
			default -> {
				return false;
			}
		}
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		if (this.handleInputKey(keyCode)) {
			return true;
		}
		return this.input.keyPressed(keyCode, scanCode, modifiers);
	}

	@Override
	public void setFocused(boolean focused) {
		super.setFocused(focused);
		this.input.setFocused(focused);
		if (focused) {
			if (this.keepOpenOnFocus) {
				this.keepOpenOnFocus = false;
			} else {
				// A mouse completion transfers Screen focus to this popup after onClick.
				// Keep subsequent typing routed to the edit box without reopening the completed row.
				this.hide();
			}
		}
	}

	@Override
	public boolean charTyped(char codePoint, int modifiers) {
		return this.input.charTyped(codePoint, modifiers);
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (!this.visible || scrollY == 0.0D || this.matches.isEmpty()) {
			return false;
		}
		boolean overPopup = this.isMouseOver(mouseX, mouseY);
		if (!overPopup && !this.input.isMouseOver(mouseX, mouseY)) {
			return false;
		}
		int hoveredRow = overPopup ? this.rowAt(mouseX, mouseY) : -1;
		this.state.onScroll(scrollY, overPopup, hoveredRow);
		return true;
	}

	@Override
	public void onClick(double mouseX, double mouseY) {
		if (this.isOverScrollbar(mouseX, mouseY)) {
			this.draggingScrollbar = true;
			this.keepOpenOnFocus = true;
			this.scrollFromMouseY(mouseY);
			return;
		}
		int row = this.rowAt(mouseX, mouseY);
		if (row >= 0) {
			int index = this.state.firstVisible() + row;
			if (index >= 0 && index < this.matches.size()) {
				this.draggingScrollbar = false;
				this.state.setSelected(index);
				String completed = this.applySelected();
				if (completed != null && isResolvedSelection(completed, this.context)) {
					this.keepOpenOnFocus = false;
					this.hide();
					this.input.setFocused(true);
					this.onResolvedSelection.run();
				} else {
					this.keepOpenOnFocus = true;
					this.input.setFocused(true);
					this.refresh();
				}
				return;
			}
		}
		this.draggingScrollbar = false;
		this.keepOpenOnFocus = true;
	}

	@Override
	protected void onDrag(double mouseX, double mouseY, double dragX, double dragY) {
		if (this.draggingScrollbar && this.visible && this.state.isScrollable()) {
			this.scrollFromMouseY(mouseY);
		}
	}

	@Override
	public void onRelease(double mouseX, double mouseY) {
		this.draggingScrollbar = false;
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		int visibleCount = this.state.visibleCount();
		if (visibleCount <= 0) {
			return;
		}

		this.state.onMouseRender(mouseX, mouseY, this.rowAt(mouseX, mouseY));

		boolean scrollable = this.state.isScrollable();
		int bottom = this.getY() + visibleCount * ROW_HEIGHT + BORDER * 2;
		int trackRight = this.getRight() - BORDER - 1;
		int trackLeft = trackRight - SCROLLBAR_WIDTH;
		int highlightRight = scrollable ? trackLeft - 1 : this.getRight() - BORDER;
		int textLeft = this.getX() + TEXT_PADDING;
		int textRight = scrollable ? trackLeft - SCROLLBAR_MARGIN : this.getRight() - TEXT_PADDING;
		int textAreaWidth = Math.max(0, textRight - textLeft);
		long elapsedMillis = Util.getMillis() - this.scrollAnimationStartMillis;

		graphics.pose().pushPose();
		graphics.pose().translate(0.0F, 0.0F, FOREGROUND_DEPTH);
		try {
			graphics.fill(this.getX(), this.getY(), this.getRight(), bottom, 0xFF000000);
			graphics.renderOutline(this.getX(), this.getY(), this.getWidth(), bottom - this.getY(), 0xFF808080);
			for (int row = 0; row < visibleCount; row++) {
				int index = this.state.firstVisible() + row;
				int rowY = this.getY() + BORDER + row * ROW_HEIGHT;
				boolean selected = index == this.state.selected();
				if (selected) {
					graphics.fill(
						this.getX() + BORDER, rowY, highlightRight, rowY + ROW_HEIGHT, 0xFFAAAAAA
					);
				}
				String fullText = this.matches.get(index).getText();
				int textWidth = this.font.width(fullText);
				int textColor = selected ? 0xFF000000 : 0xFFFFFFFF;
				if (textWidth > textAreaWidth && textAreaWidth > 0) {
					int offset = computeMarqueeOffset(textWidth, textAreaWidth, elapsedMillis);
					graphics.enableScissor(textLeft, rowY, textRight, rowY + ROW_HEIGHT);
					graphics.drawString(this.font, fullText, textLeft - offset, rowY + 2, textColor, false);
					graphics.disableScissor();
				} else if (textAreaWidth > 0) {
					graphics.drawString(this.font, fullText, textLeft, rowY + 2, textColor, false);
				}
			}
			if (scrollable) {
				int trackTop = this.getY() + BORDER;
				int trackBottom = bottom - BORDER;
				int trackHeight = Math.max(1, trackBottom - trackTop);
				int thumbHeight = this.scrollbarThumbHeight(trackHeight, visibleCount);
				int thumbTravel = Math.max(0, trackHeight - thumbHeight);
				int maxFirstVisible = this.state.maxFirstVisible();
				int thumbTop = trackTop + (maxFirstVisible > 0
					? Math.round((float) thumbTravel * this.state.firstVisible() / maxFirstVisible)
					: 0);
				graphics.fill(trackLeft, trackTop, trackRight, trackBottom, 0xFF2A2A2A);
				boolean activeThumb = this.draggingScrollbar || this.isOverScrollbar(mouseX, mouseY);
				graphics.fill(trackLeft, thumbTop, trackRight, thumbTop + thumbHeight, activeThumb ? 0xFFE0E0E0 : 0xFFA0A0A0);
			}
		} finally {
			graphics.pose().popPose();
		}
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		output.add(NarratedElementType.TITLE, this.getMessage());
		if (!this.matches.isEmpty()) {
			output.add(NarratedElementType.POSITION, Component.literal(
				(this.state.selected() + 1) + " of " + this.matches.size()
			));
		}
	}

	private void updateBounds() {
		int longestTextWidth = 0;
		for (Suggestion suggestion : this.matches) {
			longestTextWidth = Math.max(longestTextWidth, this.font.width(suggestion.getText()));
		}
		PopupBounds bounds = computePopupBounds(
			this.input.getX(),
			this.input.getWidth(),
			this.screenWidth.getAsInt(),
			longestTextWidth,
			this.state.isScrollable()
		);
		this.setPosition(bounds.x(), this.input.getBottom());
		this.setWidth(bounds.width());
		this.setHeight(this.state.visibleCount() * ROW_HEIGHT + BORDER * 2);
	}

	private int rowAt(double mouseX, double mouseY) {
		if (!this.visible || this.matches.isEmpty()) {
			return -1;
		}
		int contentRight = this.state.isScrollable()
			? this.scrollbarHitLeft()
			: this.getRight() - BORDER;
		if (mouseX < this.getX() + BORDER || mouseX >= contentRight) {
			return -1;
		}
		double relativeY = mouseY - (this.getY() + BORDER);
		if (relativeY < 0.0D) {
			return -1;
		}
		int row = (int) (relativeY / ROW_HEIGHT);
		return row >= 0 && row < this.state.visibleCount() ? row : -1;
	}

	private int scrollbarHitLeft() {
		int trackLeft = this.getRight() - BORDER - 1 - SCROLLBAR_WIDTH;
		return trackLeft - SCROLLBAR_MARGIN;
	}

	private boolean isOverScrollbar(double mouseX, double mouseY) {
		if (!this.visible || !this.state.isScrollable()) {
			return false;
		}
		return mouseX >= this.scrollbarHitLeft()
			&& mouseX < this.getRight()
			&& mouseY >= this.getY()
			&& mouseY < this.getBottom();
	}

	private int scrollbarThumbHeight(int trackHeight, int visibleCount) {
		if (this.matches.isEmpty()) {
			return trackHeight;
		}
		return Math.min(trackHeight, Math.max(MIN_THUMB_HEIGHT, Math.round((float) trackHeight * visibleCount / this.matches.size())));
	}

	private void scrollFromMouseY(double mouseY) {
		int visibleCount = this.state.visibleCount();
		int trackTop = this.getY() + BORDER;
		int trackHeight = Math.max(1, visibleCount * ROW_HEIGHT);
		int thumbHeight = this.scrollbarThumbHeight(trackHeight, visibleCount);
		double travel = Math.max(1.0D, trackHeight - thumbHeight);
		double fraction = (mouseY - trackTop - thumbHeight / 2.0D) / travel;
		this.state.scrollToFraction(fraction);
	}

	private Suggestions findMatches(String value, int cursor) {
		String prefix = value.substring(0, Math.min(cursor, value.length()));
		int separator = prefix.indexOf(' ');
		if (separator < 0) {
			Stream<String> operations = Stream.of("terrain ", "biome ");
			if (this.context.supportsSpawn()) {
				operations = Stream.concat(Stream.of("spawn"), operations);
			}
			if (this.context.supportsHere()) {
				operations = Stream.concat(Stream.of("here"), operations);
			}
			return SharedSuggestionProvider.suggest(operations, new SuggestionsBuilder(prefix, 0)).join();
		}

		String operation = prefix.substring(0, separator);
		int argumentStart = separator + 1;
		while (argumentStart < prefix.length() && prefix.charAt(argumentStart) == ' ') {
			argumentStart++;
		}
		if (prefix.substring(argumentStart).contains(" ")) {
			return Suggestions.empty().join();
		}

		SuggestionsBuilder builder = new SuggestionsBuilder(prefix, argumentStart);
		if (operation.equalsIgnoreCase("terrain")) {
			return SharedSuggestionProvider.suggest(TerrainSearchTargets.names(), builder).join();
		}
		if (operation.equalsIgnoreCase("biome")) {
			var biomes = this.registries.get().lookupOrThrow(Registries.BIOME);
			return SharedSuggestionProvider.suggest(Stream.concat(
				biomes.listElementIds().map(key -> key.location().toString()),
				biomes.listTagIds().map(tag -> "#" + tag.location())
			), builder).join();
		}
		return Suggestions.empty().join();
	}

	private String applySelected() {
		if (this.matches.isEmpty()) {
			return null;
		}
		Suggestion suggestion = this.matches.get(this.state.selected());
		String completed = suggestion.apply(this.input.getValue());
		this.input.setValue(completed);
		this.input.setCursorPosition(completed.length());
		return completed;
	}

	static boolean isResolvedSelection(String value, PreviewNavigation.Context context) {
		if (value == null || value.isEmpty() || Character.isWhitespace(value.charAt(value.length() - 1))) {
			return false;
		}
		String trimmed = value.trim();
		if (context.supportsHere() && trimmed.equalsIgnoreCase("here")) {
			return true;
		}
		if (context.supportsSpawn() && trimmed.equalsIgnoreCase("spawn")) {
			return true;
		}
		String[] operation = trimmed.split("\\s+", 2);
		if (operation.length == 2 && operation[0].equalsIgnoreCase("terrain")) {
			return TerrainSearchTargets.get(operation[1].trim()) != null;
		}
		if (operation.length == 2 && operation[0].equalsIgnoreCase("biome")) {
			try {
				BiomeSearchTarget.parse(operation[1].trim());
				return true;
			} catch (IllegalArgumentException ignored) {
				return false;
			}
		}
		return false;
	}

	private static boolean sameSuggestionTexts(List<Suggestion> current, List<Suggestion> next) {
		if (current.size() != next.size()) {
			return false;
		}
		for (int i = 0; i < current.size(); i++) {
			if (!current.get(i).getText().equals(next.get(i).getText())) {
				return false;
			}
		}
		return true;
	}

	static PopupBounds computePopupBounds(
		int inputX,
		int inputWidth,
		int screenWidth,
		int longestTextWidth,
		boolean scrollable
	) {
		int chromeWidth = TEXT_PADDING + (scrollable ? SCROLLBAR_MARGIN + SCROLLBAR_WIDTH + 1 + BORDER : TEXT_PADDING);
		int desiredWidth = Math.max(inputWidth, longestTextWidth + chromeWidth);
		int maxAvailableWidth = Math.max(inputWidth, screenWidth - SCREEN_MARGIN * 2);
		int width = Math.min(desiredWidth, maxAvailableWidth);
		int x = inputX;
		if (screenWidth > 0 && x + width > screenWidth - SCREEN_MARGIN) {
			x = Math.max(SCREEN_MARGIN, screenWidth - SCREEN_MARGIN - width);
		}
		return new PopupBounds(x, width);
	}

	static int computeMarqueeOffset(int textWidth, int availableWidth, long elapsedMillis) {
		int overflow = textWidth - availableWidth;
		if (overflow <= 0 || availableWidth <= 0) {
			return 0;
		}
		double seconds = Math.max(0L, elapsedMillis) / 1000.0D;
		double duration = Math.max(overflow * 0.25D, 3.0D);
		double phase = Math.sin((Math.PI / 2.0D) * (-Math.cos((Math.PI * 2.0D) * seconds / duration))) / 2.0D + 0.5D;
		return Mth.clamp((int) Math.round(Mth.lerp(phase, 0.0D, overflow)), 0, overflow);
	}

	static int scrollDeltaToStep(double scrollY) {
		if (scrollY == 0.0D) {
			return 0;
		}
		int magnitude = Math.max(1, (int) Math.floor(Math.abs(scrollY)));
		return scrollY > 0.0D ? -magnitude : magnitude;
	}

	record PopupBounds(int x, int width) {
	}

	static final class ListState {
		private final int maxVisible;
		private int itemCount;
		private int selected;
		private int firstVisible;
		private int lastMouseX = Integer.MIN_VALUE;
		private int lastMouseY = Integer.MIN_VALUE;
		private boolean mouseInitialized;

		ListState(int maxVisible) {
			this.maxVisible = Math.max(1, maxVisible);
		}

		void reset(int itemCount) {
			this.itemCount = Math.max(0, itemCount);
			this.selected = 0;
			this.firstVisible = 0;
			this.mouseInitialized = false;
			this.lastMouseX = Integer.MIN_VALUE;
			this.lastMouseY = Integer.MIN_VALUE;
		}

		void keepWindow(int itemCount) {
			this.itemCount = Math.max(0, itemCount);
			if (this.itemCount == 0) {
				this.selected = 0;
				this.firstVisible = 0;
				return;
			}
			this.firstVisible = Mth.clamp(this.firstVisible, 0, this.maxFirstVisible());
			this.selected = Mth.clamp(this.selected, 0, this.itemCount - 1);
		}

		int selected() {
			return this.selected;
		}

		void setSelected(int index) {
			if (this.itemCount <= 0) {
				this.selected = 0;
				return;
			}
			this.selected = Mth.clamp(index, 0, this.itemCount - 1);
		}

		int firstVisible() {
			return this.firstVisible;
		}

		int visibleCount() {
			return Math.max(0, Math.min(this.maxVisible, this.itemCount - this.firstVisible));
		}

		int maxFirstVisible() {
			return Math.max(0, this.itemCount - this.maxVisible);
		}

		boolean isScrollable() {
			return this.itemCount > this.maxVisible;
		}

		int lastVisibleIndex() {
			int visibleCount = this.visibleCount();
			return visibleCount <= 0 ? 0 : this.firstVisible + visibleCount - 1;
		}

		void moveSelection(int amount) {
			if (this.itemCount <= 0) {
				return;
			}
			this.selected = Math.floorMod(this.selected + amount, this.itemCount);
			if (this.selected < this.firstVisible) {
				this.firstVisible = this.selected;
			} else if (this.selected >= this.firstVisible + this.maxVisible) {
				this.firstVisible = this.selected - this.maxVisible + 1;
			}
		}

		void onMouseRender(int mouseX, int mouseY, int hoveredRow) {
			if (!this.mouseInitialized) {
				this.lastMouseX = mouseX;
				this.lastMouseY = mouseY;
				this.mouseInitialized = true;
				return;
			}
			if (mouseX != this.lastMouseX || mouseY != this.lastMouseY) {
				this.lastMouseX = mouseX;
				this.lastMouseY = mouseY;
				if (hoveredRow >= 0 && hoveredRow < this.visibleCount()) {
					this.selected = this.firstVisible + hoveredRow;
				}
			}
		}

		void onScroll(double scrollY, boolean overPopup, int hoveredRow) {
			if (this.itemCount <= 0) {
				return;
			}
			int step = scrollDeltaToStep(scrollY);
			if (step == 0) {
				return;
			}
			int maxFirst = this.maxFirstVisible();
			if (maxFirst > 0) {
				int previousFirst = this.firstVisible;
				this.firstVisible = Mth.clamp(this.firstVisible + step, 0, maxFirst);
				if (overPopup) {
					if (hoveredRow >= 0 && hoveredRow < this.visibleCount()) {
						this.selected = this.firstVisible + hoveredRow;
					} else {
						this.selected = Mth.clamp(this.selected, this.firstVisible, this.lastVisibleIndex());
					}
				} else {
					int moved = this.firstVisible - previousFirst;
					this.selected = Mth.clamp(
						this.selected + (moved != 0 ? moved : step),
						this.firstVisible,
						this.lastVisibleIndex()
					);
				}
			} else if (!overPopup) {
				this.selected = Mth.clamp(this.selected + step, 0, this.itemCount - 1);
			}
		}

		void scrollToFraction(double fraction) {
			if (this.itemCount <= 0) {
				return;
			}
			int maxFirst = this.maxFirstVisible();
			this.firstVisible = Mth.clamp((int) Math.round(Mth.clamp(fraction, 0.0D, 1.0D) * maxFirst), 0, maxFirst);
			this.selected = Mth.clamp(this.selected, this.firstVisible, this.lastVisibleIndex());
		}
	}
}
