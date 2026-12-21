package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.material.WaveMaterialGeometryCache.Bounds;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.HashMap;
import java.util.Map;

final class CreateMaterialState {
    private final Map<BlockPos, BlockState> states;
    private final Bounds bounds;

    private CreateMaterialState(Map<BlockPos, BlockState> states, Bounds bounds) {
        this.states = states;
        this.bounds = bounds;
    }

    static CreateMaterialState capture(Map<BlockPos, StructureBlockInfo> blocks) {
        var states = HashMap.<BlockPos, BlockState>newHashMap(blocks.size());
        int minX = Integer.MAX_VALUE, minY = minX, minZ = minX;
        int maxX = Integer.MIN_VALUE, maxY = maxX, maxZ = maxX;
        for (var entry : blocks.entrySet()) {
            var pos = entry.getKey().immutable();
            states.put(pos, entry.getValue().state());
            minX = Math.min(minX, pos.getX()); minY = Math.min(minY, pos.getY()); minZ = Math.min(minZ, pos.getZ());
            maxX = Math.max(maxX, pos.getX()); maxY = Math.max(maxY, pos.getY()); maxZ = Math.max(maxZ, pos.getZ());
        }

        Bounds bounds = null;
        if (!states.isEmpty()) {
            try {
                bounds = new Bounds(minX, minY, minZ, maxX, maxY, maxZ);
            } catch (IllegalArgumentException ignored) {
            }
        }

        return new CreateMaterialState(states, bounds);
    }

    boolean matches(Map<BlockPos, StructureBlockInfo> blocks) {
        if (states.size() != blocks.size()) return false;
        for (var entry : blocks.entrySet()) {
            if (states.get(entry.getKey()) != entry.getValue().state()) return false;
        }

        return true;
    }

    Map<BlockPos, BlockState> states() { return states; }
    Bounds bounds() { return bounds; }
    boolean empty() { return states.isEmpty(); }
}