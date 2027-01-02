package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.material.WaveMaterialGeometryCache.Bounds;
import com.krimzik.spectra.api.material.WaveReceptionReflection.Ship;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.compat.sable.SableStructureAccess;
import com.krimzik.spectra.math.WavePathGeometry;
import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

import java.util.List;

final class SableStructureProvider implements StructureGeometryProvider<SubLevelAccess> {
    static final SableStructureProvider INSTANCE = new SableStructureProvider();

    private SableStructureProvider() {}

    public Object owner(SubLevelAccess source) { return source; }

    public Bounds bounds(SubLevelAccess source) {
        return source.boundingBox() != null && SableStructureAccess.isLiveNativeSublevel(source) ? plotBounds(source) : null;
    }

    public List<? extends SubLevelAccess> candidates(ServerLevel level, Bounds bounds) {
        var center = new Vec3(((double) bounds.minX() + bounds.maxX() + 1.0) * 0.5, ((double) bounds.minY() + bounds.maxY() + 1.0) * 0.5, ((double) bounds.minZ() + bounds.maxZ() + 1.0) * 0.5);
        double range = Math.max((double) bounds.maxX() - bounds.minX() + 1.0, Math.max((double) bounds.maxY() - bounds.minY() + 1.0, (double) bounds.maxZ() - bounds.minZ() + 1.0)) * 0.5;
        return FrequencySableMaterialAttenuation.waveReceiverCandidates(level, center, range);
    }

    public boolean intersects(SubLevelAccess source, Bounds bounds) {
        var box = source.boundingBox();
        if (box == null) return true;
        return !(box.maxX() < bounds.minX() || box.minX() > (double) bounds.maxX() + 1.0 || box.maxY() < bounds.minY() || box.minY() > (double) bounds.maxY() + 1.0 || box.maxZ() < bounds.minZ() || box.minZ() > (double) bounds.maxZ() + 1.0);
    }

    public Ship capture(ServerLevel level, SubLevelAccess source, Bounds local, WaveMaterialGeometryCache cache, MinecraftWaveMediumResolver resolver, FrequencyMaterialWorldSnapshot shared, boolean motion, FrequencyMaterialCaptureProfile profile) {
        var pose = new Pose3d(source.logicalPose());
        if (!validScale(pose)) return null;
        long started = profile == null ? 0L : System.nanoTime();
        var entry = cache.captureShip(level, local, resolver, shared);
        if (profile != null) {
            profile.shipCaptureNanos += System.nanoTime() - started;
            started = System.nanoTime();
        }
        var field = motion ? captureMotion(level, source, local) : null;
        if (profile != null) profile.shipMotionNanos += System.nanoTime() - started;
        return new Ship(source, pose, local, entry, field);
    }

    public boolean currentGeometry(Ship ship, WaveMaterialGeometryCache cache) {
        return ship.source() instanceof SubLevelAccess source && ship.bounds().equals(plotBounds(source)) && cache.current(ship.geometry());
    }

    public boolean currentPose(ServerLevel level, SubLevelAccess source, Ship ship, boolean stationary) {
        return source.boundingBox() != null && ship.bounds().equals(plotBounds(source)) && WaveMaterialGeometry.samePose(ship.pose(), source.logicalPose()) && (!stationary || captureMotion(level, source, ship.bounds()).stationary());
    }

    private static WavePathGeometry.Point pointVelocity(ServerLevel level, SubLevelAccess ship, double x, double y, double z) {
        Vector3d result = SableCompanion.INSTANCE.getVelocity(level, ship, new Vector3d(x, y, z), new Vector3d(0, 0, 0));
        return new WavePathGeometry.Point(result.x(), result.y(), result.z());
    }

    private static StructureMotionField captureMotion(ServerLevel level, SubLevelAccess ship, WaveMaterialGeometryCache.Bounds bounds) {
        double x = ((double) bounds.minX() + bounds.maxX() + 1.0) * 0.5;
        double y = ((double) bounds.minY() + bounds.maxY() + 1.0) * 0.5;
        double z = ((double) bounds.minZ() + bounds.maxZ() + 1.0) * 0.5;
        return StructureMotionField.fromSamples(new WavePathGeometry.Point(x, y, z), pointVelocity(level, ship, x, y, z), pointVelocity(level, ship, x + 1.0, y, z), pointVelocity(level, ship, x, y + 1.0, z), pointVelocity(level, ship, x, y, z + 1.0));
    }

    private static WaveMaterialGeometryCache.Bounds plotBounds(SubLevelAccess ship) {
        var bounds = SableStructureAccess.plotBoundsOrNull(ship);
        return bounds == null ? null : new WaveMaterialGeometryCache.Bounds(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
    }

    private static boolean validScale(Pose3dc pose) {
        var scale = pose.scale();
        return Double.isFinite(scale.x()) && Double.isFinite(scale.y()) && Double.isFinite(scale.z()) && scale.x() > 0.0 && scale.y() > 0.0 && scale.z() > 0.0;
    }
}
