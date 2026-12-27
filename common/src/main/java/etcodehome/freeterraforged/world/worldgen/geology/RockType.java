package etcodehome.freeterraforged.world.worldgen.geology;

/** Materials available to decorative strata. */
public enum RockType {
    STONE,
    GRANITE,
    DIORITE,
    ANDESITE,
    CALCITE,
    TUFF,
    DRIPSTONE,
    GRAVEL,
    PACKED_MUD,
    BLACKSTONE,
    DEEPSLATE,
    BASALT,
    SANDSTONE,
    MUDSTONE,
    LIMESTONE,
    GNEISS,
    HORNFELS,
    MARBLE,
    QUARTZITE,
    PALE_SANDSTONE,
    RED_SANDSTONE,
    SHALE,
    BLACK_SHALE,
    CHALK,
    GYPSUM,
    AMPHIBOLITE,
    FELSIC_GNEISS,
    RED_SCORIA,
    PALE_TUFF,
    COASTAL_SANDSTONE,
    MARL,
    DARK_SHALE,
    CARBONACEOUS_MUDSTONE,
    RED_SILTSTONE,
    SILTSTONE,
    GRAY_GNEISS,
    FELDSPAR_GNEISS,
    MIGMATITIC_GNEISS,
    MICACEOUS_GNEISS,
    DENSE_BASALT,
    GRAY_TUFF,
    ALTERED_TUFF,
    MESA_SANDSTONE,
    ORANGE_CLAYSTONE,
    OCHRE_CLAYSTONE;

    RockType baked() {
        return switch (this) {
            case LIMESTONE, CALCITE, DRIPSTONE, MARBLE, CHALK, MARL -> MARBLE;
            case SANDSTONE, PALE_SANDSTONE, RED_SANDSTONE, MESA_SANDSTONE, QUARTZITE -> QUARTZITE;
            case GYPSUM -> GYPSUM;
            default -> HORNFELS;
        };
    }
}
