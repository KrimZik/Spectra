package com.krimzik.spectra.api.TRx;

import com.krimzik.spectra.api.MountedEndpointState;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

public interface MountedFrequencyEndpoint extends FrequencyEndpoint {
    MountedEndpointState mountedState();

    @Override
    default Vec3 position() {
        return mountedState().position();
    }

    @Override
    default FrequencyMotionSnapshot motionSnapshot(ServerLevel level) {
        return mountedState().motionSnapshot(level);
    }
}