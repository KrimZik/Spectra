package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.MountedEndpointState;
import com.krimzik.spectra.api.material.FrequencyMaterialRules;
import com.krimzik.spectra.api.material.StructureProviderRegistry;
import com.krimzik.spectra.api.motion.StructureCoordinateFrame;
import com.krimzik.spectra.api.motion.StructureMotionField;
import com.krimzik.spectra.math.WavePathGeometry.Point;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

final class CreateContraptionCapture implements AutoCloseable {
    private static final Point ZERO = new Point(0, 0, 0);
    private final Object owner;
    private StructureProviderRegistry.Structure registration;
    private CreateMaterialState materials;
    private StructureCoordinateFrame frame;
    private StructureMotionField motion;
    private int tick;
    private long geometryRevision;
    private long materialRevision;
    private boolean continuous;
    private boolean closed;

    CreateContraptionCapture(Object owner) {
        this.owner = Objects.requireNonNull(owner);
    }

    boolean update(Map<BlockPos, StructureBlockInfo> blocks, StructureCoordinateFrame nextFrame, int nextTick, Supplier<StructureProviderRegistry.Provider> provider) {
        if (closed) throw new IllegalStateException("Closed contraption capture");
        long rules = FrequencyMaterialRules.revision();
        boolean changed = materials == null || !materials.matches(blocks);
        var nextMaterials = changed ? CreateMaterialState.capture(blocks) : materials;
        if (nextMaterials.bounds() == null) {
            suspend();
            materials = nextMaterials;
            materialRevision = rules;
            return nextMaterials.empty();
        }

        int elapsed = nextTick - tick;
        boolean sameFrame = frame != null && sameFrame(frame, nextFrame);
        if (sameFrame) nextFrame = frame;
        StructureMotionField nextMotion;
        if (frame == null || elapsed < 0 || elapsed > 1) nextMotion = new StructureMotionField(nextFrame.localOrigin(), ZERO, ZERO, ZERO, ZERO);
        else if (elapsed == 0) nextMotion = motion;
        else if (sameFrame && motion.stationary()) nextMotion = motion;
        else nextMotion = nextFrame.averageMotionFrom(frame, elapsed * 0.05);

        if (registration == null) {
            registration = provider.get().register(owner, nextMaterials.states(), Function.identity(), geometryRevision + 1L, nextMaterials.bounds(), nextFrame, nextMotion);
            geometryRevision++;
        } else {
            if (changed || materialRevision != rules) {
                registration.publishMaterials(nextMaterials.states(), Function.identity(), geometryRevision + 1L, nextMaterials.bounds());
                geometryRevision++;
            }

            if (!sameFrame || !nextMotion.equals(motion)) registration.publishPose(nextFrame, nextMotion);
        }

        continuous = frame != null && elapsed == 1;
        materials = nextMaterials;
        materialRevision = rules;
        frame = nextFrame;
        motion = nextMotion;
        tick = nextTick;
        return true;
    }

    private static boolean sameFrame(StructureCoordinateFrame a, StructureCoordinateFrame b) {
        return a.localOrigin().equals(b.localOrigin()) && a.parentOrigin().equals(b.parentOrigin()) && a.alongX().equals(b.alongX()) && a.alongY().equals(b.alongY()) && a.alongZ().equals(b.alongZ());
    }

    CreateMaterialState materialState() { return registration == null ? null : materials; }

    MountedEndpointState.Capture endpointCapture(Entity entity) {
        if (registration == null || owner != entity) throw new IllegalStateException("Contraption capture is unavailable");
        return new MountedEndpointState.Capture(entity, frame, frame, motion, continuous, tick);
    }

    void suspend() {
        if (registration != null) registration.close();
        registration = null;
        frame = null;
        motion = null;
    }

    @Override
    public void close() {
        if (closed) return;
        suspend();
        materials = null;
        closed = true;
    }
}