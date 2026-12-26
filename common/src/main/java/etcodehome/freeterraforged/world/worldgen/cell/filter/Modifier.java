package etcodehome.freeterraforged.world.worldgen.cell.filter;

import etcodehome.freeterraforged.world.worldgen.cell.Cell;
import etcodehome.freeterraforged.world.worldgen.noise.NoiseUtil;

public interface Modifier {
    float getValueModifier(float value);

    /**
     * Smooth [0, 1] fade for non-unit terrain erosion modifiers (such as Badlands 0.3x) across the
     * coast-to-inland transition so crossing the {@code TerrainType.COAST} contour never creates a
     * single-block jump in filter strength.
     */
    default float getCoastFade(float controlPoint) {
        return 1.0F;
    }
    
    default float modify(Cell cell, float value) {
        float strengthModifier = 1.0F;
        float erosionModifier = cell.terrain.erosionModifier();
        if (erosionModifier != 1.0F) {
            float alpha = NoiseUtil.map(cell.terrainRegionEdge, 0.0F, 0.15F, 0.15F);
            alpha *= this.getCoastFade(cell.controlPoint);
            strengthModifier = NoiseUtil.lerp(1.0F, erosionModifier, alpha);
        }
        if (cell.riverMask < 0.1F) {
            strengthModifier *= NoiseUtil.map(cell.riverMask, 0.002F, 0.1F, 0.098F);
        }
        return this.getValueModifier(cell.height) * strengthModifier * value;
    }
    
    default Modifier invert() {
        return v -> 1.0F - this.getValueModifier(v);
    }
    
    static Modifier range(float minValue, float maxValue) {
        return range(minValue, maxValue, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
    }

    static Modifier range(float minValue, float maxValue, float coastControlPoint, float inlandControlPoint) {
        return new Modifier() {
            private final float min = minValue;
            private final float max = maxValue;
            private final float range = maxValue - minValue;
            private final float coast = coastControlPoint;
            private final float coastSpan = inlandControlPoint - coastControlPoint;
            private final boolean hasCoastFade = Float.isFinite(coastControlPoint)
                    && Float.isFinite(inlandControlPoint)
                    && this.coastSpan > 1.0e-5F;
            
            @Override
            public float getValueModifier(float value) {
                if (value > this.max) {
                    return 1.0F;
                }
                if (value < this.min) {
                    return 0.0F;
                }
                return (value - this.min) / this.range;
            }

            @Override
            public float getCoastFade(float controlPoint) {
                if (!this.hasCoastFade) {
                    return 1.0F;
                }
                float t = NoiseUtil.clamp((controlPoint - this.coast) / this.coastSpan, 0.0F, 1.0F);
                return t * t * (3.0F - 2.0F * t);
            }
        };
    }
}
