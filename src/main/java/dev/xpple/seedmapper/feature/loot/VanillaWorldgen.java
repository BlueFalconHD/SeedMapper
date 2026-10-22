package dev.xpple.seedmapper.feature.loot;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Collectors;

/**
 * The vanilla worldgen data (structures, template pools, processors,
 * structure templates, loot tables) of the running game version, loaded
 * from the built-in data pack the same way the integrated server does.
 * Using this data instead of reimplementing it guarantees structure pieces
 * are generated exactly like the game generates them.
 */
public final class VanillaWorldgen {

    private static @Nullable VanillaWorldgen instance = null;

    private final ResourceManager resourceManager;
    private final RegistryAccess.Frozen registryAccess;
    private final StructureTemplateManager structureTemplateManager;
    private final Map<Identifier, Optional<String>> lootTableJson = new ConcurrentHashMap<>();

    private VanillaWorldgen() throws IOException {
        // the default data packs of a new world
        PackRepository packRepository = ServerPacksSource.createVanillaTrustedRepository();
        packRepository.reload();
        packRepository.setSelected(WorldDataConfiguration.DEFAULT.dataPacks().getEnabled());
        this.resourceManager = new MultiPackResourceManager(PackType.SERVER_DATA, packRepository.openAllSelected());

        LayeredRegistryAccess<RegistryLayer> initialLayers = RegistryLayer.createRegistryAccess();
        // tags of the static registries (blocks, items, ...) are only used to resolve worldgen data, they are never bound
        List<Registry.PendingTags<?>> staticLayerTags = TagLoader.loadTagsForExistingRegistries(this.resourceManager, initialLayers.getLayer(RegistryLayer.STATIC));
        RegistryAccess.Frozen worldLoadContext = initialLayers.getAccessForLoading(RegistryLayer.WORLD);
        List<HolderLookup.RegistryLookup<?>> worldContextRegistries = TagLoader.buildUpdatedLookups(worldLoadContext, staticLayerTags);
        RegistryAccess.Frozen worldRegistries = RegistryDataLoader.load(this.resourceManager, worldContextRegistries, RegistryDataLoader.WORLD_REGISTRIES, ForkJoinPool.commonPool()).join();
        this.registryAccess = initialLayers.replaceFrom(RegistryLayer.WORLD, worldRegistries).compositeAccess();

        // structure templates are only read from the vanilla data pack, the generated directory remains empty
        Path storageDir = Files.createTempDirectory("seedmapper");
        storageDir.toFile().deleteOnExit();
        LevelStorageSource.LevelStorageAccess storageAccess = LevelStorageSource.createDefault(storageDir).createAccess("templates");
        this.structureTemplateManager = new StructureTemplateManager(this.resourceManager, storageAccess, DataFixers.getDataFixer(), this.registryAccess.lookupOrThrow(Registries.BLOCK));
    }

    public static synchronized VanillaWorldgen get() {
        if (instance == null) {
            try {
                instance = new VanillaWorldgen();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return instance;
    }

    public RegistryAccess.Frozen registryAccess() {
        return this.registryAccess;
    }

    public StructureTemplateManager structureTemplateManager() {
        return this.structureTemplateManager;
    }

    /**
     * @param lootTable the loot table, for example {@code minecraft:chests/woodland_mansion}
     * @return the loot table as stored in the vanilla data pack
     */
    public Optional<String> getLootTableJson(Identifier lootTable) {
        return this.lootTableJson.computeIfAbsent(lootTable, id -> {
            Identifier file = id.withPath(path -> "loot_table/" + path + ".json");
            Optional<Resource> resource = this.resourceManager.getResource(file);
            if (resource.isEmpty()) {
                return Optional.empty();
            }
            try (BufferedReader reader = resource.get().openAsReader()) {
                return Optional.of(reader.lines().collect(Collectors.joining("\n")));
            } catch (IOException e) {
                return Optional.empty();
            }
        });
    }
}
