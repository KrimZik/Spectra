package com.krimzik.spectra.api;

import com.krimzik.spectra.math.WavePathSolver;

import java.util.Locale;
import java.util.concurrent.atomic.LongAccumulator;
import java.util.concurrent.atomic.LongAdder;

final class ReceptionOrderDiagnostics {
    enum AgeRecheckReason { REVALIDATED, CLOCK, MATERIAL_DEPENDENCY, REFLECTION_DEPENDENCY, MOVING_RECEIVER, UNKNOWN_REFLECTION, EMITTER_POPULATION, RECEIVER_CHANGED, EMITTER_CHANGED, INCOMPLETE_POPULATION, CURRENT_MATERIAL_SHIP, CURRENT_REFLECTION_SHIP }
    enum GroupReason { NO_CAPTURE, DIFFERENT_CAPTURE, DEPTH, EMITTER_ORDER }
    enum OrderReason { FORCED, PATH_LIMIT, BATCH_TOO_SMALL, NO_CAPTURE, DEPTH, EMPTY_GEOMETRY, TOO_FEW_PLANES, TILE_TOO_SMALL, SOURCE_MAJOR }

    private final LongAdder[] groups = counters(GroupReason.values().length);
    private final LongAdder[] pairs = counters(OrderReason.values().length);
    private final long[] invalidations = new long[FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.values().length];
    private final LongAccumulator minPlanes = new LongAccumulator(Long::min, Long.MAX_VALUE);
    private final LongAccumulator maxPlanes = new LongAccumulator(Long::max, 0);
    private final LongAccumulator maxSparseTilePlanes = new LongAccumulator(Long::max, 0);
    private final LongAccumulator maxSurfaces = new LongAccumulator(Long::max, 0);
    private final LongAccumulator maxTile = new LongAccumulator(Long::max, 0);
    private final LongAdder largeGeometryPairs = new LongAdder();
    private long ageMotion, ageMaterialShips, ageReflectionShips;
    private final long[] ageRechecks = new long[AgeRecheckReason.values().length];
    private final LongAdder cachePairs = new LongAdder();
    private final LongAdder cacheRepeatedSourcePairs = new LongAdder();
    private final LongAdder cacheImageReusePairs = new LongAdder();
    private final LongAdder cacheBeamReusePairs = new LongAdder();
    private final LongAdder cacheWideCachePairs = new LongAdder();
    private final LongAdder cacheEvaluations = new LongAdder();
    private final LongAdder cacheImageHits = new LongAdder();
    private final LongAdder cacheImageMisses = new LongAdder();
    private final LongAdder cacheUncachedImages = new LongAdder();
    private final LongAdder cacheSelectionChanges = new LongAdder();
    private final LongAdder cacheWideSelectionChanges = new LongAdder();
    private final LongAdder cacheStaticSidePairs = new LongAdder();
    private final LongAdder cacheStaticSidePruned = new LongAdder();
    private final LongAdder cacheCardinalVisibilityPairs = new LongAdder();
    private final LongAdder cacheCardinalVisibilityPruned = new LongAdder();
    private final LongAdder cacheCreditPairs = new LongAdder();
    private final LongAdder cacheCompiledPrefixPlans = new LongAdder();
    private final LongAdder cacheCompiledPrefixPruned = new LongAdder();

    private final LongAdder cacheGroupPairs = new LongAdder();
    private final LongAdder cacheGroupPlans = new LongAdder();
    private final LongAdder cacheGroupRejected = new LongAdder();
    private final LongAdder cacheGroupTerminalReuse = new LongAdder();
    private final LongAdder cacheGroupReceiverTests = new LongAdder();
    private final LongAdder cacheGroupRegionTests = new LongAdder();
    private final LongAdder cacheGroupRegionRejected = new LongAdder();
    private final LongAdder cacheGroupRegionAccepted = new LongAdder();
    private final LongAdder cacheRegionalPlans = new LongAdder(), cacheRegionalHits = new LongAdder(), cacheRegionalPruned = new LongAdder(), cacheRigidPrefixPruned = new LongAdder(), cacheRegionalEmptyHits = new LongAdder();

    boolean workerStagesEnabled;
    static final class WorkerStages {
        long pairs, motionPairs, stationaryReflectionPairs, movingEndpointPairs, reflectionShipPairs, directNanos, pairNanos, motionNanos, stationaryReflectionNanos, geometryPreparationNanos, stationarySpectralPairs, stationarySpectralNanos;
        long jointBatchGroups, jointBatchPairs, jointBatchFallbackPairs, jointBatchReusedCandidates;
    }

    private final LongAdder[] stageTotals = counters(57);

    void recordStages(WorkerStages stages, WavePathSolver.SearchProfile search) {
        long[] values = {1, stages.pairs, stages.motionPairs, stages.stationaryReflectionPairs, stages.pairNanos,
                stages.directNanos, stages.motionNanos, stages.stationaryReflectionNanos, stages.geometryPreparationNanos,
                search.pairs(), search.prepareNanos(), search.searchNanos(), search.rankingNanos(), search.singleNanos(),
                search.geometryNanos(), search.transmissionNanos(), search.selectionNanos(), search.combineNanos(),
                search.evaluated(), search.sideRejected(), search.faceRejected(), search.geometryRejected(), search.selected(),
                search.beamRejected() + search.regionRejected() + search.terminalSideRejected(), stages.movingEndpointPairs, stages.reflectionShipPairs, stages.stationarySpectralPairs, stages.stationarySpectralNanos, stages.jointBatchGroups, stages.jointBatchPairs, stages.jointBatchFallbackPairs, stages.jointBatchReusedCandidates, search.jointPhysicalNanos(), search.jointPhysicalInCombineNanos(), search.jointTopologyGroups(), search.jointTopologyLanes(), search.jointScalarCandidates()};
        for (int i = 0; i < values.length; i++) stageTotals[i].add(values[i]);
        long[] detail = search.jointDetailTotals();
        for (int i = 0; i < detail.length; i++) stageTotals[values.length + i].add(detail[i]);
    }

    String stageSummary() {
        if (!workerStagesEnabled) return "disabled";
        long[] t = new long[stageTotals.length];
        for (int i = 0; i < t.length; i++) t[i] = stageTotals[i].sum();
        double ms = 1.0e-6;
        long combine = Math.max(0L, t[17] - t[33]);
        long solver = t[10] + t[11] + combine + t[32];
        long generation = Math.max(0L, t[11] - t[12] - t[14] - t[15] - t[16]);
        return String.format(Locale.ROOT, "tasks=%d pairs=%d motionPairs=%d movingEndpointPairs=%d reflectionShipPairs=%d stationaryReflectionPairs=%d multiBouncePairs=%d pairMs=%.3f directMaterialMs=%.3f motionInclusiveMs=%.3f stationaryReflectionInclusiveMs=%.3f geometryPreparationMs=%.3f solverMs=%.3f solverPrepareMs=%.3f planeRankingMs=%.3f generationMs=%.3f geometryMs=%.3f reflectedMaterialMs=%.3f selectionMs=%.3f combineDeliveryMs=%.3f singleBounceInclusiveMs=%.3f nonSolverPairMs=%.3f evaluated=%d sideRejected=%d faceRejected=%d geometryRejected=%d selected=%d beamRegionSidePruned=%d stationarySpectralPairs=%d stationarySpectralInclusiveMs=%.3f jointBatchGroups=%d jointBatchPairs=%d jointBatchFallbackPairs=%d jointBatchReusedCandidates=%d jointPhysicalMs=%.3f jointTopologyGroups=%d jointTopologyLanes=%d jointScalarCandidates=%d jointDetailSamples=%d jointDetailCandidates=%d jointDetailMs=%.3f jointDetailSeedMs=%.3f jointDetailPrepareMs=%.3f jointDetailSolveMs=%.3f jointDetailValidateMs=%.3f jointDetailEvaluateMs=%.3f jointDetailAccumulateMs=%.3f jointDetailOtherMs=%.3f jointDetailCollections=%d jointDetailSolverDispatches=%d jointDetailSolverLanes=%d jointDetailSharedDispatchLanes=%d jointDetailPlanarPaths=%d jointDetailAllocatedB=%d jointDetailAllocatedCandidates=%d jointDetailAllocationSamples=%d jointDetailBytesPerCandidate=%.2f jointReceptionAllocationSamples=%d jointReceptionAllocatedPairs=%d jointReceptionAllocatedB=%d jointReceptionBytesPerPair=%.2f", t[0], t[1], t[2], t[24], t[25], t[3], t[9], t[4]*ms, t[5]*ms, t[6]*ms, t[7]*ms, t[8]*ms, solver*ms, t[10]*ms, t[12]*ms, generation*ms, t[14]*ms, t[15]*ms, t[16]*ms, combine*ms, t[13]*ms, Math.max(0L, t[4] - solver - t[5])*ms, t[18], t[19], t[20], t[21], t[22], t[23], t[26], t[27]*ms, t[28], t[29], t[30], t[31], t[32]*ms, t[34], t[35], t[36], t[37], t[38], t[39]*ms, t[40]*ms, t[41]*ms, t[42]*ms, t[43]*ms, t[44]*ms, t[53]*ms, Math.max(0L, t[39] - t[40] - t[41] - t[42] - t[43] - t[44] - t[53])*ms, t[45], t[46], t[47], t[48], t[49], t[52] == 0 ? -1L : t[50], t[51], t[52], t[51] == 0 ? -1.0 : (double) t[50] / t[51], t[54], t[55], t[54] == 0 ? -1L : t[56], t[55] == 0 ? -1.0 : (double) t[56] / t[55]);
    }

    private static LongAdder[] counters(int size) {
        LongAdder[] result = new LongAdder[size];
        for (int i = 0; i < size; i++) result[i] = new LongAdder();
        return result;
    }

    void groupRejected(GroupReason reason) { groups[reason.ordinal()].increment(); }

    void record(OrderReason reason, int count, int rows, WavePathSolver.PreparedSurfaces geometry) {
        pairs[reason.ordinal()].add(count);
        maxTile.accumulate(rows);
        if (geometry == null) return;
        int planes = geometry.planeCount();
        minPlanes.accumulate(planes);
        maxPlanes.accumulate(planes);
        maxSurfaces.accumulate(geometry.surfaceCount());
        maxSparseTilePlanes.accumulate(geometry.sparseTilePlaneCount());
        if (planes > 16) largeGeometryPairs.add(count);
    }

    void invalidated(FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason reason) { invalidations[reason.ordinal()]++; }

    void ageRejected(boolean motion, boolean materialShips, boolean reflectionShips) {
        if (motion) ageMotion++;
        if (materialShips) ageMaterialShips++;
        if (reflectionShips) ageReflectionShips++;
    }

    void recordAgeRecheck(AgeRecheckReason reason) { ageRechecks[reason.ordinal()]++; }

    void recordCache(WavePathSolver.CacheProfile profile) {
        cachePairs.add(profile.pairs());
        cacheRepeatedSourcePairs.add(profile.repeatedSourcePairs());
        cacheImageReusePairs.add(profile.imageReusePairs());
        cacheBeamReusePairs.add(profile.beamReusePairs());
        cacheWideCachePairs.add(profile.wideCachePairs());
        cacheEvaluations.add(profile.evaluations());
        cacheImageHits.add(profile.imageHits());
        cacheImageMisses.add(profile.imageMisses());
        cacheUncachedImages.add(profile.uncachedImages());
        cacheSelectionChanges.add(profile.selectionChanges());
        cacheWideSelectionChanges.add(profile.wideSelectionChanges());
        cacheStaticSidePairs.add(profile.staticSidePairs());
        cacheStaticSidePruned.add(profile.staticSidePruned());
        cacheCardinalVisibilityPairs.add(profile.cardinalVisibilityPairs());
        cacheCardinalVisibilityPruned.add(profile.cardinalVisibilityPruned());
        cacheCompiledPrefixPruned.add(profile.compiledPrefixPruned());
        cacheCompiledPrefixPlans.add(profile.compiledPrefixPlans());
        cacheCreditPairs.add(profile.cacheCreditPairs());
        cacheGroupPairs.add(profile.groupPairs());
        cacheGroupPlans.add(profile.groupPlans());
        cacheGroupRejected.add(profile.groupRejected());
        cacheGroupTerminalReuse.add(profile.groupTerminalReuse());
        cacheGroupReceiverTests.add(profile.groupReceiverTests());
        cacheGroupRegionTests.add(profile.groupRegionTests());
        cacheGroupRegionRejected.add(profile.groupRegionRejected());
        cacheGroupRegionAccepted.add(profile.groupRegionAccepted());
        cacheRegionalPlans.add(profile.regionalPlans());
        cacheRegionalHits.add(profile.regionalHits());
        cacheRegionalPruned.add(profile.regionalPruned());
        cacheRigidPrefixPruned.add(profile.rigidPrefixPruned());
        cacheRegionalEmptyHits.add(profile.regionalEmptyHits());
    }

    String cacheSummary() {
        return "pairs=" + cachePairs.sum()
                + " repeatedSourcePairs=" + cacheRepeatedSourcePairs.sum()
                + " imageReusePairs=" + cacheImageReusePairs.sum()
                + " beamReusePairs=" + cacheBeamReusePairs.sum()
                + " wideCachePairs=" + cacheWideCachePairs.sum()
                + " evaluations=" + cacheEvaluations.sum()
                + " imageHits=" + cacheImageHits.sum()
                + " imageMisses=" + cacheImageMisses.sum()
                + " uncachedImages=" + cacheUncachedImages.sum()
                + " remapChanges=" + cacheSelectionChanges.sum()
                + " wideSelectionChanges=" + cacheWideSelectionChanges.sum()
                + " staticSidePairs=" + cacheStaticSidePairs.sum()
                + " staticSidePruned=" + cacheStaticSidePruned.sum()
                + " cardinalVisibilityPairs=" + cacheCardinalVisibilityPairs.sum()
                + " cardinalVisibilityPruned=" + cacheCardinalVisibilityPruned.sum()
                + " cacheCreditPairs=" + cacheCreditPairs.sum()
                + " compiledPrefixPlans=" + cacheCompiledPrefixPlans.sum()
                + " compiledPrefixPruned=" + cacheCompiledPrefixPruned.sum()
                + " groupPairs=" + cacheGroupPairs.sum()
                + " groupPlans=" + cacheGroupPlans.sum()
                + " groupRejected=" + cacheGroupRejected.sum()
                + " groupTerminalReuse=" + cacheGroupTerminalReuse.sum()
                + " groupReceiverTests=" + cacheGroupReceiverTests.sum()
                + " groupRegionTests=" + cacheGroupRegionTests.sum()
                + " groupRegionRejected=" + cacheGroupRegionRejected.sum()
                + " groupRegionAccepted=" + cacheGroupRegionAccepted.sum()
                + " regionalPlans=" + cacheRegionalPlans.sum()
                + " regionalHits=" + cacheRegionalHits.sum()
                + " regionalPruned=" + cacheRegionalPruned.sum()
                + " rigidPrefixPruned=" + cacheRigidPrefixPruned.sum()
                + " regionalEmptyHits=" + cacheRegionalEmptyHits.sum();
    }

    String orderSummary() {
        StringBuilder result = new StringBuilder("minPlanes=").append(minPlanes.get() == Long.MAX_VALUE ? 0 : minPlanes.get())
                .append(" maxPlanes=").append(maxPlanes.get()).append(" maxSurfaces=").append(maxSurfaces.get())
                .append(" maxSparseTilePlanes=").append(maxSparseTilePlanes.get())
                .append(" maxTileReceivers=").append(maxTile.get()).append(" largeGeometryPairs=").append(largeGeometryPairs.sum());
        for (OrderReason reason : OrderReason.values()) result.append(" pairs_").append(reason.name().toLowerCase(Locale.ROOT)).append('=').append(pairs[reason.ordinal()].sum());
        for (GroupReason reason : GroupReason.values()) result.append(" groupReject_").append(reason.name().toLowerCase(Locale.ROOT)).append('=').append(groups[reason.ordinal()].sum());
        return result.toString();
    }

    String invalidationSummary() {
        StringBuilder result = new StringBuilder();
        for (var reason : FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.values()) {
            if (!result.isEmpty()) result.append(' ');
            result.append(reason.name().toLowerCase(Locale.ROOT)).append('=').append(invalidations[reason.ordinal()]);
        }
        result.append(" ageMotion=").append(ageMotion).append(" ageMaterialShips=").append(ageMaterialShips).append(" ageReflectionShips=").append(ageReflectionShips).append(" ageRevalidated=").append(ageRechecks[AgeRecheckReason.REVALIDATED.ordinal()]);
        for (AgeRecheckReason reason : AgeRecheckReason.values()) {
            if (reason != AgeRecheckReason.REVALIDATED) result.append(" ageRecheck_").append(reason.name().toLowerCase(Locale.ROOT)).append('=').append(ageRechecks[reason.ordinal()]);
        }
        return result.toString();
    }
}