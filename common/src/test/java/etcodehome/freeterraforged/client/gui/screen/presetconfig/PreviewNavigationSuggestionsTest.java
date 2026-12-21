package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import etcodehome.freeterraforged.world.worldgen.search.TerrainSearchTargets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PreviewNavigationSuggestionsTest {

	@Test
	@DisplayName("Mouse wheel scrolling moves viewport from every hovered row without snapping back on render")
	void scrollingMovesViewportFromEveryHoveredRow() {
		PreviewNavigationSuggestions.ListState state = new PreviewNavigationSuggestions.ListState(7);
		state.reset(20);

		// Initial render initializes mouse tracking without clobbering default selection 0.
		state.onMouseRender(40, 80, 2);
		assertEquals(0, state.firstVisible());
		assertEquals(0, state.selected());

		// Test scrolling down and back up from every visible row (0..6).
		for (int row = 0; row < 7; row++) {
			state.reset(20);
			state.onMouseRender(40, 50 + row * 12, row);
			state.onMouseRender(41, 50 + row * 12, row);
			assertEquals(row, state.selected(), "Moving mouse onto row " + row + " should select it");

			// Scroll down by 1 notch while stationary over row.
			state.onScroll(-1.0D, true, row);
			assertEquals(1, state.firstVisible(), "Scroll down on row " + row + " should advance firstVisible");
			assertEquals(1 + row, state.selected(), "Selection should track item now under row " + row);

			// Subsequent frame with stationary mouse must not snap selection back.
			state.onMouseRender(41, 50 + row * 12, row);
			assertEquals(1, state.firstVisible());
			assertEquals(1 + row, state.selected());

			// Scroll up by 1 notch while stationary over row.
			state.onScroll(1.0D, true, row);
			assertEquals(0, state.firstVisible(), "Scroll up on row " + row + " should move firstVisible back");
			assertEquals(row, state.selected());

			state.onMouseRender(41, 50 + row * 12, row);
			assertEquals(0, state.firstVisible());
			assertEquals(row, state.selected());
		}
	}

	@Test
	@DisplayName("Mouse wheel scrolling clamps cleanly at top and bottom of the suggestion list")
	void scrollingClampsAtBounds() {
		PreviewNavigationSuggestions.ListState state = new PreviewNavigationSuggestions.ListState(7);
		state.reset(10);

		// Already at top: scrolling up does not wrap to bottom.
		state.onScroll(1.0D, true, 0);
		assertEquals(0, state.firstVisible());
		assertEquals(0, state.selected());

		// Scroll all the way to the bottom (maxFirstVisible = 3).
		for (int i = 0; i < 10; i++) {
			state.onScroll(-1.0D, true, 6);
		}
		assertEquals(3, state.firstVisible());
		assertEquals(9, state.selected());

		// Scrolling past bottom stays clamped at bottom.
		state.onScroll(-1.0D, true, 6);
		assertEquals(3, state.firstVisible());
		assertEquals(9, state.selected());
	}

	@Test
	@DisplayName("Keyboard arrow navigation is not overridden by a stationary hovered mouse cursor")
	void keyboardSelectionSurvivesStationaryMouseHover() {
		PreviewNavigationSuggestions.ListState state = new PreviewNavigationSuggestions.ListState(7);
		state.reset(15);

		// Mouse moves to row 1 and stops.
		state.onMouseRender(40, 62, 1);
		state.onMouseRender(42, 62, 1);
		assertEquals(1, state.selected());

		// Keyboard down moves selection to 2, 3, 4 while mouse stays on row 1.
		state.moveSelection(1);
		state.onMouseRender(42, 62, 1);
		assertEquals(2, state.selected());

		state.moveSelection(1);
		state.onMouseRender(42, 62, 1);
		assertEquals(3, state.selected());

		// Moving mouse again re-engages hover selection.
		state.onMouseRender(43, 62, 1);
		assertEquals(1, state.selected());
	}

	@Test
	@DisplayName("Scrollbar fraction and window preservation clamp cleanly")
	void scrollbarFractionAndKeepWindow() {
		PreviewNavigationSuggestions.ListState state = new PreviewNavigationSuggestions.ListState(7);
		state.reset(27);
		assertTrue(state.isScrollable());
		assertEquals(20, state.maxFirstVisible());

		state.scrollToFraction(0.5D);
		assertEquals(10, state.firstVisible());
		assertTrue(state.selected() >= 10 && state.selected() <= 16);

		state.scrollToFraction(1.0D);
		assertEquals(20, state.firstVisible());
		assertTrue(state.selected() >= 20 && state.selected() <= 26);

		// Preserving window on identical refresh keeps scroll offset.
		state.keepWindow(27);
		assertEquals(20, state.firstVisible());

		// Short non-scrollable list reports isScrollable false.
		state.reset(4);
		assertFalse(state.isScrollable());
		assertEquals(0, state.maxFirstVisible());
	}

	@Test
	@DisplayName("Popup expands to fit long biome names while staying within screen bounds")
	void popupBoundsExpandAndStayWithinScreen() {
		// Short entries preserve the input width and alignment.
		PreviewNavigationSuggestions.PopupBounds shortBounds =
			PreviewNavigationSuggestions.computePopupBounds(6, 106, 480, 60, false);
		assertEquals(6, shortBounds.x());
		assertEquals(106, shortBounds.width());

		// Long modded biome name at large GUI scale (480px wide) expands to fit without cutoff.
		PreviewNavigationSuggestions.PopupBounds longBounds =
			PreviewNavigationSuggestions.computePopupBounds(6, 106, 480, 210, true);
		assertEquals(6, longBounds.x());
		assertEquals(220, longBounds.width());

		// Centered input shifts left if needed so the widened popup never clips past the right screen edge.
		PreviewNavigationSuggestions.PopupBounds shiftedBounds =
			PreviewNavigationSuggestions.computePopupBounds(150, 156, 480, 350, true);
		assertEquals(116, shiftedBounds.x());
		assertEquals(360, shiftedBounds.width());
		assertTrue(shiftedBounds.x() + shiftedBounds.width() <= 480 - 4);

		// Ultra-long entry on a very narrow screen clamps to available screen width.
		PreviewNavigationSuggestions.PopupBounds clampedBounds =
			PreviewNavigationSuggestions.computePopupBounds(6, 90, 320, 420, true);
		assertEquals(4, clampedBounds.x());
		assertEquals(312, clampedBounds.width());
	}

	@Test
	@DisplayName("Marquee offset stays zero when text fits and smoothly traverses full overflow when wider")
	void marqueeOffsetTraversesOverflow() {
		assertEquals(0, PreviewNavigationSuggestions.computeMarqueeOffset(100, 120, 5000L));
		assertEquals(0, PreviewNavigationSuggestions.computeMarqueeOffset(120, 120, 5000L));

		int textWidth = 220;
		int availableWidth = 120;
		int overflow = textWidth - availableWidth; // 100px -> duration = 25s -> half-cycle = 12500ms

		assertEquals(0, PreviewNavigationSuggestions.computeMarqueeOffset(textWidth, availableWidth, 0L));
		int quarter = PreviewNavigationSuggestions.computeMarqueeOffset(textWidth, availableWidth, 6250L);
		int half = PreviewNavigationSuggestions.computeMarqueeOffset(textWidth, availableWidth, 12500L);
		int full = PreviewNavigationSuggestions.computeMarqueeOffset(textWidth, availableWidth, 25000L);

		assertTrue(quarter > 0 && quarter < overflow, "Quarter-cycle should be mid-scroll, got " + quarter);
		assertEquals(overflow, half, "Half-cycle should reveal the end of the text");
		assertEquals(0, full, "Full cycle should return cleanly to the start");
	}

	@Test
	@DisplayName("Scroll delta conversion handles standard wheel ticks, multi-line scrolls, and fractional trackpads")
	void scrollDeltaConversion() {
		assertEquals(0, PreviewNavigationSuggestions.scrollDeltaToStep(0.0D));
		assertEquals(-1, PreviewNavigationSuggestions.scrollDeltaToStep(1.0D));
		assertEquals(1, PreviewNavigationSuggestions.scrollDeltaToStep(-1.0D));
		assertEquals(-1, PreviewNavigationSuggestions.scrollDeltaToStep(0.3D));
		assertEquals(1, PreviewNavigationSuggestions.scrollDeltaToStep(-0.3D));
		assertEquals(-3, PreviewNavigationSuggestions.scrollDeltaToStep(3.0D));
		assertEquals(2, PreviewNavigationSuggestions.scrollDeltaToStep(-2.5D));
	}

	@Test
	@DisplayName("Tooltips are suppressed over the open dropdown and for obscured focus tooltips while preserving unobstructed hover")
	void tooltipSuppressionRespectsOpenDropdown() {
		// Hidden dropdown never suppresses tooltips.
		assertFalse(PreviewNavigation.shouldSuppressTooltip(false, true, false, false));
		assertFalse(PreviewNavigation.shouldSuppressTooltip(false, false, false, true));

		// Mouse over open dropdown suppresses all tooltips from obscured widgets underneath.
		assertTrue(PreviewNavigation.shouldSuppressTooltip(true, true, false, false));
		assertTrue(PreviewNavigation.shouldSuppressTooltip(true, true, false, true));

		// Keyboard focus tooltip while browsing open dropdown (cursor not over input) is suppressed.
		assertTrue(PreviewNavigation.shouldSuppressTooltip(true, false, false, true));

		// Hovering unobstructed buttons or hovering the search input directly still allows tooltips.
		assertFalse(PreviewNavigation.shouldSuppressTooltip(true, false, false, false));
		assertFalse(PreviewNavigation.shouldSuppressTooltip(true, false, true, true));
	}

	@Test
	@DisplayName("Resolved dropdown selections trigger immediate submit while partial prefixes stay editable")
	void resolvedSelectionDetectionDistinguishesPartialAndCompleteCommands() {
		// Partial operation prefixes require an argument and must not auto-submit.
		assertFalse(PreviewNavigationSuggestions.isResolvedSelection("biome ", PreviewNavigation.Context.PRESET_EDITOR));
		assertFalse(PreviewNavigationSuggestions.isResolvedSelection("terrain ", PreviewNavigation.Context.IN_WORLD));
		assertFalse(PreviewNavigationSuggestions.isResolvedSelection("terrain unknown_terrain", PreviewNavigation.Context.IN_WORLD));
		assertFalse(PreviewNavigationSuggestions.isResolvedSelection("biome not a valid id", PreviewNavigation.Context.PRESET_EDITOR));

		// Complete terrain and biome targets (IDs and tags) are resolved in both contexts.
		assertTrue(PreviewNavigationSuggestions.isResolvedSelection("biome minecraft:plains", PreviewNavigation.Context.PRESET_EDITOR));
		assertTrue(PreviewNavigationSuggestions.isResolvedSelection("biome #minecraft:is_mountain", PreviewNavigation.Context.IN_WORLD));
		TerrainSearchTargets.names().forEach(name -> {
			assertTrue(PreviewNavigationSuggestions.isResolvedSelection("terrain " + name, PreviewNavigation.Context.PRESET_EDITOR), name);
			assertTrue(PreviewNavigationSuggestions.isResolvedSelection("terrain " + name, PreviewNavigation.Context.IN_WORLD), name);
		});

		// In-world shortcuts are resolved only in the in-world preview context.
		assertTrue(PreviewNavigationSuggestions.isResolvedSelection("here", PreviewNavigation.Context.IN_WORLD));
		assertTrue(PreviewNavigationSuggestions.isResolvedSelection("spawn", PreviewNavigation.Context.IN_WORLD));
		assertFalse(PreviewNavigationSuggestions.isResolvedSelection("here", PreviewNavigation.Context.PRESET_EDITOR));
		assertFalse(PreviewNavigationSuggestions.isResolvedSelection("spawn", PreviewNavigation.Context.PRESET_EDITOR));
	}
}
