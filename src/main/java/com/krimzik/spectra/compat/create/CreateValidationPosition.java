package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.TRx.FrequencyEndpoint;
import com.krimzik.spectra.api.TRx.MountedFrequencyEndpoint;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import dev.ryanhcode.sable.companion.SableCompanion;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

public final class CreateValidationPosition {
    private CreateValidationPosition() {}

    public static Vec3 position(ServerLevel level, FrequencyEndpoint endpoint) {
        if (!(endpoint instanceof MountedFrequencyEndpoint mounted)) return null;
        var state = mounted.mountedState();
        if (!(state.owner() instanceof AbstractContraptionEntity entity) || entity.isRemoved() || entity.getContraption() == null) return null;
        var local = state.localPosition();
        var point = entity.toGlobalVector(new Vec3(local.x(), local.y(), local.z()), 1.0f);
        var parent = SableCompanion.INSTANCE.getContaining(level, entity.position());
        return parent == null ? point : parent.logicalPose().transformPosition(point);
    }
}
