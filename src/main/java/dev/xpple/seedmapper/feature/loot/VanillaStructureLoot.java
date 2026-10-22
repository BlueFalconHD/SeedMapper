package dev.xpple.seedmapper.feature.loot;

import com.github.cubiomes.Cubiomes;
import com.google.common.collect.ImmutableMap;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootTable;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Structures whose loot is predicted using the vanilla world generation
 * of the running game version, see {@link StructureChestSimulator}.
 */
public final class VanillaStructureLoot {

    private VanillaStructureLoot() {
    }

    private record StructureInfo(ResourceKey<StructureSet> structureSet, Set<ResourceKey<Structure>> structures, List<ResourceKey<LootTable>> lootTables) {
    }

    private static final Map<Integer, StructureInfo> STRUCTURES = ImmutableMap.<Integer, StructureInfo>builder()
        .put(Cubiomes.Mansion(), new StructureInfo(BuiltinStructureSets.WOODLAND_MANSIONS, Set.of(BuiltinStructures.WOODLAND_MANSION), List.of(BuiltInLootTables.WOODLAND_MANSION)))
        .put(Cubiomes.Ocean_Ruin(), new StructureInfo(BuiltinStructureSets.OCEAN_RUINS, Set.of(BuiltinStructures.OCEAN_RUIN_COLD, BuiltinStructures.OCEAN_RUIN_WARM), List.of(BuiltInLootTables.UNDERWATER_RUIN_BIG, BuiltInLootTables.UNDERWATER_RUIN_SMALL)))
        .put(Cubiomes.Ancient_City(), new StructureInfo(BuiltinStructureSets.ANCIENT_CITIES, Set.of(BuiltinStructures.ANCIENT_CITY), List.of(BuiltInLootTables.ANCIENT_CITY, BuiltInLootTables.ANCIENT_CITY_ICE_BOX)))
        .put(Cubiomes.Bastion(), new StructureInfo(BuiltinStructureSets.NETHER_COMPLEXES, Set.of(BuiltinStructures.BASTION_REMNANT), List.of(BuiltInLootTables.BASTION_TREASURE, BuiltInLootTables.BASTION_OTHER, BuiltInLootTables.BASTION_BRIDGE, BuiltInLootTables.BASTION_HOGLIN_STABLE)))
        .build();

    public static final Set<Integer> SUPPORTED_STRUCTURES = STRUCTURES.keySet();

    /**
     * The vanilla world generation data is that of the running game
     * version, which is the newest version supported by Cubiomes.
     */
    public static boolean isSupported(int structure, int version) {
        return version == Cubiomes.MC_NEWEST() && STRUCTURES.containsKey(structure);
    }

    public static Set<Identifier> getLootTables(int structure) {
        return STRUCTURES.get(structure).lootTables().stream()
            .map(ResourceKey::identifier)
            .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * @param blockX the x coordinate of the structure as returned by Cubiomes
     * @param blockZ the z coordinate of the structure as returned by Cubiomes
     * @return the loot containers of the structure, or {@code null} if the structure does not generate
     */
    public static @Nullable List<SimulatedChest> getChests(WorldgenContext context, int structure, int blockX, int blockZ) {
        return getChests(context, structure, blockX, blockZ, (_, _) -> true);
    }

    /**
     * Like {@link #getChests(WorldgenContext, int, int, int)}, but containers
     * whose loot does not pass the filter may be omitted, which is much faster.
     */
    public static @Nullable List<SimulatedChest> getChests(WorldgenContext context, int structure, int blockX, int blockZ, StructureChestSimulator.LootFilter lootFilter) {
        StructureInfo info = STRUCTURES.get(structure);
        StructureStart start = context.generateStructureStart(info.structureSet(), new ChunkPos(SectionPos.blockToSectionCoord(blockX), SectionPos.blockToSectionCoord(blockZ)));
        if (start == null) {
            return null;
        }
        ResourceKey<Structure> structureKey = context.worldgen().registryAccess().lookupOrThrow(Registries.STRUCTURE).getResourceKey(start.getStructure()).orElseThrow();
        if (!info.structures().contains(structureKey)) {
            // a different structure of the structure set generated here
            return null;
        }
        return StructureChestSimulator.simulate(context, start, lootFilter);
    }
}
