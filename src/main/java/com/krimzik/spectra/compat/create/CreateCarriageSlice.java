package com.krimzik.spectra.compat.create;

import com.simibubi.create.content.trains.entity.CarriageContraption;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.HashMap;
import java.util.Map;

final class CreateCarriageSlice {
    private Map<BlockPos, StructureBlockInfo> slice;

    Map<BlockPos, StructureBlockInfo> blocks(ServerLevel level, CarriageContraptionEntity entity) {
        var contraption = (CarriageContraption) entity.getContraption();
        var blocks = contraption.getBlocks();
        var peers = CreateCarriageAccess.otherRepresentations(entity);
        if (peers.isEmpty() && CreateCarriageAccess.whole(level, entity)) {
            slice = null;
            return blocks;
        }
        if (slice == null) slice = new HashMap<>();
        slice.keySet().removeIf(pos -> !blocks.containsKey(pos) || !CreateCarriageAccess.visible(contraption, peers, pos));
        for (var entry : blocks.entrySet()) {
            if (CreateCarriageAccess.visible(contraption, peers, entry.getKey())) slice.put(entry.getKey(), entry.getValue());
        }
        return slice;
    }
}
