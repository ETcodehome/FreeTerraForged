package etcodehome.freeterraforged.data.worldgen.preset.settings;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/** Regional spawn weight and optional ordered block overrides for each role. */
public record RegionalPalette(List<ResourceLocation> primary, List<ResourceLocation> secondary,
                              List<ResourceLocation> contrast, int weight) {
    public static final int DEFAULT_WEIGHT = 1;
    public static final int MAX_WEIGHT = 100;
    public static final RegionalPalette DEFAULT = new RegionalPalette(List.of(), List.of(), List.of());
    public static final Codec<RegionalPalette> CODEC = RecordCodecBuilder.create(instance -> instance.group(
        ResourceLocation.CODEC.listOf().optionalFieldOf("primary", List.of()).forGetter(RegionalPalette::primary),
        ResourceLocation.CODEC.listOf().optionalFieldOf("secondary", List.of()).forGetter(RegionalPalette::secondary),
        ResourceLocation.CODEC.listOf().optionalFieldOf("contrast", List.of()).forGetter(RegionalPalette::contrast),
        Codec.intRange(0, MAX_WEIGHT).optionalFieldOf("weight", DEFAULT_WEIGHT).forGetter(RegionalPalette::weight)
    ).apply(instance, RegionalPalette::new));

    public enum Role { PRIMARY, SECONDARY, CONTRAST }

    public RegionalPalette {
        primary = List.copyOf(primary);
        secondary = List.copyOf(secondary);
        contrast = List.copyOf(contrast);
        if (weight < 0 || weight > MAX_WEIGHT) {
            throw new IllegalArgumentException("Regional palette weight must be between 0 and " + MAX_WEIGHT);
        }
    }

    public RegionalPalette(List<ResourceLocation> primary, List<ResourceLocation> secondary, List<ResourceLocation> contrast) {
        this(primary, secondary, contrast, DEFAULT_WEIGHT);
    }

    public List<ResourceLocation> blocks(Role role) {
        return switch (role) {
            case PRIMARY -> this.primary;
            case SECONDARY -> this.secondary;
            case CONTRAST -> this.contrast;
        };
    }

    public RegionalPalette with(Role role, List<ResourceLocation> blocks) {
        return switch (role) {
            case PRIMARY -> new RegionalPalette(blocks, this.secondary, this.contrast, this.weight);
            case SECONDARY -> new RegionalPalette(this.primary, blocks, this.contrast, this.weight);
            case CONTRAST -> new RegionalPalette(this.primary, this.secondary, blocks, this.weight);
        };
    }

    public RegionalPalette withWeight(int value) {
        return new RegionalPalette(this.primary, this.secondary, this.contrast, value);
    }

    public boolean contains(ResourceLocation block) {
        return this.primary.contains(block) || this.secondary.contains(block) || this.contrast.contains(block);
    }

    public static @Nullable BlockState resolve(ResourceLocation id) {
        if (!BuiltInRegistries.BLOCK.containsKey(id)) return null;
        Block block = BuiltInRegistries.BLOCK.get(id);
        BlockState state = block.defaultBlockState();
        // Keep palette blocks suitable as bulk bedrock and safe to place in the surface pass.
        return !(block instanceof FallingBlock) && !(block instanceof EntityBlock)
            && state.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) >= 0
            && state.getFluidState().isEmpty() && state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
            ? state : null;
    }
}
