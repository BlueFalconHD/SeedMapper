package dev.xpple.seedmapper.feature.loot;

import com.github.cubiomes.Cubiomes;
import com.github.cubiomes.LootTableContext;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Loot table contexts created from the loot tables of the vanilla data
 * pack of the running game version. The contexts are not thread safe and
 * are freed when this object is closed.
 */
public final class VanillaLootTables implements AutoCloseable {

    private final Arena arena = Arena.ofConfined();
    private final int version;
    private final Map<Identifier, Optional<MemorySegment>> contexts = new HashMap<>();

    public VanillaLootTables(int version) {
        this.version = version;
    }

    /**
     * @return the loot table context, or {@code null} if the loot table does not exist or can not be parsed
     */
    public @Nullable MemorySegment get(Identifier lootTable) {
        return this.contexts.computeIfAbsent(lootTable, this::create).orElse(null);
    }

    private Optional<MemorySegment> create(Identifier lootTable) {
        VanillaWorldgen worldgen = VanillaWorldgen.get();
        Optional<String> json = worldgen.getLootTableJson(lootTable);
        if (json.isEmpty()) {
            return Optional.empty();
        }
        MemorySegment context = LootTableContext.allocate(this.arena);
        if (Cubiomes.init_loot_table(this.arena.allocateFrom(json.get()), context, this.version) != 0) {
            return Optional.empty();
        }
        // subtables must be resolved in order of appearance
        MemorySegment subtableNames = LootTableContext.unresolved_subtable_names(context);
        for (int i = LootTableContext.subtable_count(context); i < LootTableContext.unresolved_subtable_count(context); i++) {
            String subtableName = subtableNames.getAtIndex(ValueLayout.ADDRESS, i).reinterpret(Long.MAX_VALUE).getString(0);
            Optional<String> subtableJson = worldgen.getLootTableJson(Identifier.parse(subtableName));
            if (subtableJson.isEmpty() || Cubiomes.resolve_subtable(context, this.arena.allocateFrom(subtableName), this.arena.allocateFrom(subtableJson.get())) != 0) {
                Cubiomes.free_loot_table(context);
                return Optional.empty();
            }
        }
        Cubiomes.set_loot_prng_type(context, Cubiomes.JAVA_RANDOM());
        return Optional.of(context);
    }

    @Override
    public void close() {
        this.contexts.values().forEach(context -> context.ifPresent(Cubiomes::free_loot_table));
        this.arena.close();
    }
}
