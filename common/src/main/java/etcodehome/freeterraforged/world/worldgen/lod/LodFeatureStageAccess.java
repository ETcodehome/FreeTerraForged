package etcodehome.freeterraforged.world.worldgen.lod;

import etcodehome.freeterraforged.world.worldgen.GeneratorContext;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplateManager;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;

/**
 * Read-only worldgen context exposed by off-thread LOD staging levels so FTF custom tree features and
 * placement modifiers can execute identically to live chunk generation without touching a live {@code ServerLevel}.
 */
public interface LodFeatureStageAccess {
	GeneratorContext lodGeneratorContext();

	@Nullable
	FeatureTemplateManager lodTemplateManager();

	default boolean lodBeginTreeAt(BlockPos origin) {
		return true;
	}

	default void lodEndTree() {
	}

	default boolean lodCanCoarseLeafOverwrite(BlockPos pos, BlockState state) {
		return false;
	}
}
