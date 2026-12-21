package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

import java.util.Objects;

public final class CreateCoordinateCapture {
    private static final Vec3 PIVOT = new Vec3(0.5, 0.5, 0.5);
    private static final Point LOCAL_ORIGIN = new Point(0.5, 0.5, 0.5);
    private static final Vec3 X = new Vec3(1.0, 0.0, 0.0), Y = new Vec3(0.0, 1.0, 0.0), Z = new Vec3(0.0, 0.0, 1.0);

    private CreateCoordinateCapture() {}

    public static StructureCoordinateFrame captureRelativeToAnchorFrame(AbstractContraptionEntity entity) {
        Objects.requireNonNull(entity);
        if (!(entity.level() instanceof ServerLevel level) || !level.getServer().isSameThread()) throw new IllegalStateException("Contraption capture requires the server thread");
        if (entity.isRemoved() || entity.getContraption() == null) throw new IllegalStateException("Contraption is not available");

        return new StructureCoordinateFrame(LOCAL_ORIGIN, point(entity.toGlobalVector(PIVOT, 1.0f)), point(entity.applyRotation(X, 1.0f)), point(entity.applyRotation(Y, 1.0f)), point(entity.applyRotation(Z, 1.0f)));
    }

    private static Point point(Vec3 v) {
        return new Point(v.x, v.y, v.z);
    }
}