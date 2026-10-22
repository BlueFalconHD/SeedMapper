package dev.xpple.seedmapper.seedmap;

import net.minecraft.core.BlockPos;
import net.minecraft.world.SimpleContainer;

import java.util.OptionalLong;

/**
 * @param knownHeight whether the y coordinate of {@code chestPos} is known
 * @param lootSeed the loot seed, or empty if it can not be predicted
 */
public record ChestLootData(int structure, String pieceName, BlockPos chestPos, boolean knownHeight, OptionalLong lootSeed, String lootTable, SimpleContainer container) {
}
