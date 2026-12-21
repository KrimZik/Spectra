package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;

public interface BlockFrequencyEndpoints extends EntityBlock {
    record Endpoints(FrequencyEmitter emitter, FrequencyReceiver receiver) {}

    Endpoints frequencyEndpoints(BlockEntity owner);

    @FunctionalInterface
    interface Tick {
        boolean tick(FrequencyEngine engine, Endpoints endpoints);
    }

    default Tick frequencyTick(BlockEntity owner) {
        return null;
    }
}