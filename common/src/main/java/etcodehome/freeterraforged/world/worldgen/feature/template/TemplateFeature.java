package etcodehome.freeterraforged.world.worldgen.feature.template;

import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import etcodehome.freeterraforged.FTFCommon;
import etcodehome.freeterraforged.server.FTFMinecraftServer;
import etcodehome.freeterraforged.world.worldgen.feature.template.decorator.DecoratorConfig;
import etcodehome.freeterraforged.world.worldgen.feature.template.decorator.TemplateDecorator;
import etcodehome.freeterraforged.world.worldgen.feature.template.paste.Paste;
import etcodehome.freeterraforged.world.worldgen.feature.template.paste.PasteConfig;
import etcodehome.freeterraforged.world.worldgen.feature.template.paste.PasteType;
import etcodehome.freeterraforged.world.worldgen.feature.template.placement.TemplatePlacement;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.Dimensions;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplate;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.FeatureTemplateManager;
import etcodehome.freeterraforged.world.worldgen.feature.template.template.TemplateContext;
import etcodehome.freeterraforged.world.worldgen.lod.LodFeatureStageAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import etcodehome.freeterraforged.world.worldgen.feature.template.TemplateFeature.Config;

public class TemplateFeature extends Feature<Config<?>> {

	public TemplateFeature(Codec<Config<?>> codec) {
		super(codec);
	}

	@Override
	public boolean place(FeaturePlaceContext<Config<?>> ctx) {
		RandomSource random = ctx.random();
		Config<?> config = ctx.config();
		
		Mirror mirror = nextMirror(random);
		Rotation rotation = nextRotation(random);
        return paste(ctx.level(), random, ctx.origin(), mirror, rotation, config, FeatureTemplate.WORLD_GEN);
	}

    public static <T extends TemplateContext> boolean paste(WorldGenLevel world, RandomSource rand, BlockPos pos, Mirror mirror, Rotation rotation, Config<T> config, PasteType pasteType) {
        return paste(world, rand, pos, mirror, rotation, config, pasteType, false);
    }

    public static <T extends TemplateContext> boolean paste(WorldGenLevel world, RandomSource rand, BlockPos pos, Mirror mirror, Rotation rotation, Config<T> config, PasteType pasteType, boolean modified) {
        if (config.templates().isEmpty()) {
            FTFCommon.LOGGER.warn("Empty template list for config");
            return false;
        }
        
        FeatureTemplateManager templateManager = null;
        if (world instanceof LodFeatureStageAccess lodStage) {
            templateManager = lodStage.lodTemplateManager();
            if (templateManager == null) {
                return false;
            }
        } else if (world.getServer() instanceof FTFMinecraftServer ftfMinecraftServer) {
            templateManager = ftfMinecraftServer.getFeatureTemplateManager();
        } else {
            throw new IllegalStateException();
        }

        ResourceLocation templateName = nextTemplate(config.templates, rand);

        // safely load features and fail verbosely otherwise
        FeatureTemplate template = templateManager.load(templateName);
        if (template == null) {
            FTFCommon.LOGGER.error("Template failed to load: " + templateName);
            return false;
        }

        if (world instanceof LodFeatureStageAccess lodStage) {
            if (!lodStage.lodBeginTreeAt(pos)) {
                return false;
            }
            try {
                return pasteTemplate(world, rand, pos, mirror, rotation, template, config, pasteType, modified);
            } finally {
                lodStage.lodEndTree();
            }
        }
        return pasteTemplate(world, rand, pos, mirror, rotation, template, config, pasteType, modified);
    }

    public static <T extends TemplateContext> boolean pasteTemplate(
        WorldGenLevel world,
        RandomSource rand,
        BlockPos pos,
        Mirror mirror,
        Rotation rotation,
        FeatureTemplate template,
        Config<T> config,
        PasteType pasteType,
        boolean modified
    ) {
        DecoratorConfig<T> decoratorConfig = config.decorator();
        Dimensions dimensions = template.getDimensions(mirror, rotation);
        TemplatePlacement<T> placement = config.placement();
        if (!placement.canPlaceAt(world, pos, dimensions)) {
            return false;
        }

        BlockPos belowPos = pos.below();
        BlockState previousBelow = null;
        if (placement.shouldPlaceDirtUnderTrunk(world, pos)) {
            previousBelow = world.getBlockState(belowPos);
            world.setBlock(belowPos, Blocks.DIRT.defaultBlockState(), 2);
        }

        Paste paste = pasteType.get(template);
        T buffer = placement.createContext();
        if (paste.apply(world, buffer, pos, mirror, rotation, placement, config.paste())) {
            placement.afterPlace(world, pos, buffer);
            ResourceLocation biome = world.getBiome(pos).unwrapKey().map(ResourceKey::registry).orElse(null);
            for (TemplateDecorator<T> decorator : decoratorConfig.getDecorators(biome)) {
                decorator.apply(world, buffer, rand, modified);
            }
            return true;
        }

        if (previousBelow != null) {
            world.setBlock(belowPos, previousBelow, 2);
        }

        return false;
    }

	private static ResourceLocation nextTemplate(List<ResourceLocation> templates, RandomSource random) {
        return templates.get(random.nextInt(templates.size()));
    }

    private static Mirror nextMirror(RandomSource random) {
        return Mirror.values()[random.nextInt(Mirror.values().length)];
    }

    private static Rotation nextRotation(RandomSource random) {
        return Rotation.values()[random.nextInt(Rotation.values().length)];
    }
    
	public record Config<T extends TemplateContext>(List<ResourceLocation> templates, TemplatePlacement<T> placement, PasteConfig paste, DecoratorConfig<T> decorator) implements FeatureConfiguration {
		@SuppressWarnings({ "unchecked", "rawtypes" })
		public static final Codec<Config<?>> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			ResourceLocation.CODEC.listOf().fieldOf("templates").forGetter(Config::templates),
			TemplatePlacement.CODEC.fieldOf("placement").forGetter(Config::placement),
			PasteConfig.CODEC.fieldOf("paste").forGetter(Config::paste),
			DecoratorConfig.CODEC.fieldOf("decorator").forGetter(Config::decorator)
		).apply(instance, (templates, placement, paste, decorator) -> new Config(templates, placement, paste, decorator)));
	}
}
