package com.krimzik.spectra.mixin;

import com.krimzik.spectra.dev.FrequencySignalVisualization;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelChunk.class)
public abstract class LevelChunkSignalVisualizationMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void spectra$blockChanged(BlockPos pos, BlockState state, boolean moving, CallbackInfoReturnable<BlockState> callback) {
        BlockState previous = callback.getReturnValue();
        if (previous == null || previous == state) return;
        if (((LevelChunk) (Object) this).getLevel() instanceof ServerLevel level) FrequencySignalVisualization.blockChanged(level, pos, previous, state);
    }
}