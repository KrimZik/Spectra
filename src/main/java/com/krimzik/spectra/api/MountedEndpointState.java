package com.krimzik.spectra.api;

import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.Objects;

public final class MountedEndpointState {
    public record Capture(Entity owner, StructureCoordinateFrame engineFrame, StructureCoordinateFrame worldFrame, StructureMotionField worldMotion, boolean continuous, int tick) {
        public Capture {
            Objects.requireNonNull(owner);
            Objects.requireNonNull(engineFrame);
            Objects.requireNonNull(worldFrame);
            Objects.requireNonNull(worldMotion);
        }

        public Capture(Entity owner, StructureCoordinateFrame engineFrame, StructureCoordinateFrame worldFrame, StructureMotionField worldMotion, boolean continuous) {
            this(owner, engineFrame, worldFrame, worldMotion, continuous, captureTick(owner));
        }
    }

    record Sample(Vec3 position, FrequencyMotionSnapshot motion, int tick) {}

    private final Entity owner;
    private final ServerLevel level;
    private final Point localPosition;
    private Sample sample;

    public MountedEndpointState(Entity owner, Point localPosition, Capture capture) {
        this.owner = Objects.requireNonNull(owner);
        this.localPosition = Objects.requireNonNull(localPosition);
        if (!(owner.level() instanceof ServerLevel serverLevel)) throw new IllegalArgumentException("Mounted endpoint requires a server level");

        level = serverLevel;
        sample = prepare(capture);
    }

    public Entity owner() { return owner; }
    public Point localPosition() { return localPosition; }
    public Vec3 position() { return sample.position(); }

    public FrequencyMotionSnapshot motionSnapshot(ServerLevel level) {
        if (this.level != level) throw new IllegalArgumentException("Mounted endpoint belongs to another level");
        return sample.motion();
    }

    void checkOwner(ServerLevel level) {
        if (this.level != level || owner.level() != level || owner.isRemoved()) throw new IllegalStateException("Mounted endpoint owner is unavailable");
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Mounted endpoint capture requires the server thread");
    }

    void checkRegistration(ServerLevel level) {
        checkOwner(level);
        if (sample.tick() != level.getServer().getTickCount()) throw new IllegalStateException("Mounted endpoint registration requires a current capture");
    }

    Sample prepare(Capture capture) {
        Objects.requireNonNull(capture);
        checkOwner(level);
        if (capture.owner() != owner) throw new IllegalArgumentException("Capture belongs to another structure");
        if (capture.tick() != level.getServer().getTickCount()) throw new IllegalArgumentException("Mounted endpoint capture is stale");

        Point enginePoint = capture.engineFrame().toParent(localPosition);
        Point worldPoint = capture.worldFrame().toParent(localPosition);
        Vec3 position = new Vec3(enginePoint.x(), enginePoint.y(), enginePoint.z());
        Vec3 projected = FrequencySpace.worldPosition(level, position);
        if (!sameCoordinate(projected.x, worldPoint.x()) || !sameCoordinate(projected.y, worldPoint.y()) || !sameCoordinate(projected.z, worldPoint.z())) throw new IllegalArgumentException("Mounted endpoint frame disagrees with engine projection");

        Point velocity = capture.worldMotion().velocityAt(localPosition);
        return new Sample(position, new FrequencyMotionSnapshot(projected.x, projected.y, projected.z, velocity.x(), velocity.y(), velocity.z()), capture.tick());
    }

    void publish(Sample sample) {
        this.sample = sample;
    }

    private static int captureTick(Entity owner) {
        if (!(Objects.requireNonNull(owner).level() instanceof ServerLevel level) || !level.getServer().isSameThread()) throw new IllegalStateException("Mounted endpoint capture requires the server thread");
        return level.getServer().getTickCount();
    }

    private static boolean sameCoordinate(double a, double b) {
        return Double.isFinite(a) && Double.isFinite(b) && Math.abs(a - b) <= Math.max(1.0e-7, 8.0 * Math.max(Math.ulp(a), Math.ulp(b)));
    }
}