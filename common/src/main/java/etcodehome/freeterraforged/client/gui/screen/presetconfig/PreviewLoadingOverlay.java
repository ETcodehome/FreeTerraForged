package etcodehome.freeterraforged.client.gui.screen.presetconfig;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/**
 * Renders a FreeTerraForged-themed loading overlay (an 85% opacity black hexagonal backdrop
 * padded around a metallic gold hexagonal crest progress spinner and faceted mountain peak
 * emblem, plus a full-width 85% opacity black band behind the status label) on top of the
 * existing preview image while a pane is regenerating or rasterizing.
 */
final class PreviewLoadingOverlay {
    static final long CYCLE_MILLIS = 1600L;
    static final int PERIMETER_SAMPLES = 72;
    static final double TRAIL_FRACTION = 0.42D;

    // Palette sampled from the FreeTerraForged logo emblem (matching WorldIconBorderRenderer).
    static final int BACKDROP_BLACK_85 = 0xD9000000;
    static final int LABEL_BAND_GOLD_LINE = BiomeAtlasRenderer.HOVER_BORDER_GOLD_ARGB;
    static final int LABEL_BAND_PADDING_TOP = 4;
    static final int LABEL_BAND_PADDING_BOTTOM = 3;
    static final int TRACK_DARK_BRONZE = 0x33200D;
    static final int TRACK_VERTEX_BRONZE = 0x623F18;
    static final int OUTER_DARK_TL = 0x4D3215;
    static final int OUTER_DARK_BR = 0x301E0C;
    static final int GOLD_DEEP = 0x7B4E1C;
    static final int GOLD_SHADED = 0x90622C;
    static final int GOLD_MID = 0xBE963A;
    static final int GOLD_LIT = 0xDDBE53;
    static final int GOLD_HIGHLIGHT = 0xFAEE7A;
    static final int GOLD_SPECULAR = 0xFFFDA3;
    static final int GOLD_CORE = 0xFFFCE0;
    static final int LABEL_COLOR = 0xFFC8B482;

    private static final double COS_30 = Math.sqrt(3.0D) * 0.5D;
    private static final double[] HEX_UNIT_X = {0.0D, COS_30, COS_30, 0.0D, -COS_30, -COS_30};
    private static final double[] HEX_UNIT_Y = {-1.0D, -0.5D, 0.5D, 1.0D, 0.5D, -0.5D};

    private PreviewLoadingOverlay() {
    }

    static void render(GuiGraphics graphics, int x, int y, int width, int height) {
        render(graphics, x, y, width, height, 0, IPreviewHandler.SIZE);
    }

    static void render(
        GuiGraphics graphics,
        int x,
        int y,
        int width,
        int height,
        int frameStrokeCells,
        int tileSize
    ) {
        if (width < 28 || height < 28) {
            return;
        }

        long nowMillis = Util.getMillis();
        int radius = computeRadius(width, height);
        int backdropRadius = computeBackdropRadius(radius, width, height);
        Font font = Minecraft.getInstance().font;
        int labelGap = computeLabelGap(font.lineHeight);
        boolean showLabel = height >= backdropRadius * 2 + labelGap + font.lineHeight + 10 && width >= 64;
        int cx = x + width / 2;
        int cy = y + height / 2 - (showLabel ? 8 : 0);

        // Gently pulsing metallic sheen synced to the spinner cycle.
        double cyclePhase = ((nowMillis % CYCLE_MILLIS) + CYCLE_MILLIS) % CYCLE_MILLIS / (double) CYCLE_MILLIS;
        float emblemSheen = (float) (0.5D + 0.5D * Math.sin(cyclePhase * Math.PI * 2.0D));

        renderHexagonBackdrop(graphics, cx, cy, backdropRadius);
        renderMountainEmblem(graphics, cx, cy, radius, emblemSheen);
        renderHexagonSpinner(graphics, cx, cy, radius, cyclePhase);

        if (showLabel) {
            Component label = Component.translatable("freeterraforged.gui.preset_preview.updating");
            int labelY = cy + backdropRadius + labelGap;
            int bandTop = labelY - LABEL_BAND_PADDING_TOP;
            int bandBottom = labelY + font.lineHeight + LABEL_BAND_PADDING_BOTTOM;
            if (bandBottom <= y + height) {
                double guiScale = Minecraft.getInstance().getWindow().getGuiScale();
                renderLabelBand(graphics, x, width, bandTop, bandBottom, frameStrokeCells, tileSize, guiScale);
                graphics.drawCenteredString(font, label, cx, labelY, LABEL_COLOR);
            }
        }
    }

    static int computeFrameMinPx(int strokeCells, int tileSize, int screenW) {
        if (strokeCells <= 0 || tileSize <= 0 || screenW <= 0) {
            return 0;
        }
        return (int) Math.round((long) strokeCells * screenW / (double) tileSize);
    }

    static int computeFrameMaxPx(int strokeCells, int tileSize, int screenW) {
        if (strokeCells <= 0 || tileSize <= 0 || screenW <= 0) {
            return Math.max(0, screenW);
        }
        return (int) Math.round((long) (tileSize - strokeCells) * screenW / (double) tileSize);
    }

    private static void renderLabelBand(
        GuiGraphics graphics,
        int x,
        int width,
        int bandTop,
        int bandBottom,
        int frameStrokeCells,
        int tileSize,
        double guiScale
    ) {
        if (guiScale <= 0.0D) {
            return;
        }
        int sx0 = (int) Math.round(x * guiScale);
        int screenW = Math.max(1, (int) Math.round(width * guiScale));
        int bandLeftPx = sx0 + computeFrameMinPx(frameStrokeCells, tileSize, screenW);
        int bandRightPx = sx0 + computeFrameMaxPx(frameStrokeCells, tileSize, screenW);
        int bandTopPx = (int) Math.round(bandTop * guiScale);
        int bandBottomPx = (int) Math.round(bandBottom * guiScale);
        if (bandRightPx <= bandLeftPx || bandBottomPx - bandTopPx < 4) {
            return;
        }

        // Render in physical screen pixels (matching BiomeAtlasRenderer.renderGoldBorderWithShadow)
        // so the top and bottom gold hairlines are strictly 1 physical screen pixel tall and clip
        // cleanly inside the preview frame border.
        float invScale = (float) (1.0D / guiScale);
        var pose = graphics.pose();
        pose.pushPose();
        pose.scale(invScale, invScale, 1.0F);
        graphics.fill(bandLeftPx, bandTopPx, bandRightPx, bandBottomPx, BACKDROP_BLACK_85);
        graphics.fill(bandLeftPx, bandTopPx + 1, bandRightPx, bandTopPx + 2, LABEL_BAND_GOLD_LINE);
        graphics.fill(bandLeftPx, bandBottomPx - 2, bandRightPx, bandBottomPx - 1, LABEL_BAND_GOLD_LINE);
        pose.popPose();
    }

    static int computeLabelGap(int lineHeight) {
        return 5 + Math.round(lineHeight * 0.5F);
    }

    static int computeRadius(int width, int height) {
        int minDim = Math.min(width, height);
        return Math.max(12, Math.min(24, minDim / 6));
    }

    static int computeBackdropRadius(int spinnerRadius, int width, int height) {
        int padding = Math.max(8, (int) Math.round(spinnerRadius * 0.45D));
        int desired = spinnerRadius + padding;
        int maxRadius = Math.max(spinnerRadius + 4, (Math.min(width, height) - 4) / 2);
        return Math.min(desired, maxRadius);
    }

    /**
     * Exact half-width of a vertical-pointy hexagon of {@code radius} at vertical offset
     * {@code absDy} from its center. Returns {@code -1.0} outside {@code [0, radius]}.
     */
    static double hexagonHalfWidthAt(double radius, double absDy) {
        if (radius <= 0.0D || absDy < 0.0D || absDy > radius) {
            return -1.0D;
        }
        double apothem = radius * COS_30;
        double halfR = radius * 0.5D;
        if (absDy <= halfR) {
            return apothem;
        }
        return apothem * Math.max(0.0D, (radius - absDy) / halfR);
    }

    private static void renderHexagonBackdrop(GuiGraphics graphics, int cx, int cy, int radius) {
        for (int dy = -radius; dy <= radius; dy++) {
            double halfWidth = hexagonHalfWidthAt(radius, Math.abs(dy));
            if (halfWidth < 0.0D) {
                continue;
            }
            int halfSpan = (int) Math.round(halfWidth);
            int rowY = cy + dy;
            // Disjoint 1px scanlines ensure every pixel gets strictly one 85% alpha pass with no seams.
            graphics.fill(cx - halfSpan, rowY, cx + halfSpan + 1, rowY + 1, BACKDROP_BLACK_85);
        }
    }

    static Point hexagonPoint(double cx, double cy, double radius, double progress) {
        double wrapped = progress - Math.floor(progress);
        double scaled = wrapped * 6.0D;
        int edge = Math.min(5, (int) Math.floor(scaled));
        int next = (edge + 1) % 6;
        double localT = scaled - edge;
        double px = cx + radius * (HEX_UNIT_X[edge] + (HEX_UNIT_X[next] - HEX_UNIT_X[edge]) * localT);
        double py = cy + radius * (HEX_UNIT_Y[edge] + (HEX_UNIT_Y[next] - HEX_UNIT_Y[edge]) * localT);
        return new Point(px, py);
    }

    /**
     * Computes the opaque ARGB color for a point on the hexagonal spinner track, given its
     * normalized trail intensity in {@code [0, 1]} ({@code 0} = inactive bronze track,
     * {@code 1} = champagne specular head).
     */
    static int trailColor(double intensity) {
        double clamped = Math.max(0.0D, Math.min(1.0D, intensity));
        if (clamped <= 0.0D) {
            return 0xFF000000 | TRACK_DARK_BRONZE;
        }
        int rgb;
        if (clamped < 0.30D) {
            rgb = lerpRgb(TRACK_DARK_BRONZE, GOLD_DEEP, (float) (clamped / 0.30D));
        } else if (clamped < 0.68D) {
            rgb = lerpRgb(GOLD_DEEP, GOLD_LIT, (float) ((clamped - 0.30D) / 0.38D));
        } else if (clamped < 0.90D) {
            rgb = lerpRgb(GOLD_LIT, GOLD_HIGHLIGHT, (float) ((clamped - 0.68D) / 0.22D));
        } else {
            rgb = lerpRgb(GOLD_HIGHLIGHT, GOLD_SPECULAR, (float) ((clamped - 0.90D) / 0.10D));
        }
        return 0xFF000000 | rgb;
    }

    static double trailIntensity(double headProgress, double sampleProgress) {
        double head = headProgress - Math.floor(headProgress);
        double sample = sampleProgress - Math.floor(sampleProgress);
        double behind = head - sample;
        if (behind < 0.0D) {
            behind += 1.0D;
        }
        if (behind >= TRAIL_FRACTION) {
            return 0.0D;
        }
        double linear = 1.0D - (behind / TRAIL_FRACTION);
        return linear * linear;
    }

    private static void renderHexagonSpinner(
        GuiGraphics graphics,
        int cx,
        int cy,
        int radius,
        double headProgress
    ) {
        // Draw base dark-bronze track first so the active metallic trail always composites cleanly on top.
        for (int i = 0; i < PERIMETER_SAMPLES; i++) {
            double sample = i / (double) PERIMETER_SAMPLES;
            Point pt = hexagonPoint(cx, cy, radius, sample);
            int px = (int) Math.round(pt.x());
            int py = (int) Math.round(pt.y());
            graphics.fill(px - 1, py - 1, px + 1, py + 1, 0xFF000000 | TRACK_DARK_BRONZE);
        }

        // Subtle metallic rivets at the 6 hexagonal vertices.
        for (int v = 0; v < 6; v++) {
            int vx = (int) Math.round(cx + radius * HEX_UNIT_X[v]);
            int vy = (int) Math.round(cy + radius * HEX_UNIT_Y[v]);
            graphics.fill(vx - 1, vy - 1, vx + 1, vy + 1, 0xFF000000 | TRACK_VERTEX_BRONZE);
        }

        // Draw active trail from tail to head so brighter segments layer over dimmer ones.
        int trailSamples = Math.max(1, (int) Math.round(PERIMETER_SAMPLES * TRAIL_FRACTION));
        for (int step = trailSamples; step >= 0; step--) {
            double sample = headProgress - (step / (double) PERIMETER_SAMPLES);
            double intensity = trailIntensity(headProgress, sample);
            if (intensity <= 0.0D) {
                continue;
            }
            Point pt = hexagonPoint(cx, cy, radius, sample);
            int px = (int) Math.round(pt.x());
            int py = (int) Math.round(pt.y());
            int color = trailColor(intensity);
            graphics.fill(px - 1, py - 1, px + 1, py + 1, color);
        }

        // Crisp champagne-gold specular glint at the leading head.
        Point head = hexagonPoint(cx, cy, radius, headProgress);
        int hx = (int) Math.round(head.x());
        int hy = (int) Math.round(head.y());
        graphics.fill(hx - 1, hy - 1, hx + 2, hy + 2, 0xFF000000 | GOLD_SPECULAR);
        graphics.fill(hx, hy, hx + 1, hy + 1, 0xFF000000 | GOLD_CORE);
    }

    /**
     * Draws a faceted three-peak mountain silhouette inside the hexagon with NW lit gold
     * and SE shaded bronze faces, echoing the FreeTerraForged logo emblem.
     */
    private static void renderMountainEmblem(
        GuiGraphics graphics,
        int cx,
        int cy,
        int radius,
        float sheen
    ) {
        int baseY = cy + Math.max(4, (int) Math.round(radius * 0.36D));
        int mainPeakY = cy - Math.max(5, (int) Math.round(radius * 0.44D));
        int mainHalfWidth = Math.max(5, (int) Math.round(radius * 0.42D));

        int leftPeakX = cx - Math.max(3, (int) Math.round(radius * 0.28D));
        int leftPeakY = cy - Math.max(2, (int) Math.round(radius * 0.14D));
        int leftHalfWidth = Math.max(3, (int) Math.round(radius * 0.24D));

        int rightPeakX = cx + Math.max(3, (int) Math.round(radius * 0.29D));
        int rightPeakY = cy - Math.max(2, (int) Math.round(radius * 0.10D));
        int rightHalfWidth = Math.max(3, (int) Math.round(radius * 0.23D));

        int litSubLeft = 0xFF000000 | lerpRgb(GOLD_SHADED, GOLD_MID, 0.35F + 0.35F * sheen);
        int shadeSubLeft = 0xFF000000 | OUTER_DARK_TL;
        int litSubRight = 0xFF000000 | lerpRgb(GOLD_DEEP, GOLD_SHADED, 0.35F + 0.35F * sheen);
        int shadeSubRight = 0xFF000000 | OUTER_DARK_BR;

        // Flanking peaks behind the central peak.
        fillFacetedPeak(graphics, leftPeakX, leftPeakY, baseY, leftHalfWidth, litSubLeft, shadeSubLeft, false);
        fillFacetedPeak(graphics, rightPeakX, rightPeakY, baseY, rightHalfWidth, litSubRight, shadeSubRight, false);

        // Central hero peak with NW specular highlight and SE bronze shadow.
        int litMain = 0xFF000000 | lerpRgb(GOLD_LIT, GOLD_HIGHLIGHT, 0.25F + 0.55F * sheen);
        int shadeMain = 0xFF000000 | lerpRgb(GOLD_DEEP, GOLD_SHADED, 0.25F + 0.35F * sheen);
        fillFacetedPeak(graphics, cx, mainPeakY, baseY, mainHalfWidth, litMain, shadeMain, true);

        // Forged bronze horizon bar grounding the emblem.
        int barHalfWidth = Math.max(mainHalfWidth, (int) Math.round(radius * 0.50D));
        int barColor = 0xFF000000 | lerpRgb(GOLD_DEEP, GOLD_MID, 0.30F + 0.30F * sheen);
        graphics.fill(cx - barHalfWidth, baseY, cx + barHalfWidth + 1, baseY + 1, barColor);
    }

    private static void fillFacetedPeak(
        GuiGraphics graphics,
        int peakX,
        int peakY,
        int baseY,
        int halfWidth,
        int leftFacetColor,
        int rightFacetColor,
        boolean specularRidge
    ) {
        int height = Math.max(1, baseY - peakY);
        for (int row = 0; row < height; row++) {
            int y = peakY + row;
            float t = (row + 1.0F) / (float) height;
            int span = Math.max(0, Math.round(halfWidth * t));
            int leftX = peakX - span;
            int rightX = peakX + span + 1;
            // Left (NW) sunlit facet up to and including the center ridge.
            graphics.fill(leftX, y, peakX + 1, y + 1, leftFacetColor);
            // Right (SE) shaded bronze facet.
            if (rightX > peakX + 1) {
                graphics.fill(peakX + 1, y, rightX, y + 1, rightFacetColor);
            }
            // Subtle champagne glint on the sunlit upper-left ridge.
            if (specularRidge && row < Math.max(2, height / 3)) {
                graphics.fill(leftX, y, leftX + 1, y + 1, 0xFF000000 | GOLD_SPECULAR);
            }
        }
    }

    private static int lerpRgb(int rgbA, int rgbB, float t) {
        float clamped = Math.max(0.0F, Math.min(1.0F, t));
        int rA = (rgbA >>> 16) & 0xFF;
        int gA = (rgbA >>> 8) & 0xFF;
        int bA = rgbA & 0xFF;
        int rB = (rgbB >>> 16) & 0xFF;
        int gB = (rgbB >>> 8) & 0xFF;
        int bB = rgbB & 0xFF;
        int r = Math.round(rA + (rB - rA) * clamped);
        int g = Math.round(gA + (gB - gA) * clamped);
        int b = Math.round(bA + (bB - bA) * clamped);
        return (r << 16) | (g << 8) | b;
    }

    record Point(double x, double y) {
    }
}
