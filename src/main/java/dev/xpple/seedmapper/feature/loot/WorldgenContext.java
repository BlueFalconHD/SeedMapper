package dev.xpple.seedmapper.feature.loot;

import com.github.cubiomes.Cubiomes;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Vanilla world generation state of one dimension of one seed. Creating
 * an instance is relatively expensive, so it should be reused for all
 * structures of one operation.
 */
public final class WorldgenContext {

    private final VanillaWorldgen worldgen;
    private final long seed;
    private final ResourceKey<Level> dimension;
    private final ChunkGenerator generator;
    private final BiomeSource biomeSource;
    private final RandomState randomState;
    private final Climate.Sampler climateSampler;
    private final LevelHeightAccessor heightAccessor;

    private WorldgenContext(VanillaWorldgen worldgen, long seed, ResourceKey<Level> dimension, ResourceKey<NoiseGeneratorSettings> noiseSettingsKey, ResourceKey<MultiNoiseBiomeSourceParameterList> parameterListKey, ResourceKey<DimensionType> dimensionTypeKey) {
        this.worldgen = worldgen;
        this.seed = seed;
        this.dimension = dimension;
        RegistryAccess registryAccess = worldgen.registryAccess();
        Holder<NoiseGeneratorSettings> noiseSettings = registryAccess.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(noiseSettingsKey);
        this.biomeSource = MultiNoiseBiomeSource.createFromPreset(registryAccess.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST).getOrThrow(parameterListKey));
        this.generator = new NoiseBasedChunkGenerator(this.biomeSource, noiseSettings);
        this.randomState = RandomState.create(registryAccess.lookupOrThrow(Registries.NOISE), seed, noiseSettings.value());
        this.climateSampler = this.randomState.createClimateSampler(SamplerContext.builder().enableCaches().build());
        DimensionType dimensionType = registryAccess.lookupOrThrow(Registries.DIMENSION_TYPE).getOrThrow(dimensionTypeKey).value();
        this.heightAccessor = LevelHeightAccessor.create(dimensionType.minY(), dimensionType.height());
    }

    /**
     * @return the context, or {@code null} if the dimension is not supported
     */
    public static @Nullable WorldgenContext create(long seed, int dimension, int generatorFlags) {
        VanillaWorldgen worldgen = VanillaWorldgen.get();
        if (dimension == Cubiomes.DIM_OVERWORLD()) {
            ResourceKey<NoiseGeneratorSettings> noiseSettings = (generatorFlags & Cubiomes.LARGE_BIOMES()) != 0 ? NoiseGeneratorSettings.LARGE_BIOMES : NoiseGeneratorSettings.OVERWORLD;
            return new WorldgenContext(worldgen, seed, Level.OVERWORLD, noiseSettings, MultiNoiseBiomeSourceParameterLists.OVERWORLD, BuiltinDimensionTypes.OVERWORLD);
        }
        if (dimension == Cubiomes.DIM_NETHER()) {
            return new WorldgenContext(worldgen, seed, Level.NETHER, NoiseGeneratorSettings.NETHER, MultiNoiseBiomeSourceParameterLists.NETHER, BuiltinDimensionTypes.NETHER);
        }
        return null;
    }

    public VanillaWorldgen worldgen() {
        return this.worldgen;
    }

    public long seed() {
        return this.seed;
    }

    public ChunkGenerator generator() {
        return this.generator;
    }

    public RandomState randomState() {
        return this.randomState;
    }

    public LevelHeightAccessor heightAccessor() {
        return this.heightAccessor;
    }

    /**
     * Generates the structure start of a structure set in a chunk, exactly
     * like {@code ChunkGenerator#createStructures} does. The chunk is
     * assumed to be a placement chunk of the structure set.
     *
     * @return the start, or {@code null} if no structure of the set generates
     */
    public @Nullable StructureStart generateStructureStart(ResourceKey<StructureSet> structureSetKey, ChunkPos chunkPos) {
        StructureSet structureSet = this.worldgen.registryAccess().lookupOrThrow(Registries.STRUCTURE_SET).getOrThrow(structureSetKey).value();
        List<StructureSet.StructureSelectionEntry> structures = structureSet.structures();
        if (structures.size() == 1) {
            return this.tryGenerateStructure(structures.getFirst(), chunkPos);
        }
        List<StructureSet.StructureSelectionEntry> options = new ArrayList<>(structures);
        WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
        random.setLargeFeatureSeed(this.seed, chunkPos.x(), chunkPos.z());
        int total = 0;
        for (StructureSet.StructureSelectionEntry option : options) {
            total += option.weight();
        }
        while (!options.isEmpty()) {
            int choice = random.nextInt(total);
            int index = 0;
            for (StructureSet.StructureSelectionEntry option : options) {
                choice -= option.weight();
                if (choice < 0) {
                    break;
                }
                index++;
            }
            StructureSet.StructureSelectionEntry selected = options.get(index);
            StructureStart start = this.tryGenerateStructure(selected, chunkPos);
            if (start != null) {
                return start;
            }
            options.remove(index);
            total -= selected.weight();
        }
        return null;
    }

    private @Nullable StructureStart tryGenerateStructure(StructureSet.StructureSelectionEntry selected, ChunkPos chunkPos) {
        Structure structure = selected.structure().value();
        StructureStart start = structure.generate(selected.structure(), this.dimension, this.worldgen.registryAccess(), this.generator, this.biomeSource, this.climateSampler, this.randomState, this.worldgen.structureTemplateManager(), this.seed, chunkPos, 0, this.heightAccessor, structure.biomes()::contains);
        return start.isValid() ? start : null;
    }
}
