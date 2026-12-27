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
| Red beds | Rust and rose tones in sandstone, siltstone, and mud |
| Delta plain | Taupe siltstone, brown channel sandstone, and packed mud |
| Mesa | Terracotta, orange and ochre claystone, red sandstone, and pale marl bands (badlands biomes) |
| Banded gneiss | Cool blue-gray gneiss with lighter feldspar-rich bands |
| Migmatite | Muted mauve gneiss with rose and granite-pink bands |
| Volcanic arc | Ash gray andesite and tuff |
| Basalt and ash | Olive-gray altered ash with dark basalt flows |

Regional sandstone and quartzite beds use dripstone, diorite, granite, and
calcite as visual proxies. The coastal palette and the badlands Mesa sequence
place sandstone and terracotta blocks.

### Editing regional palettes

Open **World → Strata Settings → Regional Palettes** and select one of the eight
sequences. Edit the block IDs directly or use **Add** to search registered
blocks. List IDs in the order you want them layered. Primary blocks replace the dominant beds, secondary blocks replace other beds and lenses,
contrast blocks go into seams, and shading blocks override crevice and base-contact
shading for that sequence (forming a light-to-dark gradient when multiple blocks are listed).
The existing seam settings control those seams. Clear a field to restore its default or
use **Reset Palette** to reset all four fields and the spawn weight for the selected sequence.

**Spawn weight** controls how often the sequence is picked for a province.
The default is 1, and the editor accepts whole numbers from 0 to 100. A
weight of 3 makes the sequence three times as likely as one with weight 1
when both belong to the same eligible family. Zero disables the sequence.
If all volcanic options are disabled, a province uses its eligible crystalline
or sedimentary family. If all crystalline options are disabled, it uses the
sedimentary family. Keep at least one sedimentary sequence enabled. **Mesa**
is driven automatically by badlands biomes and blends smoothly across their
borders into neighboring rock sequences rather than spawning randomly in
non-badlands provinces.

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
  "mesa": {
    "primary": ["minecraft:terracotta", "minecraft:orange_terracotta"],
    "secondary": ["minecraft:red_sandstone", "minecraft:brown_terracotta"],
    "contrast": ["minecraft:white_terracotta"],
    "shading": ["minecraft:brown_terracotta", "minecraft:gray_terracotta"]
  }
}
```

**Ore Compatible Stone Only** uses ore-replaceable blocks for the shallow
strata and keeps the inherited deep deepslate. It defaults to off so presets
use the full palette and trace formations through the deep rock. Full-palette
blocks can change where vanilla ores find suitable host rock.

The corresponding JSON fields are `miscellaneous.strataDecorator` and
`miscellaneous.structuredStrata`. Tilt and folding, fault throw, intrusion and
unconformity toggles, and bed, seam, and lens dimensions control the
appearance of the rock.

**Strata Settings** has separate toggles for igneous dikes, plutons, diapirs,
and sills. Intrusions form large bodies clustered in magmatically active belts
and beneath stratovolcanoes. Around stratovolcanoes, surrounding sedimentary
strata progressively interleave with volcanic ash and lava beds, while radial
dikes with baked metamorphic margins and flank sills cut outward into the
host rock.
Plutons form lobed granite or diorite bodies with darker margins and intermittent
contrasting veins. Regional uplift brings some plutons to higher elevations.
Diapirs have a wide cap and a leaning andesite feeder. Sills trace folded beds and can connect to a dike.
The upper sill can thicken into a laccolith that lifts the overlying beds.
Some sills climb a fault and continue along the next bed up. Heat from an intrusion alters the surrounding country
rock, forming marble next to limestone, quartzite next to sandstone, and
deepslate hornfels in other hosts. **Next Cross-Section** centers the preview horizontally and vertically
on each enabled formation. Hover over the rock to see its name and material.
In newly generated chunks, look for these bodies where slopes, ravines, and
caves expose rock. The pluton, diapir, and sill toggles default to on
and are saved under `miscellaneous.geology.igneous`. Dikes use the existing
`miscellaneous.geology.intrusions` field.

**Regional Event History** varies the age of intrusions by region. Early
bodies and their baked margins are truncated by younger cover, intermediate
bodies cut the cover and are offset by faults, and late bodies cut across
earlier faults. The setting is on by default and is stored as
`regionalHistory` under `miscellaneous.geology.igneous`. The Strata Settings
cross-section shows the sills and regional event history.

The following controls apply when **Structured Rock Layers** is enabled. Set an
individual control to zero to disable it.

| Setting | Preset field under `miscellaneous.geology.decoration` | Effect |
| --- | --- | --- |
| Cliff Accent Strength | `cliffAccents` (0–1) | Widens existing contrast seams near steep surfaces. |
| Regional Bed Variation | `regionalBeds` (0–1) | Varies the spacing of contacts and can add occasional marker seams. |
| Terrain Palette Strength | `terrainPalettes` (0–1) | Adds patches of sandstone near sea level on coasts and ash-colored rock on volcanic terrain. |

In full-palette mode (**Ore Compatible Stone Only** off), badlands biomes replace
vanilla's flat terracotta bands with the folded and faulted **Mesa** strata
pattern while keeping red sand, coarse dirt, and grass cover. At badlands
borders, Mesa beds interleave smoothly into the neighboring regional sequence.

The outcrop sliders accept values from zero to one. The corresponding preset
fields are under `miscellaneous.geology.decoration.outcrops`.

| Setting | Preset field | Effect |
| --- | --- | --- |
| Bedding Weathering | `weathering` | Adds weathered patches to exposed rock where the terrain surface follows the dip of the bed, including short steps along the slope (defaults to `1.0`). |
| Crevice Shading | `creviceShading` | Shades inward bends, shallow fissures, and the base of exposed stone where it contacts ground or grass (more prominently on rounded terrain). Higher values shade more of the face and can use deeper tones (defaults to `0`, off). |

Biome cover, including vanilla badlands terracotta, keeps priority. The outcrop
sliders use the generated height field to select block materials.
Look for weathering on exposed slabs and terraces. Steep faces that cut across
the beds show their usual rock colors. Grass, snow, and other biome cover take
priority over weathering.

Crevice shading follows exposed cliff faces, the treads of steep, stepped slopes,
and the base of exposed stone where it meets ground or grass, accentuating rounded
hills and outcrops. By default, a palette whose darkest rock is tuff can get
deepslate or basalt streaks, and a palette that reaches blackstone gets blocks of
coal. You can also choose custom **Shading blocks** per sequence in **Regional Palettes**;
when multiple blocks are selected, they are ordered from lighter to darker into a
gradient toward the deepest shaded areas. The decorator compares the
primary, secondary, and contrast materials using vanilla texture colors for
geology materials and map colors for other blocks. **Ore Compatible Stone Only**
limits accents to ore hosts. If no eligible accent is darker than both the
palette and the exposed rock, the face keeps its current material.

The cross-section shows the underlying beds, including regional variation.
Cliff accents, shallow terrain palettes, and outcrop details depend on the
generated surface and are visible in newly generated chunks.

With **Erosion Decorator** and **Structured Rock Layers** enabled, rubble below
steep faces takes its color from the bed exposed uphill. It can spread farther
where the slope flattens and mixes with patches of moss and coarse dirt.
