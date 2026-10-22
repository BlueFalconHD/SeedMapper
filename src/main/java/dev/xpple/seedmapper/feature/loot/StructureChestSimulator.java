package dev.xpple.seedmapper.feature.loot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.LiquidBlockContainer;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.StructureMode;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.ListPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinPieces;
import net.minecraft.world.level.levelgen.structure.structures.WoodlandMansionPieces;
import net.minecraft.world.level.levelgen.structure.templatesystem.CappedProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Predicts the loot containers of a structure and their loot seeds by
 * replaying the random calls the game makes when it places the structure
 * pieces during feature generation.
 * <p>
 * For every chunk, the game creates a random with a seed that only depends
 * on the world seed, the chunk position and the generation step and index
 * of the structure (see {@code ChunkGenerator#applyBiomeDecoration}). All
 * pieces that intersect the chunk are then placed in order using this
 * random, where every piece only places blocks inside the chunk. For the
 * structures supported by this class, the only random calls are the
 * {@code nextLong} calls that produce loot seeds, and the placement of
 * features by jigsaw structures. The latter depends on the blocks of the
 * world and therefore makes the rest of the chunk unpredictable.
 */
public final class StructureChestSimulator {

    private static final Map<Block, Boolean> IS_RANDOMIZABLE_CONTAINER = new ConcurrentHashMap<>();

    private final WorldgenContext context;
    private final StructureStart start;
    private final LootFilter lootFilter;
    private final ServerLevelAccessor processorLevel;
    private final Map<BlockPos, SimulatedChest> chests = new LinkedHashMap<>();
    private @Nullable VanillaTerrain terrain = null;

    private StructureChestSimulator(WorldgenContext context, StructureStart start, LootFilter lootFilter) {
        this.context = context;
        this.start = start;
        this.lootFilter = lootFilter;
        this.processorLevel = createProcessorLevel(context.worldgen().registryAccess(), context.heightAccessor());
    }

    public static List<SimulatedChest> simulate(WorldgenContext context, StructureStart start) {
        return simulate(context, start, (_, _) -> true);
    }

    /**
     * Simulates the structure, but may omit containers whose loot does not
     * pass the filter. This is used to avoid generating the terrain, which
     * is expensive, for chunks that only contain irrelevant containers.
     */
    public static List<SimulatedChest> simulate(WorldgenContext context, StructureStart start, LootFilter lootFilter) {
        return new StructureChestSimulator(context, start, lootFilter).simulate();
    }

    private List<SimulatedChest> simulate() {
        Structure structure = this.start.getStructure();
        int step = structure.step().ordinal();
        int index = getStructureIndex(this.context.worldgen().registryAccess(), structure);

        // see StructureStart#placeInChunk
        List<StructurePiece> pieces = this.start.getPieces();
        BoundingBox centerBB = pieces.getFirst().getBoundingBox();
        BlockPos centerPos = centerBB.getCenter();
        BlockPos referencePos = new BlockPos(centerPos.getX(), centerBB.minY(), centerPos.getZ());

        // see ChunkGenerator#createReferences
        BoundingBox startBB = this.start.getBoundingBox();
        LevelHeightAccessor heightAccessor = this.context.heightAccessor();
        for (int chunkX = SectionPos.blockToSectionCoord(startBB.minX()); chunkX <= SectionPos.blockToSectionCoord(startBB.maxX()); chunkX++) {
            for (int chunkZ = SectionPos.blockToSectionCoord(startBB.minZ()); chunkZ <= SectionPos.blockToSectionCoord(startBB.maxZ()); chunkZ++) {
                ChunkPos chunkPos = new ChunkPos(chunkX, chunkZ);
                // see ChunkGenerator#getWritableArea
                BoundingBox chunkBB = new BoundingBox(chunkPos.getMinBlockX(), heightAccessor.getMinY() + 1, chunkPos.getMinBlockZ(), chunkPos.getMaxBlockX(), heightAccessor.getMaxY(), chunkPos.getMaxBlockZ());
                if (!this.mayPlaceMatchingContainers(pieces, chunkBB, this.createChunkRandom(chunkPos, index, step))) {
                    continue;
                }
                ChunkRandom chunkRandom = this.createChunkRandom(chunkPos, index, step);
                PlacedBlocks placedBlocks = new PlacedBlocks();
                for (StructurePiece piece : pieces) {
                    if (piece.getBoundingBox().intersects(chunkBB)) {
                        this.simulatePiece(piece, chunkBB, referencePos, chunkRandom, placedBlocks);
                    }
                }
            }
        }

        return List.copyOf(this.chests.values());
    }

    /**
     * See {@code ChunkGenerator#applyBiomeDecoration}.
     */
    private ChunkRandom createChunkRandom(ChunkPos chunkPos, int index, int step) {
        WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(RandomSupport.generateUniqueSeed()));
        long decorationSeed = random.setDecorationSeed(this.context.seed(), chunkPos.getMinBlockX(), chunkPos.getMinBlockZ());
        random.setFeatureSeed(decorationSeed, index, step);
        return new ChunkRandom(random);
    }

    /**
     * Chunks are simulated independently, so chunks without matching
     * containers can be skipped. This is only checked for ocean ruins, as
     * simulating them requires the terrain, which is expensive to generate.
     * <p>
     * Ocean ruins only place containers at their chest data markers. The
     * height of a piece is not known before the terrain is generated, but
     * the chunk spans the entire height of the world, so the data markers
     * inside the chunk do not depend on it. Every chest data marker takes a
     * loot seed, so the loot seeds are known as well. The terrain only
     * determines the positions of the chests, and which chests replace
     * chests of previous pieces.
     */
    private boolean mayPlaceMatchingContainers(List<StructurePiece> pieces, BoundingBox chunkBB, ChunkRandom random) {
        for (StructurePiece piece : pieces) {
            if (!(piece instanceof OceanRuinPieces.OceanRuinPiece oceanRuinPiece)) {
                return true;
            }
            if (!piece.getBoundingBox().intersects(chunkBB)) {
                continue;
            }
            StructurePlaceSettings settings = oceanRuinPiece.placeSettings();
            settings.setBoundingBox(chunkBB);
            StructureTemplate template = oceanRuinPiece.template();
            // other blocks with block entity data could be containers, whose placement depends on the height
            if (!template.palettes.isEmpty() && settings.getRandomPalette(template.palettes, oceanRuinPiece.templatePosition()).blocks().stream().anyMatch(blockInfo -> blockInfo.nbt() != null && !blockInfo.state().is(Blocks.STRUCTURE_BLOCK))) {
                return true;
            }
            Identifier lootTable = (oceanRuinPiece.isLarge ? BuiltInLootTables.UNDERWATER_RUIN_BIG : BuiltInLootTables.UNDERWATER_RUIN_SMALL).identifier();
            for (StructureTemplate.StructureBlockInfo dataMarker : template.filterBlocks(oceanRuinPiece.templatePosition(), settings, Blocks.STRUCTURE_BLOCK)) {
                if (isDataMarker(dataMarker) && dataMarker.nbt().getStringOr("metadata", "").equals("chest") && this.lootFilter.test(lootTable, random.random.nextLong())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @return the index of the structure among the structures of its generation step,
     * see {@code ChunkGenerator#applyBiomeDecoration}
     */
    private static int getStructureIndex(RegistryAccess registryAccess, Structure structure) {
        int index = 0;
        for (Structure other : registryAccess.lookupOrThrow(Registries.STRUCTURE)) {
            if (other == structure) {
                return index;
            }
            if (other.step() == structure.step()) {
                index++;
            }
        }
        throw new IllegalArgumentException("Unregistered structure " + structure);
    }

    private void simulatePiece(StructurePiece piece, BoundingBox chunkBB, BlockPos referencePos, ChunkRandom random, PlacedBlocks placedBlocks) {
        switch (piece) {
            case PoolElementStructurePiece poolPiece -> this.simulatePoolElement(poolPiece.getElement(), poolPiece.getPosition(), poolPiece.getRotation(), poolPiece.liquidSettings, chunkBB, referencePos, random);
            case WoodlandMansionPieces.WoodlandMansionPiece mansionPiece -> {
                // see WoodlandMansionPiece#handleDataMarker and StructurePiece#createChest
                this.simulateTemplatePiece(mansionPiece, mansionPiece.templatePosition(), referencePos, chunkBB, random, (metadata, pos) -> {
                    if (metadata.startsWith("Chest") && chunkBB.isInside(pos) && !this.chests.containsKey(pos)) {
                        this.placeContainer(pos, mansionPiece.templateName, BuiltInLootTables.WOODLAND_MANSION.identifier(), random);
                    }
                });
            }
            case OceanRuinPieces.OceanRuinPiece oceanRuinPiece -> this.simulateOceanRuinPiece(oceanRuinPiece, chunkBB, referencePos, random, placedBlocks);
            default -> throw new IllegalArgumentException("Unsupported structure piece " + piece);
        }
    }

    /**
     * See {@code StructurePoolElement#place}. Note that vanilla pool elements do not handle data markers.
     */
    private boolean simulatePoolElement(StructurePoolElement element, BlockPos position, Rotation rotation, LiquidSettings liquidSettings, BoundingBox chunkBB, BlockPos referencePos, ChunkRandom random) {
        return switch (element) {
            case SinglePoolElement singlePoolElement -> {
                StructureTemplate template = singlePoolElement.getTemplate(this.context.worldgen().structureTemplateManager());
                StructurePlaceSettings settings = singlePoolElement.getSettings(rotation, chunkBB, liquidSettings, false);
                yield this.simulatePlaceInWorld(template, position, referencePos, settings, singlePoolElement.getTemplateLocation().toString(), random);
            }
            case ListPoolElement listPoolElement -> {
                for (StructurePoolElement subElement : listPoolElement.elements) {
                    if (!this.simulatePoolElement(subElement, position, rotation, liquidSettings, chunkBB, referencePos, random)) {
                        yield false;
                    }
                }
                yield true;
            }
            case EmptyPoolElement _ -> true;
            default -> {
                // feature pool elements place features using the random, which depends on the world
                random.unpredictable = true;
                yield true;
            }
        };
    }

    /**
     * See {@code TemplateStructurePiece#postProcess}.
     */
    private void simulateTemplatePiece(TemplateStructurePiece piece, BlockPos templatePosition, BlockPos referencePos, BoundingBox chunkBB, ChunkRandom random, DataMarkerHandler dataMarkerHandler) {
        StructurePlaceSettings settings = piece.placeSettings();
        settings.setBoundingBox(chunkBB);
        StructureTemplate template = piece.template();
        if (!this.simulatePlaceInWorld(template, templatePosition, referencePos, settings, piece.templateName, random)) {
            return;
        }
        // only data markers inside the chunk are returned
        for (StructureTemplate.StructureBlockInfo dataMarker : template.filterBlocks(templatePosition, settings, Blocks.STRUCTURE_BLOCK)) {
            if (isDataMarker(dataMarker)) {
                dataMarkerHandler.handle(dataMarker.nbt().getStringOr("metadata", ""), dataMarker.pos());
            }
        }
    }

    /**
     * See {@code StructureTemplate#placeInWorld}. Only blocks that have
     * block entity data can become loot containers, because processors of
     * vanilla structures never turn blocks into loot containers. Other blocks
     * only matter if they replace a previously placed container.
     */
    private boolean simulatePlaceInWorld(StructureTemplate template, BlockPos position, BlockPos referencePos, StructurePlaceSettings settings, String pieceName, ChunkRandom random) {
        if (template.palettes.isEmpty()) {
            return false;
        }
        List<StructureTemplate.StructureBlockInfo> blockInfoList = settings.getRandomPalette(template.palettes, position).blocks();
        if (blockInfoList.isEmpty() && (settings.isIgnoreEntities() || template.entityInfoList.isEmpty())) {
            return false;
        }
        if (template.getSize().getX() < 1 || template.getSize().getY() < 1 || template.getSize().getZ() < 1) {
            return false;
        }
        boolean mayReplaceContainers = this.chests.keySet().stream().anyMatch(template.getBoundingBox(settings, position)::isInside);
        List<StructureTemplate.StructureBlockInfo> relevantBlockInfoList = blockInfoList.stream()
            .filter(blockInfo -> blockInfo.nbt() != null || mayReplaceContainers && this.chests.containsKey(StructureTemplate.calculateRelativePosition(settings, blockInfo.pos()).offset(position)))
            .toList();
        for (StructureTemplate.StructureBlockInfo blockInfo : this.processBlockInfos(position, referencePos, settings, relevantBlockInfoList)) {
            this.placeTemplateBlock(blockInfo, blockInfo.state().mirror(settings.getMirror()).rotate(settings.getRotation()), pieceName, random);
        }
        return true;
    }

    /**
     * See {@code StructureTemplate#placeInWorld}. Every block entity data of
     * a loot container gets a loot seed, even if it has no loot table.
     */
    private void placeTemplateBlock(StructureTemplate.StructureBlockInfo blockInfo, BlockState state, String pieceName, ChunkRandom random) {
        if (blockInfo.nbt() == null || !isRandomizableContainer(state)) {
            this.chests.remove(blockInfo.pos());
            return;
        }
        Identifier lootTable = blockInfo.nbt().read(RandomizableContainer.LOOT_TABLE_TAG, Identifier.CODEC).orElse(null);
        if (lootTable == null) {
            this.chests.remove(blockInfo.pos());
            random.nextLootSeed();
        } else {
            this.placeContainer(blockInfo.pos(), pieceName, lootTable, random);
        }
    }

    /**
     * See {@code StructureTemplate#processBlockInfos}. Only blocks inside the
     * chunk are placed, so other blocks need not be processed. The capped
     * processor is skipped, as it requires a server level. Vanilla structures
     * only use it to create suspicious blocks, which are not loot containers.
     */
    private List<StructureTemplate.StructureBlockInfo> processBlockInfos(BlockPos position, BlockPos referencePos, StructurePlaceSettings settings, List<StructureTemplate.StructureBlockInfo> blockInfoList) {
        BoundingBox chunkBB = settings.getBoundingBox();
        List<StructureTemplate.StructureBlockInfo> originalBlockInfoList = new ArrayList<>();
        List<StructureTemplate.StructureBlockInfo> processedBlockInfoList = new ArrayList<>();
        for (StructureTemplate.StructureBlockInfo blockInfo : blockInfoList) {
            BlockPos blockPos = StructureTemplate.calculateRelativePosition(settings, blockInfo.pos()).offset(position);
            if (chunkBB != null && !chunkBB.isInside(blockPos)) {
                continue;
            }
            StructureTemplate.StructureBlockInfo processedBlockInfo = new StructureTemplate.StructureBlockInfo(blockPos, blockInfo.state(), blockInfo.nbt() != null ? blockInfo.nbt().copy() : null);
            for (StructureProcessor processor : settings.getProcessors()) {
                processedBlockInfo = processor.processBlock(this.processorLevel, position, referencePos, blockInfo.pos(), processedBlockInfo, settings);
                if (processedBlockInfo == null) {
                    break;
                }
            }
            if (processedBlockInfo != null) {
                processedBlockInfoList.add(processedBlockInfo);
                originalBlockInfoList.add(blockInfo);
            }
        }
        for (StructureProcessor processor : settings.getProcessors()) {
            if (!(processor instanceof CappedProcessor)) {
                processedBlockInfoList = processor.finalizeProcessing(this.processorLevel, position, referencePos, originalBlockInfoList, processedBlockInfoList, settings);
            }
        }
        return processedBlockInfoList;
    }

    /**
     * See {@code OceanRuinPiece#postProcess}. An ocean ruin consists of
     * multiple overlapping pieces that each determine their height based on
     * the blocks placed by the previous pieces. Each piece places a chest at
     * the same relative position, so depending on the heights, pieces either
     * replace the chest of a previous piece, or add another chest.
     */
    private void simulateOceanRuinPiece(OceanRuinPieces.OceanRuinPiece piece, BoundingBox chunkBB, BlockPos referencePos, ChunkRandom random, PlacedBlocks placedBlocks) {
        BlockPos templatePosition = this.getOceanRuinTemplatePosition(piece, placedBlocks);
        StructurePlaceSettings settings = piece.placeSettings();
        settings.setBoundingBox(chunkBB);
        StructureTemplate template = piece.template();
        if (template.palettes.isEmpty() || template.getSize().getX() < 1 || template.getSize().getY() < 1 || template.getSize().getZ() < 1) {
            return;
        }
        List<StructureTemplate.StructureBlockInfo> blockInfoList = settings.getRandomPalette(template.palettes, templatePosition).blocks();
        if (blockInfoList.isEmpty() && (settings.isIgnoreEntities() || template.entityInfoList.isEmpty())) {
            return;
        }
        // see StructureTemplate#placeInWorld, all blocks are placed as they affect the height of the following pieces
        List<BlockPos> toFill = new ArrayList<>();
        List<BlockPos> lockedFluids = new ArrayList<>();
        for (StructureTemplate.StructureBlockInfo blockInfo : this.processBlockInfos(templatePosition, referencePos, settings, blockInfoList)) {
            BlockPos pos = blockInfo.pos();
            FluidState previousFluidState = settings.shouldApplyWaterlogging() ? placedBlocks.getFluidState(pos) : null;
            BlockState state = blockInfo.state().mirror(settings.getMirror()).rotate(settings.getRotation());
            placedBlocks.setBlock(pos, state);
            this.placeTemplateBlock(blockInfo, state, piece.templateName, random);
            if (previousFluidState != null) {
                if (state.getFluidState().isSource()) {
                    lockedFluids.add(pos);
                } else if (state.getBlock() instanceof LiquidBlockContainer) {
                    placedBlocks.placeLiquid(pos, state, previousFluidState);
                    if (!previousFluidState.isSource()) {
                        toFill.add(pos);
                    }
                }
            }
        }
        boolean filled = true;
        Direction[] directions = new Direction[]{Direction.UP, Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
        while (filled && !toFill.isEmpty()) {
            filled = false;
            Iterator<BlockPos> iterator = toFill.iterator();
            while (iterator.hasNext()) {
                BlockPos pos = iterator.next();
                FluidState toPlace = placedBlocks.getFluidState(pos);
                for (int i = 0; i < directions.length && !toPlace.isSource(); i++) {
                    BlockPos neighborPos = pos.relative(directions[i]);
                    FluidState neighbor = placedBlocks.getFluidState(neighborPos);
                    if (neighbor.isSource() && !lockedFluids.contains(neighborPos)) {
                        toPlace = neighbor;
                    }
                }
                if (toPlace.isSource()) {
                    BlockState state = placedBlocks.getBlockState(pos);
                    if (state.getBlock() instanceof LiquidBlockContainer) {
                        placedBlocks.placeLiquid(pos, state, toPlace);
                        filled = true;
                        iterator.remove();
                    }
                }
            }
        }

        // see OceanRuinPiece#handleDataMarker
        Identifier lootTable = (piece.isLarge ? BuiltInLootTables.UNDERWATER_RUIN_BIG : BuiltInLootTables.UNDERWATER_RUIN_SMALL).identifier();
        for (StructureTemplate.StructureBlockInfo dataMarker : template.filterBlocks(templatePosition, settings, Blocks.STRUCTURE_BLOCK)) {
            if (!isDataMarker(dataMarker)) {
                continue;
            }
            BlockPos pos = dataMarker.pos();
            switch (dataMarker.nbt().getStringOr("metadata", "")) {
                case "chest" -> {
                    placedBlocks.setBlock(pos, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.WATERLOGGED, placedBlocks.getFluidState(pos).is(FluidTags.WATER)));
                    this.placeContainer(pos, piece.templateName, lootTable, random);
                }
                case "drowned" -> placedBlocks.setBlock(pos, pos.getY() > this.context.generator().getSeaLevel() ? Blocks.AIR.defaultBlockState() : Blocks.WATER.defaultBlockState());
                default -> {
                }
            }
        }
    }

    /**
     * See {@code OceanRuinPiece#postProcess}.
     */
    private BlockPos getOceanRuinTemplatePosition(OceanRuinPieces.OceanRuinPiece piece, PlacedBlocks placedBlocks) {
        BlockPos templatePosition = piece.templatePosition();
        // the worldgen heightmaps are not updated during feature placement, so they only reflect the terrain
        BlockPos pos = new BlockPos(templatePosition.getX(), this.getTerrain().getHeight(Heightmap.Types.OCEAN_FLOOR_WG, templatePosition.getX(), templatePosition.getZ()), templatePosition.getZ());
        BlockPos corner = StructureTemplate.transform(new BlockPos(piece.template().getSize().getX() - 1, 0, piece.template().getSize().getZ() - 1), Mirror.NONE, piece.placeSettings().getRotation(), BlockPos.ZERO).offset(pos);

        // see OceanRuinPiece#getHeight
        int newY = pos.getY();
        int minY = 512;
        int topY = newY - 1;
        int area = 0;
        for (BlockPos p : BlockPos.betweenClosed(pos, corner)) {
            int x = p.getX();
            int z = p.getZ();
            int floorY = pos.getY() - 1;
            BlockPos.MutableBlockPos tempPos = new BlockPos.MutableBlockPos(x, floorY, z);
            BlockState tempState = placedBlocks.getBlockState(tempPos);
            for (FluidState tempFluid = tempState.getFluidState(); (tempState.isAir() || tempFluid.is(FluidTags.WATER) || tempState.is(BlockTags.ICE)) && floorY > this.context.heightAccessor().getMinY() + 1; tempFluid = tempState.getFluidState()) {
                tempPos.set(x, --floorY, z);
                tempState = placedBlocks.getBlockState(tempPos);
            }
            minY = Math.min(minY, floorY);
            if (floorY < topY - 2) {
                area++;
            }
        }
        int width = Math.abs(pos.getX() - corner.getX());
        if (topY - minY > 2 && area > width - 2) {
            newY = minY + 1;
        }
        return new BlockPos(templatePosition.getX(), newY, templatePosition.getZ());
    }

    private VanillaTerrain getTerrain() {
        if (this.terrain == null) {
            this.terrain = new VanillaTerrain(this.context);
        }
        return this.terrain;
    }

    /**
     * Places a container, replacing any container at the same position.
     */
    private void placeContainer(BlockPos pos, String pieceName, Identifier lootTable, ChunkRandom random) {
        this.chests.put(pos.immutable(), new SimulatedChest(pos.immutable(), pieceName, lootTable, random.nextLootSeed()));
    }

    /**
     * See {@code TemplateStructurePiece#postProcess}, which reads the structure mode using the same codec.
     */
    @SuppressWarnings("deprecation")
    private static boolean isDataMarker(StructureTemplate.StructureBlockInfo structureBlock) {
        return structureBlock.nbt() != null && structureBlock.nbt().read("mode", StructureMode.LEGACY_CODEC).orElseThrow() == StructureMode.DATA;
    }

    private static boolean isRandomizableContainer(BlockState state) {
        return IS_RANDOMIZABLE_CONTAINER.computeIfAbsent(state.getBlock(), block -> block instanceof EntityBlock entityBlock && entityBlock.newBlockEntity(BlockPos.ZERO, state) instanceof RandomizableContainer);
    }

    /**
     * Processors only read the world to check if blocks can be replaced.
     * The blocks of the world can not be predicted, so the world is assumed
     * to be empty. In practice, this only matters if a container of a
     * structure would replace a spawner or another chest.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ServerLevelAccessor createProcessorLevel(RegistryAccess registryAccess, LevelHeightAccessor heightAccessor) {
        InvocationHandler handler = (proxy, method, args) -> switch (method.getName()) {
            case "getBlockState" -> Blocks.AIR.defaultBlockState();
            case "getFluidState" -> Fluids.EMPTY.defaultFluidState();
            case "registryAccess" -> registryAccess;
            case "holderLookup" -> registryAccess.lookupOrThrow((ResourceKey) args[0]);
            case "getMinY" -> heightAccessor.getMinY();
            case "getHeight" -> args == null ? heightAccessor.getHeight() : heightAccessor.getMinY();
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == args[0];
            case "toString" -> "SeedMapper processor level";
            default -> {
                if (method.isDefault()) {
                    yield InvocationHandler.invokeDefault(proxy, method, args);
                }
                throw new UnsupportedOperationException(method.toString());
            }
        };
        return (ServerLevelAccessor) Proxy.newProxyInstance(ServerLevelAccessor.class.getClassLoader(), new Class<?>[]{ServerLevelAccessor.class}, handler);
    }

    @FunctionalInterface
    public interface LootFilter {
        /**
         * @return whether the loot generated by the loot table with the loot seed is relevant
         */
        boolean test(Identifier lootTable, long lootSeed);
    }

    @FunctionalInterface
    private interface DataMarkerHandler {
        void handle(String metadata, BlockPos pos);
    }

    /**
     * The blocks placed in a chunk so far, on top of the terrain. Features
     * that were placed before the structure are not taken into account.
     */
    private final class PlacedBlocks {
        private final Map<BlockPos, BlockState> blocks = new HashMap<>();

        private BlockState getBlockState(BlockPos pos) {
            BlockState state = this.blocks.get(pos);
            if (state != null) {
                return state;
            }
            return StructureChestSimulator.this.getTerrain().getBlockState(pos);
        }

        private FluidState getFluidState(BlockPos pos) {
            return this.getBlockState(pos).getFluidState();
        }

        private void setBlock(BlockPos pos, BlockState state) {
            this.blocks.put(pos.immutable(), state);
        }

        /**
         * See {@code SimpleWaterloggedBlock#placeLiquid}.
         */
        private void placeLiquid(BlockPos pos, BlockState state, FluidState fluidState) {
            if (state.hasProperty(BlockStateProperties.WATERLOGGED) && !state.getValue(BlockStateProperties.WATERLOGGED) && fluidState.getType() == Fluids.WATER) {
                this.setBlock(pos, state.setValue(BlockStateProperties.WATERLOGGED, true));
            }
        }
    }

    /**
     * The random of a chunk. Once a feature is placed using this random, the
     * random calls that follow can no longer be predicted.
     */
    private static final class ChunkRandom {
        private final WorldgenRandom random;
        private boolean unpredictable = false;

        private ChunkRandom(WorldgenRandom random) {
            this.random = random;
        }

        private OptionalLong nextLootSeed() {
            long lootSeed = this.random.nextLong();
            return this.unpredictable ? OptionalLong.empty() : OptionalLong.of(lootSeed);
        }
    }
}
