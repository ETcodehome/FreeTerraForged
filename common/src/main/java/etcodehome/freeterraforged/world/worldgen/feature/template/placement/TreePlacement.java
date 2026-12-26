package etcodehome.freeterraforged.world.worldgen.feature.template.placement;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Blocks;
import etcodehome.freeterraforged.world.worldgen.feature.template.BlockUtils;
import etcodehome.freeterraforged.world.worldgen.feature.template.decorator.TreeContext;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.Dimensions;

record TreePlacement(boolean allowSnow) implements TemplatePlacement<TreeContext> {
	public static final MapCodec<TreePlacement> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		Codec.BOOL.optionalFieldOf("allow_snow", false).forGetter(TreePlacement::allowSnow)
	).apply(instance, TreePlacement::new));

	TreePlacement() {
		this(false);
	}
	
    @Override
    public boolean canPlaceAt(LevelAccessor world, BlockPos pos, Dimensions dimensions) {
        boolean validGround = this.allowSnow
            ? BlockUtils.isSoilOrSnow(world, pos.below())
            : BlockUtils.isSoil(world, pos.below());
        return validGround && BlockUtils.isClearOverhead(world, pos, dimensions.getSizeY(), BlockUtils::canTreeReplace);
    }

    @Override
    public boolean canReplaceAt(LevelAccessor world, BlockPos pos) {
        return BlockUtils.canTreeReplace(world, pos);
    }

    @Override
    public boolean isTreePlacement() {
        return true;
    }

    @Override
    public boolean shouldPlaceDirtUnderTrunk(LevelAccessor world, BlockPos pos) {
        return this.allowSnow && BlockUtils.isSnowGround(world, pos.below());
    }

    @Override
    public void afterPlace(LevelAccessor world, BlockPos pos, TreeContext context) {
        if (!this.allowSnow) {
            return;
        }
        for (BlockPos logPos : context.logs()) {
            if (logPos.getY() == pos.getY()) {
                BlockPos logBelow = logPos.below();
                if (BlockUtils.isSnowGround(world, logBelow)) {
                    world.setBlock(logBelow, Blocks.DIRT.defaultBlockState(), 2);
                }
            }
        }
    }

	@Override
	public TreeContext createContext() {
		return new TreeContext();
	}

	@Override
	public MapCodec<TreePlacement> codec() {
		return CODEC;
	}
}
