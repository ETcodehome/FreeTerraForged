# Decorative structured strata

In **Create New World**, select **FreeTerraForged** on the **World** tab and
open **Strata Settings**. **Done** applies changes to the world being created.
You can also reach **Strata Settings** through **Customize** to edit a saved
preset. Enable **Strata Decorator** and **Structured Rock Layers**. The live cross-section shows beds, seams, and
faults for the current preset and seed. Change the slice, width, or elevation
and hover over a block to identify its material. Structured geology selects a
rock sequence for each province. The beds follow the local sequence as they
fold, and individual beds can interleave where neighboring provinces meet.
Regional profiles fit eight beds of varying thickness into a 32-block group
at the default **Bed Thickness** setting. The slider scales the whole group.

| Regional sequence | Distinctive beds |
| --- | --- |
| Carbonate shelf | Chalk white, pearl-gray sandstone, and warm marl |
| Black shale basin | Near-black shale, slate gray, and muted carbon-rich mudstone |
| Red beds | Rust and rose tones in sandstone, siltstone, and mud |
| Delta plain | Taupe siltstone, brown channel sandstone, and packed mud |
| Banded gneiss | Cool blue-gray gneiss with lighter feldspar-rich bands |
| Migmatite | Muted mauve gneiss with rose and granite-pink bands |
| Basalt flows | Charcoal lava with smooth and rough basalt textures |
| Volcanic arc | Ash gray andesite and tuff |
| Basalt and ash | Olive-gray altered ash with dark basalt flows |

Regional sandstone and quartzite beds use dripstone, diorite, granite, and
calcite as visual proxies. The coastal and mesa palettes place sandstone blocks.

### Editing regional palettes

Open **World → Strata Settings → Regional Palettes** and select one of the nine
sequences. Edit the block IDs directly or use **Add** to search registered
blocks. List IDs in the order you want them layered. Primary blocks replace
the dominant beds, secondary blocks replace other beds and lenses, and
contrast blocks go into seams. The existing seam settings control those
seams. Clear a field to restore its default or use **Reset Palette** to reset
all three fields and the spawn weight for the selected sequence.

**Spawn weight** controls how often the sequence is picked for a province.
The default is 1, and the editor accepts whole numbers from 0 to 100. A
weight of 3 makes the sequence three times as likely as one with weight 1
when both belong to the same eligible family. Zero disables the sequence.
If all volcanic options are disabled, a province uses its eligible crystalline
or sedimentary family. If all crystalline options are disabled, it uses the
sedimentary family. Keep at least one sedimentary sequence enabled.

The preview shows the selected sequence even at weight 0. Use custom weights
when creating a world to keep the geology consistent across chunk boundaries.

The full-palette preview updates as soon as a list is valid. Click **Done**
in the palette editor, then **Done** in Strata Settings to apply the preset
to the world being created. The generated world also uses the
**Ore Compatible Stone Only** setting when choosing placed blocks.

In preset JSON, the same settings live under `miscellaneous.geology.regionalPalettes`.
Entries are keyed by the snake-case sequence name. Empty or omitted lists
use the built-in blocks. Reopen or reselect a preset after editing its file.

```json
{
  "black_shale_basin": {
    "weight": 3,
    "primary": ["minecraft:blackstone", "minecraft:deepslate"],
    "secondary": ["minecraft:smooth_basalt"],
    "contrast": ["minecraft:gray_terracotta"]
  }
}
```

**Ore Compatible Stone Only** uses ore-replaceable blocks for the shallow
strata and keeps the inherited deep deepslate. Turn it off to see the full
palette and trace formations through the deep rock. Full-palette blocks can
change where vanilla ores find suitable host rock.

The corresponding JSON fields are `miscellaneous.strataDecorator` and
`miscellaneous.structuredStrata`. Tilt and folding, fault throw, intrusion and
unconformity toggles, and bed, seam, and lens dimensions control the
appearance of the rock. Connected Volcanoes is the setting that changes terrain shape at selected volcanic cones.

**Strata Settings** has separate toggles for igneous dikes, plutons, diapirs,
sills, and xenoliths. Intrusions cluster in magmatically active regions.
Plutons form lobed granite or diorite bodies with darker margins and intermittent
contrasting veins. Regional uplift brings some plutons to higher elevations.
Diapirs have a wide cap and a leaning andesite feeder. Sills trace folded beds and can connect to a dike.
The upper sill can thicken into a laccolith that lifts the overlying beds.
Some sills climb a fault and continue along the next bed up. Heat from an intrusion alters the surrounding country
rock, forming marble next to limestone, quartzite next to sandstone, and dark
hornfels in other hosts. Xenoliths are fragments of local country rock entrained
inside plutons. **Next Cross-Section** centers the preview horizontally and vertically
on each enabled formation. Hover over the rock to see its name and material.
In newly generated chunks, look for these bodies where slopes, ravines, and
caves expose rock. The four formation toggles default to off
and are saved under `miscellaneous.geology.igneous`. Dikes use the existing
`miscellaneous.geology.intrusions` field.

**Regional Event History** varies the age of intrusions by region. Early
bodies and their baked margins are truncated by younger cover, intermediate
bodies cut the cover and are offset by faults, and late bodies cut across
earlier faults. The setting is off by default.

**Connected Volcanoes** gives selected volcanic terrain regions a cone and
crater centered above a buried chamber and feeder. Two ash beds taper away
from the vent, and rivers and erosion can expose them. This option uses the
terrain's volcano weight and is off by default. These terrain-dependent
formations are visible in generated worlds. The Strata Settings
cross-section shows the sills and regional event history.

The two options are stored as `regionalHistory` and `volcanicSystems` under
`miscellaneous.geology.igneous`.

The following controls apply when **Structured Rock Layers** is enabled. Set an
individual control to zero to disable it.

| Setting | Preset field under `miscellaneous.geology.decoration` | Effect |
| --- | --- | --- |
| Cliff Accent Strength | `cliffAccents` (0–1) | Widens existing contrast seams near steep surfaces. |
| Regional Bed Variation | `regionalBeds` (0–1) | Varies the spacing of contacts and can add occasional marker seams. |
| Terrain Palette Strength | `terrainPalettes` (0–1) | Adds patches of sandstone near sea level on coasts and ash-colored rock on volcanic terrain. |
| Mesa Layer Depth | `mesaDepth` (0–64 blocks) | Adds terracotta and red sandstone where the badlands surface rule leaves stone available. |

Badlands preserve their biome surface materials. Mesa depth controls how far
the mesa palette extends into exposed stone. Regional rock continues below it.
The mesa palette requires **Ore Compatible Stone Only** to be off.

The outcrop sliders accept values from zero to one. The corresponding preset
fields are under `miscellaneous.geology.decoration.outcrops`.

| Setting | Preset field | Effect |
| --- | --- | --- |
| Bedding Weathering | `weathering` | Adds weathered patches to exposed rock where the terrain surface follows the dip of the bed, including short steps along the slope. |
| Ledge Partings | `partings` | Traces basal contacts across shelf-backed cliffs. Higher values extend the seam farther from the foot of the ledge and allow it to reach two blocks thick. Values above 0.5 can also trace the base of the upper group of beds. |
| Sandstone Cross-Bedding | `crossBedding` | Adds short angled bands inside exposed sandstone from the mesa or coastal palette. |

Cross-bedding requires the full palette and exposed sandstone from the badlands
mesa or coastal palette.
Biome cover, including vanilla badlands terracotta, keeps priority. The outcrop
sliders use the generated height field to select block materials.
Look for weathering on exposed slabs and terraces. Steep faces that cut across
the beds show their usual rock colors. Grass, snow, and other biome cover take
priority over weathering.

The cross-section shows the underlying beds, including regional variation.
Cliff accents, shallow terrain palettes, and outcrop details depend on the
generated surface and are visible in newly generated chunks.
