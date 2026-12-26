package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.dev.FrequencySignalVisualization.EndpointAnchor;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import dev.ryanhcode.sable.companion.ClientSubLevelAccess;
import dev.ryanhcode.sable.companion.SableCompanion;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

import java.util.function.UnaryOperator;

@org.jetbrains.annotations.ApiStatus.Internal
public final class CreateVisualEndpoint {
    private CreateVisualEndpoint() {}

    public record Marker(Vec3 world, Vec3[] corners) {}

    public static Marker marker(ClientLevel level, EndpointAnchor anchor, float partialTick) {
        if (!(level.getEntity(anchor.entityId()) instanceof AbstractContraptionEntity entity) || entity.isRemoved() || !entity.getUUID().equals(anchor.entityUuid()) || entity.getContraption() == null) return null;
        var parent = SableCompanion.INSTANCE.getContaining(level, entity.position());
        if (parent == null) return marker(anchor.local(), point -> entity.toGlobalVector(point, partialTick));
        var pose = parent instanceof ClientSubLevelAccess ship ? ship.renderPose(partialTick) : parent.logicalPose();
        return pose == null ? null : marker(anchor.local(), point -> pose.transformPosition(entity.toGlobalVector(point, partialTick)));
    }

    static Marker marker(Vec3 center, UnaryOperator<Vec3> transform) {
        Vec3 world = transform.apply(center);
        var corners = new Vec3[8];
        for (int i = 0; i < corners.length; i++) {
            corners[i] = transform.apply(center.add((i & 1) == 0 ? -0.54 : 0.54, (i & 2) == 0 ? -0.54 : 0.54, (i & 4) == 0 ? -0.54 : 0.54));
        }
        return new Marker(world, corners);
    }
}
