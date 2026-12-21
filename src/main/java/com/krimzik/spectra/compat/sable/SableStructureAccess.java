package com.krimzik.spectra.compat.sable;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.server.level.ServerLevel;

import java.util.List;

public final class SableStructureAccess {
    private static final boolean AVAILABLE = available();

    private SableStructureAccess() {}

    private static boolean available() {
        try {
            Class.forName("dev.ryanhcode.sable.api.sublevel.SubLevelContainer", false, SableStructureAccess.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException exception) {
            return false;
        }
    }

    public static boolean hasLoadedSublevels(ServerLevel level) {
        return AVAILABLE && Native.hasLoadedSublevels(level);
    }

    public static List<? extends SubLevelAccess> loadedSublevelsOrNull(ServerLevel level) {
        return AVAILABLE ? Native.loadedSublevelsOrNull(level) : null;
    }

    public static int loadedSublevelCount(ServerLevel level) {
        return AVAILABLE ? Native.loadedSublevelCount(level) : 0;
    }

    public static boolean isLiveNativeSublevel(SubLevelAccess access) {
        return AVAILABLE && Native.isLiveNativeSublevel(access);
    }

    public static boolean isRemovedNativeSublevel(SubLevelAccess access) {
        return AVAILABLE && Native.isRemovedNativeSublevel(access);
    }

    public static BoundingBox3ic plotBoundsOrNull(SubLevelAccess access) {
        return AVAILABLE ? Native.plotBoundsOrNull(access) : null;
    }

    private static final class Native {
        static int loadedSublevelCount(ServerLevel level) {
            var container = SubLevelContainer.getContainer(level);
            return container == null ? 0 : container.getLoadedCount();
        }

        static boolean isLiveNativeSublevel(SubLevelAccess access) {
            return access instanceof SubLevel ship && !ship.isRemoved();
        }

        static boolean isRemovedNativeSublevel(SubLevelAccess access) {
            return access instanceof SubLevel ship && ship.isRemoved();
        }

        static BoundingBox3ic plotBoundsOrNull(SubLevelAccess access) {
            return access instanceof SubLevel ship && !ship.isRemoved() ? ship.getPlot().getBoundingBox() : null;
        }

        static boolean hasLoadedSublevels(ServerLevel level) {
            var container = SubLevelContainer.getContainer(level);
            return container != null && container.getLoadedCount() != 0;
        }

        static List<? extends SubLevelAccess> loadedSublevelsOrNull(ServerLevel level) {
            var container = SubLevelContainer.getContainer(level);
            return container == null || container.getLoadedCount() == 0 ? null : container.getAllSubLevels();
        }
    }
}
