package etcodehome.freeterraforged.world.worldgen.geology;

import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/** Material and absolute lower bed boundary at a sampled position. */
public record RockSample(RockType type, double lowerBoundaryY, @Nullable BlockState paletteBlock) {
    public RockSample(RockType type, double lowerBoundaryY) {
        this(type, lowerBoundaryY, null);
    }

    public RockSample withLowerBoundary(double lowerBoundaryY) {
        return new RockSample(this.type, lowerBoundaryY, this.paletteBlock);
    }
}
