package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

import java.util.function.Function;

final class CreateParentCapture {
    private static final Point ZERO = new Point(0, 0, 0);
    private static final Point X = new Point(1, 0, 0), Y = new Point(0, 1, 0), Z = new Point(0, 0, 1);
    private Object parent;
    private StructureCoordinateFrame previous;
    private StructureMotionField relativeMotion;
    private int tick;

    record Sample(StructureCoordinateFrame frame, StructureCoordinateFrame materialFrame, StructureMotionField motion, boolean continuous) {}

    Sample capture(ServerLevel level, SubLevelAccess source, StructureCoordinateFrame relative, int nextTick) {
        return capture(source, source.logicalPose(), relative, nextTick, local -> velocity(level, source, local));
    }

    Sample capture(Object source, Pose3dc pose, StructureCoordinateFrame relative, int nextTick, Function<Point, Point> velocity) {
        var anchor = relative.parentOrigin();
        var carrierFrame = new StructureCoordinateFrame(anchor, point(pose.transformPosition(new Vec3(anchor.x(), anchor.y(), anchor.z()))), direction(pose, X), direction(pose, Y), direction(pose, Z));
        var world = carrierFrame.compose(relative);
        var rigid = relative.unitRotation();
        var materialFrame = rigid == relative ? world : carrierFrame.compose(rigid);
        var origin = relative.localOrigin();
        int elapsed = nextTick - tick;
        boolean sameParent = parent == source && previous != null;
        boolean continuous = sameParent && elapsed == 1;
        StructureMotionField localMotion;
        if (continuous) localMotion = relative.averageMotionFrom(previous, 0.05);
        else if (sameParent && elapsed == 0) localMotion = relativeMotion;
        else localMotion = new StructureMotionField(origin, ZERO, ZERO, ZERO, ZERO);

        Point base = velocity.apply(anchor);
        Point x = velocity.apply(add(anchor, relative.alongX()));
        Point y = velocity.apply(add(anchor, relative.alongY()));
        Point z = velocity.apply(add(anchor, relative.alongZ()));
        var carrierMotion = StructureMotionField.fromSamples(origin, base, x, y, z);
        var motion = new StructureMotionField(origin, add(carrierMotion.velocity(), carrierFrame.directionToParent(localMotion.velocity())), add(carrierMotion.alongX(), carrierFrame.directionToParent(localMotion.alongX())), add(carrierMotion.alongY(), carrierFrame.directionToParent(localMotion.alongY())), add(carrierMotion.alongZ(), carrierFrame.directionToParent(localMotion.alongZ())));
        previous = relative;
        relativeMotion = localMotion;
        parent = source;
        tick = nextTick;
        return new Sample(world, materialFrame, motion, continuous);
    }

    private static Point direction(Pose3dc pose, Point direction) {
        var scale = pose.scale();
        var transformed = pose.orientation().transform(new Vector3d(direction.x() * scale.x(), direction.y() * scale.y(), direction.z() * scale.z()));
        return new Point(transformed.x(), transformed.y(), transformed.z());
    }

    private static Point velocity(ServerLevel level, SubLevelAccess parent, Point local) {
        var value = SableCompanion.INSTANCE.getVelocity(level, parent, new Vector3d(local.x(), local.y(), local.z()), new Vector3d());
        if (!Double.isFinite(value.x()) || !Double.isFinite(value.y()) || !Double.isFinite(value.z())) throw new IllegalArgumentException("Nonfinite parent velocity");
        return new Point(value.x(), value.y(), value.z());
    }

    private static Point add(Point a, Point b) {
        return new Point(a.x() + b.x(), a.y() + b.y(), a.z() + b.z());
    }

    private static Point point(Vec3 p) {
        return new Point(p.x, p.y, p.z);
    }
}