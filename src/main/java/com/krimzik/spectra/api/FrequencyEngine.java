package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyEndpoint;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.TRx.MountedFrequencyEndpoint;
import com.krimzik.spectra.api.consumers.FrequencyDopplerMatchConsumer;
import com.krimzik.spectra.api.consumers.FrequencyMatchConsumer;
import com.krimzik.spectra.api.consumers.FrequencyReceptionBatchConsumer;
import com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer;
import com.krimzik.spectra.api.material.*;
import com.krimzik.spectra.api.motion.FrequencyMotion;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.motion.FrequencyAccelerationTracker;
import com.krimzik.spectra.api.registration.FrequencyRegistration;
import com.krimzik.spectra.math.*;
import com.krimzik.spectra.propagation.WaveMedium;
import com.krimzik.spectra.compat.sable.SableStructureAccess;
import dev.ryanhcode.sable.companion.SubLevelAccess;

import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import it.unimi.dsi.fastutil.doubles.Double2IntOpenHashMap;
import org.slf4j.Logger;

import static com.krimzik.spectra.math.FrequencyMath.windowSelf;
import static com.krimzik.spectra.math.FrequencyMath.windowCross;
import static com.krimzik.spectra.math.FrequencyMath.sincWindow;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.*;
import java.util.concurrent.atomic.*;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.Function;

public final class FrequencyEngine {
    private static final Logger LOGGER = LogUtils.getLogger();
    private long nextReceiverRefreshWarningTick;

    private final IdentityHashMap<FrequencyEmitter, Double> emitters = new IdentityHashMap<>();
    private long emitterSetRevision;
    private final IdentityHashMap<FrequencyReceiver, ReceiverRegistration> receivers = new IdentityHashMap<>();
    private int subscribedReceiverCount;
    private final ReceiverSubscriptionIndex receiverSubscriptionIndex = new ReceiverSubscriptionIndex();
    private final ReceiverSubscriptionIndex receiverLiveFallbackIndex = new ReceiverSubscriptionIndex();
    private final FrequencySpatialIndex<FrequencyReceiver> receiverSpatialIndex = new FrequencySpatialIndex<>();
    private final LinkedHashSet<ReceiverRegistration> pendingReceiverSpatialRefreshes = new LinkedHashSet<>();
    private final NavigableMap<Double, FrequencyBucket> byFrequency = new TreeMap<>();
    private final NavigableMap<Double, FrequencyBucket> liveByFrequency = new TreeMap<>();
    private final FrequencyBandIndex<FrequencyEmitter> broadbandEmitters = new FrequencyBandIndex<>();
    private final IdentityHashMap<FrequencyEmitter, Double> emitterBandwidths = new IdentityHashMap<>();
    private final FrequencySpatialIndex<FrequencyEmitter> fixedEmitterSpatialIndex = new FrequencySpatialIndex<>();
    private final IdentityHashMap<FrequencyEmitter, Vec3> fixedEmitterPositions = new IdentityHashMap<>();
    private final double[] fixedEmitterBounds = {
            Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY,
            Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY
    };
    private boolean fixedEmitterBoundsDirty;
    private final IdentityHashMap<FrequencyEmitter, EmitterMotionSample> emitterMotionSamples = new IdentityHashMap<>();
    private final IdentityHashMap<FrequencyEmitter, Entity> entityEmitterOwners = new IdentityHashMap<>();
    private final IdentityHashMap<FrequencyEmitter, FrequencyMotionSnapshot> movingEmitters = new IdentityHashMap<>();
    private long movingEmitterTick = Long.MIN_VALUE;
    private long movingEmitterRevision = Long.MIN_VALUE;
    private long movingEmitterGameTime = Long.MIN_VALUE;
    private static final ClassValue<Boolean> DEFAULT_ENDPOINT_MOTION = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("motionSnapshot", ServerLevel.class).getDeclaringClass() == FrequencyEndpoint.class;
            } catch (NoSuchMethodException exception) {
                return false;
            }
        }
    };
    private final Map<Long, Set<FrequencyRegistration>> chunkRegistrations = new HashMap<>();
    private final Map<Entity, Set<FrequencyRegistration>> entityRegistrations = new IdentityHashMap<>();
    private final IdentityHashMap<Entity, ReceiverOwnerPosition> receiverOwnerPositions = new IdentityHashMap<>();
    private final Map<UUID, Set<FrequencyRegistration>> sublevelRegistrations = new HashMap<>();
    private final Map<UUID, Set<ReceiverRegistration>> sublevelReceiverRegistrations = new HashMap<>();

    Runnable sableObserverCleanup;

    private static final class ReceiverOwnerPosition {
        int receiverCount;
        int snapshotTrackingCount;
        boolean initialized;
        double x;
        double y;
        double z;
    }

    private static final class EmitterMotionSample {
        final FrequencyAccelerationTracker tracker = new FrequencyAccelerationTracker();
        long tick = Long.MIN_VALUE;
        FrequencyMotionSnapshot motion;
        FrequencyAccelerationTracker.Acceleration acceleration;
        FrequencyAccelerationTracker.Frame frame;
        UUID sublevelId;
        UUID entityId;
        long teleportEpoch = Long.MIN_VALUE;
    }

    private record SyncArrival(FrequencyEmitter emitter, FrequencySignal signal, Vec3 position, double distanceSquared, double amplitude, double delay, double sourceAmplitude) {}

    private static final class MaterialCandidates {
        final FrequencyReceiver receiver;
        final double rangeMeters;
        List<? extends SubLevelAccess> ships;
        boolean resolved;
        boolean refraction;
        boolean reflectedArrivals;
        List<SyncArrival> arrivals;

        MaterialCandidates(FrequencyReceiver receiver, double rangeMeters) {
            this.receiver = receiver;
            this.rangeMeters = rangeMeters;
        }
    }

    private final ServerLevel level;
    private StructureProviderRegistry structureProviders;
    private long structurePreparationRevision = Long.MIN_VALUE;
    private final MinecraftMaterialPropagation pathAttenuation;
    private final MinecraftCombinedWavePath receptionWave;
    private static final ThreadLocal<MinecraftRefractedWavePath.Result> REFRACTED_RESULT = ThreadLocal.withInitial(MinecraftRefractedWavePath.Result::new);
    private final MinecraftWaveMediumResolver reflectionResolver;
    private final WaveMaterialGeometryCache reflectionGeometry = new WaveMaterialGeometryCache();
    private WaveMaterialGeometryCache visualReflectionGeometry;
    private boolean stopped;
    private int activeQueries;

    private static final int MAX_GROUP_ITEMS = 16384;
    private static final int MAX_GROUP_RECEIVERS = 64;
    private static final int MAX_FRAME_BACKLOG = 128;
    private static final int MAX_QUEUED_RECEPTION = 16384;
    private static final int MAX_RECEPTION_RETRIES = 2;
    private static final long RECEPTION_TICK_BUDGET_NS = 4_000_000L;
    private static final long RECEPTION_BUDGET_HEADROOM_NS = 500_000L;

    private final ArrayDeque<ReceptionRequest> receptionQueue = new ArrayDeque<>();
    FrequencyEngineDiagnostics.ProbeTracking receptionProbeTracking;
    private final ArrayDeque<PreparedReception> stagedReception = new ArrayDeque<>();
    private final ArrayList<PreparedReception> assemblingReception = new ArrayList<>();
    private int assemblingReceptionItems;
    private long receptionContinuousPairNanos = ReceptionWorkOrder.INITIAL_CONTINUOUS_PAIR_NANOS;
    private long receptionContinuousWeightedPairNanos = ReceptionWorkOrder.INITIAL_CONTINUOUS_PAIR_NANOS;
    private final ArrayDeque<ReceptionRequest> syncReception = new ArrayDeque<>();
    private final ArrayDeque<SharedReceptionBatch> activeReception = new ArrayDeque<>();
    private FrequencyReceptionFrameQueue receptionFrameQueue;
    private long receptionWorldEpoch;
    private volatile long receptionObservedGameTick = Long.MIN_VALUE;
    private boolean cancelExpiredMotion = true;
    private long receptionMovingReflectionBatches, receptionMotionExpiryEligibleBatches, receptionMotionExpiredBatches, receptionMotionSkippedPairs;
    private int receptionWaitingRequests;
    private long receptionSupersededRequests;
    private long receptionStaleRetries;
    private long receptionExhaustedReflectionRequests;
    private long receptionObsoleteRetriesAvoided;
    private long receptionDeliveredQueries;
    private long receptionCaptureToDeliveryNanos;
    private long receptionMaxCaptureToDeliveryNanos;
    private long receptionTotalResultAgeTicks;
    private long receptionMaxResultAgeTicks;
    private int submittedReceptionBatches;
    private int peakInFlightReceptionBatches;
    private int adaptiveSyncRequests;
    private long receptionPrepareNanos;
    private long receptionSnapshotNanos;
    private long receptionSnapshotPathsNanos;
    private long receptionSnapshotWorldNanos;
    private long receptionDenseBoundsNanos;
    private long receptionInputBuildNanos;
    private int receptionDenseEligibleBatches;
    private int receptionDenseBlockedLiveBatches;
    private int receptionDenseBlockedPartialBatches;
    private int receptionDenseBlockedShipBatches;
    private int receptionDenseBlockedRevisionBatches;
    private long receptionDenseFastReceivers;
    private long receptionDenseFastPaths;
    private long receptionSourceMajorBatches;
    private long receptionSourceMajorPairs;
    private boolean diagnosticReceiverMajor;
    private boolean diagnosticDisableReceiverGroups, diagnosticFlatReceiverGroups, diagnosticDisableJointBatch, diagnosticDisableJointDiffractionBatch;
    private ReceptionOrderDiagnostics receptionOrderDiagnostics;
    private long receptionSharedFrameReceivers;
    private long receptionSharedFramePaths;
    private long receptionValidationNanos;
    private long receptionMaterialValidationNanos;
    private long receptionEmitterValidationNanos;
    private long receptionDeliveryNanos;
    private long receptionSyncNanos;
    private long receptionMaxSingleValidationNanos;
    private long receptionMaxSingleDeliveryNanos;
    private long receptionMaxSingleSyncNanos;
    private long receptionWorkerNanos;
    private long receptionWorkerCpuNanos;
    private long receptionWorkerCpuSamples;
    private long receptionMainProcessingNanos;
    FrequencyEngineDiagnostics.BudgetWindow receptionBudgetWindow;
    private ThreadMXBean receptionCpuBean;
    private long receptionBatchQueueNanos;
    private long receptionLastWorkerCompletionNanos;
    private long receptionBatchComputeNanos;
    private long receptionBatchReadyNanos;
    private long receptionBatchLatencyNanos;
    private long receptionBatchMaxReadyNanos;
    private int receptionBatchProfileCount;
    private long receptionBatchProfilePairs, receptionBatchProfileReceivers, receptionReusedPairs, receptionSharedReceiverPairs;
    private long receptionBatchPreparationNanos;
    private ReceptionPathSamples receptionPathSamples;
    private ReceptionWorkerSamples receptionWorkerSamples;

    private final AtomicBoolean receptionCompletionQueued = new AtomicBoolean();
    private volatile boolean receptionWakeupsBlocked;
    private boolean receptionProcessing;
    private final FrequencyReceptionPump receptionPump = new FrequencyReceptionPump(this::collectReceptionFramesAndDeliver, this::dispatchReceptionBatchesMeasured, this::deliverSynchronousReception, this::pendingDeliveryReceivers, this::pendingCaptureReceivers);
    private final LongAdder receptionBlockedCompletionSignals = new LongAdder();
    private final LongAdder receptionCoalescedWakeups = new LongAdder();
    private long receptionBudgetDeferrals, receptionReadyBudgetDeferrals;
    private long receptionWakeupQueueNanos, receptionWakeupRuns;
    private int receptionSubmissionWakeups;
    private boolean receptionRoundTiming;
    private long receptionRoundFirstProcessNanos, receptionRoundFirstDispatchNanos, receptionRoundLastDispatchNanos;
    private int receptionRoundBatches, receptionRoundTasks, receptionRoundShipBatches, receptionRoundShipTasks;
    private long receptionRoundShipPairs;

    private long receptionBudgetTick = Long.MIN_VALUE;
    private long receptionBudgetSpentNanos;
    private long receptionRoundPeakBudgetNanos;
    private long receptionDispatchNanos, receptionReflectionCaptureNanos, receptionFrameCollectNanos;
    private long receptionWorkerViewNanos, receptionWorkerPreparedViews;
    private int receptionCompletionWakeups;

    private long receptionTelemetryTick = Long.MIN_VALUE;
    private int receptionTelemetrySlot;
    private long receptionTelemetryPrepareStart;
    private long receptionTelemetrySnapshotStart;
    private long receptionTelemetryValidationStart;
    private long receptionTelemetryDeliveryStart;
    private long receptionTelemetrySyncStart;

    private final long[] receptionActiveTickNanos = new long[256];
    private int receptionActiveTickCount;
    private long receptionMaxTickNanos;

    private int receptionHeadBlockedTicks;
    private long receptionLastHeadBlockedTick = Long.MIN_VALUE;
    private int receptionReadyBehindHeadTicks;
    private long receptionLastReadyBehindHeadTick = Long.MIN_VALUE;
    private int receptionPeakReadyBehindHead;
    private int receptionOverBudgetTicks;

    private long receptionWorstTickPrepareNanos;
    private long receptionWorstTickSnapshotNanos;
    private long receptionWorstTickValidationNanos;
    private long receptionWorstTickDeliveryNanos;
    private long receptionWorstTickSyncNanos;
    private long receptionWorstTickOtherNanos;

    private record ParallelCandidate(FrequencyEmitter emitter, FrequencySignal signal, Vec3 position, double distanceSquared, FrequencyMotionSnapshot motion) implements FrequencyReceptionBatch.Candidate {
        ParallelCandidate(FrequencyEmitter emitter, FrequencySignal signal, Vec3 position, double distanceSquared) {
            this(emitter, signal, position, distanceSquared, null);
        }
    }
    private record MotionPlan(FrequencyMotionSnapshot receiver, boolean reflectors, boolean refractors, boolean reflection, boolean refraction, long tick) {}

    @FunctionalInterface
    private interface WaveConsumer {
        void accept(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared, double amplitude, double delay, double phase, FrequencySpectralReception.Wave wave);
    }
    private record ReceptionRequest(FrequencyReceiver receiver, ReceiverRegistration registration, double range, FrequencyReceptionConsumer consumer, FrequencyReceptionBatchConsumer batchConsumer, int retries) {}
    private record SyncRaw(Vec3 source, Vec3 receiver, RawWaveTrace.Snapshot snapshot) {}
    private IdentityHashMap<FrequencyEmitter, SyncRaw> rawSync;

    private static final class ReflectionRegion {
        private final WaveReceptionReflection.Capture capture;
        private final String raw;
        private volatile boolean prepared;
        private WavePathSolver.PreparedSurfaces surfaces;

        ReflectionRegion(WaveReceptionReflection.Capture capture, String raw) {
            this.capture = capture;
            this.raw = raw;
        }

        WaveReceptionReflection.Capture capture() { return capture; }
        String raw() { return raw; }

        WavePathSolver.PreparedSurfaces surfaces(boolean reflection, int maxPaths) {
            if (capture == null || !reflection || maxPaths <= 1) return null;
            if (!prepared) synchronized (this) {
                if (!prepared) {
                    surfaces = reflectionSurfaces(capture, reflection, maxPaths);
                    prepared = true;
                }
            }
            return surfaces;
        }
    }

    private record ReflectionSplit(Map<Vec3, ReflectionRegion> sources, List<WaveReceptionReflection.Capture> captures) {}

    private record ReceptionReflectionSplit(ReflectionRegion[] paths, List<WaveReceptionReflection.Capture> captures) {
        boolean hasCapturedShips() {
            for (var capture : captures) if (capture.hasCapturedShips()) return true;
            return false;
        }
    }

    private record ReceptionReflectionGeometry(WaveReceptionReflection.Capture[] shared, ReceptionReflectionSplit[] split) {}

    private static WaveReceptionReflection.Capture cachedReflectionCapture(Map<WaveMaterialGeometryCache.Bounds, WaveReceptionReflection.Capture> captured, WaveMaterialGeometryCache.Bounds bounds, Function<WaveMaterialGeometryCache.Bounds, WaveReceptionReflection.Capture> create) {
        if (bounds == null) return null;
        if (!captured.containsKey(bounds)) {
            WaveReceptionReflection.Capture entry;
            try {
                entry = create.apply(bounds);
            } catch (IllegalArgumentException | IllegalStateException exception) {
                entry = null;
            }
            captured.put(bounds, entry);
        }
        return captured.get(bounds);
    }

    private static ReflectionSplit splitReflectionGeometry(WaveReceptionReflection.CoverageSession coverage, FrequencySableReceptionSnapshot.BatchInput input, Map<WaveMaterialGeometryCache.Bounds, WaveReceptionReflection.Capture> captured, Function<WaveMaterialGeometryCache.Bounds, WaveReceptionReflection.Capture> create, boolean raw) {
        if (input.emitters().size() < 2) return null;
        var regions = coverage.split(input, bounds -> cachedReflectionCapture(captured, bounds, create) != null);
        if (regions.isEmpty()) return null;
        var sources = new HashMap<Vec3, ReflectionRegion>();
        Set<WaveReceptionReflection.Capture> captures = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var region : regions) {
            var capture = region.bounds() == null ? null : captured.get(region.bounds());
            if (capture != null) captures.add(capture);
            if (capture == null && !raw) continue;
            var entry = new ReflectionRegion(capture, raw ? "partitioned " + rawCaptureInfo(true, region.bounds(), capture, region.sources().size()) : null);
            for (Vec3 source : region.sources()) sources.put(source, entry);
        }
        return sources.isEmpty() ? null : new ReflectionSplit(sources, List.copyOf(captures));
    }

    private static WavePathSolver.PreparedSurfaces reflectionSurfaces(WaveReceptionReflection.Capture capture, boolean reflection, int maxPaths) {
        if (capture == null || !reflection || maxPaths <= 1) return null;
        var surfaces = capture.preparedSurfaces();
        return surfaces != null && surfaces.surfaceCount() == 0 && !capture.diffractionEnabled() ? null : surfaces;
    }

    private static String rawCaptureInfo(boolean requested, WaveMaterialGeometryCache.Bounds bounds, WaveReceptionReflection.Capture capture, int candidates) {
        if (!requested) return "not requested";
        if (bounds == null) return "coverage unavailable (" + candidates + " sources)";
        return (capture == null ? "capture failed" : "captured") + " [" + bounds.minX() + "," + bounds.minY() + "," + bounds.minZ() + " -> " + bounds.maxX() + "," + bounds.maxY() + "," + bounds.maxZ() + "] (" + candidates + " sources)";
    }

    private static String rawSurfaceInfo(String capture, WaveReceptionReflection.Capture entry, WavePathSolver.PreparedSurfaces surfaces, boolean reflected) {
        if (entry == null || !reflected) return capture;
        if (surfaces == null) return capture + " | no usable prepared surfaces";
        return capture + " | " + surfaces.surfaceCount() + " surfaces";
    }

    private RawWaveTrace beginRawSync(FrequencySignal signal, double frequency, double bandwidth, double skirt) {
        return rawSync == null ? null : new RawWaveTrace(signal, level.getGameTime(), frequency, bandwidth, skirt);
    }

    private void finishRawSync(RawWaveTrace raw, FrequencyEmitter emitter, Vec3 source, Vec3 receiver) {
        if (raw == null) return;
        rawSync.put(emitter, new SyncRaw(source, receiver, raw.snapshot()));
        raw.close();
    }

    private record DirectBatchCandidate(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared) implements FrequencyReceptionBatch.Candidate {}
    private record RawDirectBatchCandidate(FrequencyEmitter emitter, FrequencySignal signal, double distanceSquared, Vec3 position) implements FrequencyReceptionBatch.Candidate {}
    private record PreparedReception(ReceptionRequest request, Vec3 position, double frequency, double tolerance, double bandwidth, double skirt, boolean reflection, List<ParallelCandidate> candidates, List<? extends SubLevelAccess> ships, long emitterSetRevision, long capturedTick, long capturedNanos, FrequencyReceptionRequirements requirements, MotionPlan motion) {}
    private record FrameEmitter(FrequencyEmitter emitter, FrequencySignal signal, Vec3 position, FrequencyMotionSnapshot motion) {
        FrameEmitter(FrequencyEmitter emitter, FrequencySignal signal, Vec3 position) {
            this(emitter, signal, position, null);
        }
    }

    private static final class DenseCandidateList extends AbstractList<ParallelCandidate> implements RandomAccess {
        private final FrameEmitter[] states;
        private final List<Vec3> positions;
        private final Vec3 receiverPosition;
        private final List<ParallelCandidate> sourceCandidates;

        DenseCandidateList(FrameEmitter[] states, List<Vec3> positions, Vec3 receiverPosition) {
            this(states, positions, receiverPosition, null);
        }

        DenseCandidateList(FrameEmitter[] states, List<Vec3> positions, Vec3 receiverPosition, List<ParallelCandidate> sourceCandidates) {
            this.sourceCandidates = sourceCandidates;
            this.states = states;
            this.positions = positions;
            this.receiverPosition = receiverPosition;
        }

        @Override
        public ParallelCandidate get(int index) {
            FrameEmitter state = states[Objects.checkIndex(index, states.length)];
            return new ParallelCandidate(state.emitter(), state.signal(), state.position(), state.position().distanceToSqr(receiverPosition), state.motion());
        }

        @Override
        public int size() {
            return states.length;
        }
    }

    private final class EmitterCaptureFrame {
        private final IdentityHashMap<FrequencyBucket, FrameEmitter[]> buckets = new IdentityHashMap<>();

        private boolean denseChecked;
        private FrameEmitter[] denseStates;
        private List<Vec3> densePositions;
        private final MotionFrame[] denseMotionFrames = new MotionFrame[2];
        private final boolean[] denseMotionChecked = new boolean[2];
        private List<ParallelCandidate> pendingMotionScanAll, pendingMotionIndexed;
        private final long capturedRevision = emitterSetRevision;

        private record MotionFrame(FrameEmitter[] states, List<Vec3> positions, ReceptionCaptureBounds bounds, List<ParallelCandidate> sourceCandidates) {}

        private boolean denseMotionEligible(MotionPlan motion) {
            return capturedRevision == emitterSetRevision && motion.reflectors() && motion.reflection() && movingEmitters.isEmpty() && fixedEmitterSpatialIndex.size() == fixedEmitterPositions.size() && emitters.size() >= 64 && emitters.size() <= MAX_GROUP_ITEMS;
        }

        private int motionFrameMode(Vec3 receiver, double range) {
            return fixedEmitterSpatialIndex.scansAll(receiver.x, receiver.y, receiver.z, range) ? 0 : 1;
        }

        List<ParallelCandidate> denseMotionCandidates(Vec3 receiver, double range, MotionPlan motion) {
            if (!denseMotionEligible(motion)) return null;
            int mode = motionFrameMode(receiver, range);
            MotionFrame frame = denseMotionFrames[mode];
            if (frame == null) {
                if (denseMotionChecked[mode]) return null;
                if (!liveByFrequency.isEmpty() || broadbandEmitters.size() != 0) {
                    var pending = mode == 0 ? pendingMotionScanAll : pendingMotionIndexed;
                    if (pending == null) return null;
                    if (mode == 0) pendingMotionScanAll = null;
                    else pendingMotionIndexed = null;
                    denseMotionChecked[mode] = true;
                    frame = motionFrame(pending);
                    if (frame == null) return null;
                } else {
                    denseMotionChecked[mode] = true;
                    if (fixedEmitterPositions.size() != emitters.size()) return null;
                    if (!fixedEmitterBoundsDirty && !new ReceptionCaptureBounds(fixedEmitterBounds[0], fixedEmitterBounds[1], fixedEmitterBounds[2], fixedEmitterBounds[3], fixedEmitterBounds[4], fixedEmitterBounds[5]).containsWithin(receiver, range)) return null;
                    var states = new ArrayList<FrameEmitter>(emitters.size());
                    var positions = new ArrayList<Vec3>(emitters.size());
                    fixedEmitterSpatialIndex.forEachWithin(receiver.x, receiver.y, receiver.z, range, emitter -> {
                        if (!emitter.isEmitting()) return;
                        FrequencySignal signal = Objects.requireNonNull(emitter.signal());
                        Vec3 position = fixedEmitterPositions.get(emitter);
                        if (position == null || signal.amplitude() == 0.0) return;
                        states.add(new FrameEmitter(emitter, signal, position, FrequencySpectralReception.at(position, null)));
                        positions.add(position);
                    });

                    if (states.size() != emitters.size()) return null;
                    var bounds = ReceptionCaptureBounds.of(positions);
                    if (!bounds.containsWithin(receiver, range)) return null;
                    frame = new MotionFrame(states.toArray(FrameEmitter[]::new), List.copyOf(positions), bounds, null);
                }
                denseMotionFrames[mode] = frame;
            }
            if (!frame.bounds().containsWithin(receiver, range)) return null;
            return new DenseCandidateList(frame.states(), frame.positions(), receiver, frame.sourceCandidates());
        }

        void retainMotionCandidates(Vec3 receiver, double range, MotionPlan motion, List<ParallelCandidate> candidates) {
            if (!denseMotionEligible(motion) || liveByFrequency.isEmpty() && broadbandEmitters.size() == 0) return;
            int mode = motionFrameMode(receiver, range);
            if (denseMotionChecked[mode] || denseMotionFrames[mode] != null) return;
            if (candidates.size() != emitters.size()) {
                denseMotionChecked[mode] = true;
                return;
            }

            if (mode == 0) pendingMotionScanAll = candidates;
            else pendingMotionIndexed = candidates;
        }

        private MotionFrame motionFrame(List<ParallelCandidate> candidates) {
            int count = candidates.size();
            FrameEmitter[] states = new FrameEmitter[count];
            Vec3[] positions = new Vec3[count];
            for (int i = 0; i < count; i++) {
                ParallelCandidate candidate = candidates.get(i);
                if (candidate.signal().amplitude() == 0.0 || candidate.motion() == null) return null;
                states[i] = new FrameEmitter(candidate.emitter(), candidate.signal(), candidate.position(), candidate.motion());
                positions[i] = candidate.position();
            }

            List<Vec3> capturedPositions = List.of(positions);
            return new MotionFrame(states, capturedPositions, ReceptionCaptureBounds.of(capturedPositions), candidates);
        }

        private double signalMinHz;
        private double signalMaxHz;

        private double minX;
        private double minY;
        private double minZ;
        private double maxX;
        private double maxY;
        private double maxZ;

        FrameEmitter[] states(FrequencyBucket bucket) {
            FrameEmitter[] cached = buckets.get(bucket);

            if (cached != null) {
                return cached;
            }

            FrameEmitter[] states = new FrameEmitter[bucket.size];

            for (int i = 0; i < bucket.size; i++) {
                FrequencyEmitter emitter = bucket.get(i);
                if (!emitter.isEmitting()) {
                    continue;
                }

                states[i] = new FrameEmitter(emitter, Objects.requireNonNull(emitter.signal()), Objects.requireNonNull(fixedEmitterPositions.get(emitter)));
            }

            buckets.put(bucket, states);
            return states;
        }

        FrameEmitter state(FrequencyEmitter emitter) {
            Double frequency = emitters.get(emitter);
            if (frequency == null) return null;
            FrequencyBucket bucket = byFrequency.get(frequency);
            if (bucket == null) return null;
            for (FrameEmitter state : states(bucket)) {
                if (state != null && state.emitter() == emitter) return state;
            }
            return null;
        }

        private void prepareDense() {
            denseChecked = true;

            int count = emitters.size();
            if (count < 512 || fixedEmitterPositions.size() != count || byFrequency.isEmpty()) {
                return;
            }

            FrameEmitter[] captured = new FrameEmitter[count];
            Vec3[] positions = new Vec3[count];

            double lowX = Double.POSITIVE_INFINITY;
            double lowY = Double.POSITIVE_INFINITY;
            double lowZ = Double.POSITIVE_INFINITY;
            double highX = Double.NEGATIVE_INFINITY;
            double highY = Double.NEGATIVE_INFINITY;
            double highZ = Double.NEGATIVE_INFINITY;

            double lowSignal = Double.NEGATIVE_INFINITY;
            double highSignal = Double.POSITIVE_INFINITY;

            int index = 0;

            for (FrequencyBucket bucket : byFrequency.values()) {
                for (FrameEmitter state : states(bucket)) {
                    if (state == null || index >= count) {
                        return;
                    }

                    Vec3 position = state.position();

                    captured[index] = state;
                    positions[index] = position;
                    index++;

                    lowX = Math.min(lowX, position.x);
                    lowY = Math.min(lowY, position.y);
                    lowZ = Math.min(lowZ, position.z);

                    highX = Math.max(highX, position.x);
                    highY = Math.max(highY, position.y);
                    highZ = Math.max(highZ, position.z);

                    lowSignal = Math.max(lowSignal, state.signal().lowFrequencyHz());
                    highSignal = Math.min(highSignal, state.signal().highFrequencyHz());
                }
            }

            if (index != count) {
                return;
            }

            signalMinHz = lowSignal;
            signalMaxHz = highSignal;

            minX = lowX;
            minY = lowY;
            minZ = lowZ;

            maxX = highX;
            maxY = highY;
            maxZ = highZ;

            densePositions = List.of(positions);
            denseStates = captured;
        }

        List<ParallelCandidate> denseCandidates(Vec3 receiver, double minimumFrequency, double maximumFrequency, double range) {
            if (!denseChecked) {
                prepareDense();
            }

            if (denseStates == null) {
                return null;
            }

            if (signalMinHz > maximumFrequency || signalMaxHz < minimumFrequency || (broadbandEmitters.size() != 0 && (signalMinHz == maximumFrequency || signalMaxHz == minimumFrequency))) {
                return null;
            }

            double dx = Math.max(Math.abs(receiver.x - minX), Math.abs(receiver.x - maxX));
            double dy = Math.max(Math.abs(receiver.y - minY), Math.abs(receiver.y - maxY));
            double dz = Math.max(Math.abs(receiver.z - minZ), Math.abs(receiver.z - maxZ));
            double maximumDistanceSquared = Math.fma(dx, dx, Math.fma(dy, dy, dz * dz));

            if (!(maximumDistanceSquared < range * range)) {
                return null;
            }

            return new DenseCandidateList(denseStates, densePositions, receiver);
        }
    }

    private static boolean sameCandidateOrder(List<ParallelCandidate> first, List<ParallelCandidate> second) {
        if (first.size() != second.size()) {
            return false;
        }

        for (int i = 0; i < first.size(); i++) {
            ParallelCandidate a = first.get(i);
            ParallelCandidate b = second.get(i);

            if (a.emitter() != b.emitter() || a.position() != b.position()) {
                return false;
            }
        }

        return true;
    }

    private static final class ReceptionWorkerSamples {
        private final LongAdder samples = new LongAdder();
        private final LongAdder direct = new LongAdder();
        private final LongAdder intersecting = new LongAdder();
        private final LongAdder totalNanos = new LongAdder();
        private final LongAdder directNanos = new LongAdder();
        private final LongAdder intersectingNanos = new LongAdder();
        private final LongAdder worldNanos = new LongAdder();
        private final LongAdder shipNanos = new LongAdder();
        private final LongAdder waveNanos = new LongAdder();

        void add(FrequencySableReceptionSnapshot.WorkerSample sample) {
            samples.increment();
            totalNanos.add(sample.totalNanos());
            worldNanos.add(sample.worldNanos());
            shipNanos.add(sample.shipNanos());
            waveNanos.add(sample.waveNanos());

            if (sample.shipHit()) {
                intersecting.increment();
                intersectingNanos.add(sample.totalNanos());
            } else {
                direct.increment();
                directNanos.add(sample.totalNanos());
            }
        }

        String summary() {
            long count = samples.sum();
            long total = totalNanos.sum();
            long world = worldNanos.sum();
            long ship = shipNanos.sum();
            long wave = waveNanos.sum();

            double average = 0.001 / Math.max(1L, count);

            return String.format(Locale.ROOT, "stride=256 sampled=%d direct=%d intersecting=%d avgTotalUs=%.3f avgWorldInclusiveUs=%.3f avgShipUs=%.3f avgWaveFinalizeUs=%.3f avgOtherUs=%.3f avgDirectUs=%.3f avgIntersectingUs=%.3f", count, direct.sum(), intersecting.sum(), total * average, world * average, ship * average, wave * average, Math.max(0L, total - world - ship - wave) * average, directNanos.sum() * 0.001 / Math.max(1L, direct.sum()), intersectingNanos.sum() * 0.001 / Math.max(1L, intersecting.sum()));
        }
    }

    private static final class ReceptionPathSamples {
        final LongAdder sampled = new LongAdder();
        final LongAdder uniform = new LongAdder();
        final LongAdder mixed = new LongAdder();
        final LongAdder empty = new LongAdder();
        final LongAdder unresolved = new LongAdder();
        final LongAdder segments = new LongAdder();
        final LongAdder steps = new LongAdder();
        final LongAdder sections = new LongAdder();
        final LongAdder regionChecks = new LongAdder();
        final LongAdder uniformSections = new LongAdder();
        final LongAdder uniformEightRegions = new LongAdder();
        final LongAdder uniformRegions = new LongAdder();
        final LongAdder blockReads = new LongAdder();

        void add(FrequencyMaterialAttenuation.SnapshotPathSample sample) {
            sampled.increment();

            if (!sample.complete()) {
                if (Double.isFinite(sample.factor()) && sample.segments() == 0) {
                    empty.increment();
                } else {
                    unresolved.increment();
                }
            } else if (sample.uniform()) {
                uniform.increment();
            } else {
                mixed.increment();
            }

            segments.add(sample.segments());
            steps.add(sample.steps());
            sections.add(sample.sections());
            regionChecks.add(sample.regionChecks());
            uniformSections.add(sample.uniformSections());
            uniformEightRegions.add(sample.uniformEightRegions());
            uniformRegions.add(sample.uniformRegions());
            blockReads.add(sample.blockReads());
        }

        String summary() {
            long count = sampled.sum();
            double inverse = 1.0 / Math.max(1L, count);

            return String.format(Locale.ROOT, "stride=256 sampled=%d uniform=%d mixed=%d empty=%d unresolved=%d avgSegments=%.2f avgSteps=%.2f avgSections=%.2f avgRegionChecks=%.2f avgUniformSections=%.2f avgUniformEightRegions=%.2f avgUniformRegions=%.2f avgBlockReads=%.2f", count, uniform.sum(), mixed.sum(), empty.sum(), unresolved.sum(), segments.sum() * inverse, steps.sum() * inverse, sections.sum() * inverse, regionChecks.sum() * inverse, uniformSections.sum() * inverse, uniformEightRegions.sum() * inverse, uniformRegions.sum() * inverse, blockReads.sum() * inverse);
        }
    }

    private static final class SharedReceptionBatch {
        final List<PreparedReception> receivers;
        final List<FrequencySableReceptionSnapshot> snapshots;
        final int[] offsets;
        final long worldEpoch;
        final FrequencyMaterialRules.FrequencyProfileSnapshot frequencyProfiles;
        final boolean refraction;
        final boolean continuousReflection;
        final boolean adaptiveMotionBatch;
        final long[] motionPairNanos;
        final ReceptionPairDiagnostics pairDiagnostics;
        final int taskCount;
        final long submittedNanos = System.nanoTime();

        final double[] computed;
        final double[] amplitudes;
        final double[] travelTimes;
        final double[] receivedPhases;
        final FrequencySpectralReception.Wave[] receivedWaves;
        final RawWaveTrace.Snapshot[] rawPaths;
        final String[] rawCaptureInfo;
        final WaveReceptionReflection.Capture[] reflectionEntries;
        final ReceptionReflectionSplit[] splitReflectionEntries;
        final int maxPropagationPaths;
        final List<FrequencySableReceptionSnapshot.BatchInput> inputs;
        final boolean allowSourceMajor;
        final ReceptionOrderDiagnostics orderDiagnostics;
        final boolean forcedReceiverMajor;
        final boolean movingReflectors;
        final FrequencyReceptionFreshness.MotionExpiry motionExpiry;
        private volatile ReceptionWorkOrder workOrder;
        final AtomicInteger sourceMajorPairs = new AtomicInteger();
        final AtomicIntegerArray invalidReceivers;
        final AtomicInteger remainingPublications;
        final AtomicInteger remainingComputations;
        final FrequencyReceptionBatch[] preparedViews;
        long viewPreparationNanos;
        int preparedViewCount;
        final AtomicLong firstRunNanos = new AtomicLong(Long.MAX_VALUE);
        final AtomicLong completedNanos = new AtomicLong();
        final LongAdder workerRunNanos = new LongAdder();
        final LongAdder reusedPairs = new LongAdder();
        final LongAdder sharedReceiverPairs = new LongAdder();
        final LongAdder workerCpuNanos = new LongAdder();
        final LongAdder workerCpuSamples = new LongAdder();

        volatile double[] results;
        volatile Throwable failure;

        int remainingParts;
        int nextReceiver;
        int nextDeliverySlot = -1;
        boolean profiled;

        SharedReceptionBatch(List<PreparedReception> receivers, List<FrequencySableReceptionSnapshot> snapshots, int[] offsets, long worldEpoch, FrequencyMaterialRules.FrequencyProfileSnapshot frequencyProfiles, boolean refraction, int parts, WaveReceptionReflection.Capture[] reflectionEntries, ReceptionReflectionSplit[] splitReflectionEntries, String[] rawCaptureInfo, int maxPropagationPaths, List<FrequencySableReceptionSnapshot.BatchInput> inputs, boolean allowSourceMajor, ReceptionOrderDiagnostics orderDiagnostics, boolean cancelExpiredMotion, boolean continuousReflection, boolean adaptiveMotionBatch, ReceptionPairDiagnostics pairDiagnostics) {
            this.adaptiveMotionBatch = adaptiveMotionBatch;
            this.pairDiagnostics = pairDiagnostics;
            this.taskCount = parts;
            this.orderDiagnostics = orderDiagnostics;
            this.forcedReceiverMajor = !allowSourceMajor;
            this.receivers = receivers;
            this.snapshots = snapshots;
            this.offsets = offsets;
            this.worldEpoch = worldEpoch;
            this.frequencyProfiles = frequencyProfiles;
            this.refraction = refraction;
            this.continuousReflection = continuousReflection;
            int total = offsets[offsets.length - 1];
            this.motionPairNanos = adaptiveMotionBatch && splitReflectionEntries == null && receivers.getFirst().motion() != null && FrequencySpectralReception.moving(receivers.getFirst().motion().receiver()) ? new long[total] : null;
            boolean motion = false, batchView = false, rawPaths = false;
            for (var receiver : receivers) {
                motion |= receiver.motion() != null;
                var consumer = receiver.request().batchConsumer();
                batchView |= consumer != null;
                rawPaths |= consumer instanceof FrequencyReceptionBatchConsumer.Raw;
            }
            this.rawPaths = rawPaths ? new RawWaveTrace.Snapshot[total] : null;
            this.rawCaptureInfo = rawCaptureInfo;
            this.computed = new double[total];
            this.amplitudes = new double[total];
            this.travelTimes = new double[total];
            this.reflectionEntries = reflectionEntries;
            this.splitReflectionEntries = splitReflectionEntries;
            this.maxPropagationPaths = maxPropagationPaths;
            boolean reflected = (reflectionEntries != null || splitReflectionEntries != null) && receivers.getFirst().reflection() && maxPropagationPaths > 1;
            this.allowSourceMajor = allowSourceMajor && reflectionEntries != null && reflected && maxPropagationPaths >= 4 && ReceptionWorkOrder.eligibleReceiverCount(receivers.size());
            this.inputs = this.allowSourceMajor && reflectionEntries != null ? List.copyOf(inputs) : List.of();
            this.receivedPhases = !reflected && !motion ? null : new double[total];
            this.receivedWaves = motion ? new FrequencySpectralReception.Wave[total] : null;
            if (receivedPhases != null) Arrays.fill(receivedPhases, Double.NaN);
            this.invalidReceivers = new AtomicIntegerArray(receivers.size());
            this.remainingParts = parts;
            this.remainingPublications = new AtomicInteger(parts);
            this.preparedViews = batchView ? new FrequencyReceptionBatch[receivers.size()] : null;
            this.remainingComputations = preparedViews == null ? null : new AtomicInteger(parts);
            boolean movingReflectors = false;
            boolean allNonRevalidatable = reflected && splitReflectionEntries == null && maxPropagationPaths >= 4;
            long latestCaptureTick = Long.MIN_VALUE;
            if (reflectionEntries != null) {
                for (int i = 0; i < receivers.size(); i++) {
                    var capture = reflectionEntries[i];
                    boolean movingReflector = receivers.get(i).reflection() && maxPropagationPaths > 1 && capture != null && capture.hasMovingReflectors();
                    movingReflectors |= movingReflector;
                    var receiver = receivers.get(i);
                    boolean movingReceiver = receiver.motion() != null && FrequencySpectralReception.moving(receiver.motion().receiver());
                    allNonRevalidatable &= capture != null && capture.multiBounceEnabled() && (movingReflector || movingReceiver);
                    latestCaptureTick = Math.max(latestCaptureTick, receiver.capturedTick());
                }
            }
            if (splitReflectionEntries != null && reflected) {
                for (var split : splitReflectionEntries) {
                    if (split == null) continue;
                    for (var capture : split.captures()) movingReflectors |= capture.hasMovingReflectors();
                }
            }
            this.movingReflectors = movingReflectors;
            this.motionExpiry = cancelExpiredMotion && allNonRevalidatable ? new FrequencyReceptionFreshness.MotionExpiry(latestCaptureTick) : null;
        }

        void prepareCompletedViews() {
            if (remainingComputations == null || remainingComputations.decrementAndGet() != 0) return;
            if (motionExpiry != null && motionExpiry.cancelled()) return;
            long started = System.nanoTime();
            for (int i = 0; i < receivers.size(); i++) {
                PreparedReception prepared = receivers.get(i);
                ReceptionRequest request = prepared.request();
                if (request.batchConsumer() == null || invalidReceivers.get(i) != 0) continue;
                preparedViews[i] = new FrequencyReceptionBatch(request.receiver(), prepared.capturedTick(), prepared.position(), prepared.frequency(), prepared.bandwidth(), prepared.skirt(), prepared.requirements(), prepared.candidates(), amplitudes, travelTimes, receivedPhases, prepared.motion() == null ? null : receivedWaves, offsets[i], rawPaths);
                preparedViewCount++;
            }
            viewPreparationNanos = System.nanoTime() - started;
        }

        ReceptionWorkOrder workOrder(boolean reuseReceivers) {
            ReceptionWorkOrder order = workOrder;
            if (order != null) return order;
            synchronized (this) {
                if (workOrder != null) return workOrder;
                boolean shared = reuseReceivers && continuousReflection && !forcedReceiverMajor && orderDiagnostics == null && motionExpiry == null && reflectionEntries != null && receivers.size() > 1;
                if (!allowSourceMajor || reflectionEntries == null) {
                    if (shared) return workOrder = ReceptionWorkOrder.receiverMajorShared(offsets, this::equivalentReceiver, first -> receptionPairPlan(receivers.get(first)));
                    return workOrder = ReceptionWorkOrder.receiverMajor(offsets);
                }

                BiPredicate<Integer, Integer> compatible = (first, next) -> {
                    var capture = reflectionEntries[first];
                    if (capture == null || reflectionEntries[next] == null) {
                        if (orderDiagnostics != null) orderDiagnostics.groupRejected(ReceptionOrderDiagnostics.GroupReason.NO_CAPTURE);
                        return false;
                    }
                    if (capture != reflectionEntries[next]) {
                        if (orderDiagnostics != null) orderDiagnostics.groupRejected(ReceptionOrderDiagnostics.GroupReason.DIFFERENT_CAPTURE);
                        return false;
                    }
                    if (!capture.multiBounceEnabled()) {
                        if (orderDiagnostics != null) orderDiagnostics.groupRejected(ReceptionOrderDiagnostics.GroupReason.DEPTH);
                        return false;
                    }

                    boolean same = inputs.get(first).emitters().equals(inputs.get(next).emitters());
                    if (!same && orderDiagnostics != null) orderDiagnostics.groupRejected(ReceptionOrderDiagnostics.GroupReason.EMITTER_ORDER);
                    return same;
                };
                if (shared && potentialSharedReceiver()) return workOrder = ReceptionWorkOrder.createShared(offsets, compatible, this::equivalentReceiver, first -> receptionPairPlan(receivers.get(first)));
                return workOrder = ReceptionWorkOrder.create(offsets, compatible);
            }
        }

        private boolean equivalentReceiver(int first, int next) {
            return reflectionEntries[first] != null && reflectionEntries[first] == reflectionEntries[next] && sameReceiverPropagation(receivers.get(first), receivers.get(next)) && snapshots.get(first).samePropagationInputs(snapshots.get(next));
        }

        private boolean potentialSharedReceiver() {
            for (int i = 0; i < receivers.size(); i++) {
                if (reflectionEntries[i] == null || offsets[i + 1] - offsets[i] < 64) continue;
                var position = receivers.get(i).position();
                for (int next = i + 1; next < receivers.size(); next++) {
                    if (reflectionEntries[i] == reflectionEntries[next] && offsets[i + 1] - offsets[i] == offsets[next + 1] - offsets[next] && position.equals(receivers.get(next).position())) return true;
                }
            }
            return false;
        }
    }

    private String lastReceptionDecision = "none";

    String lastReceptionDecision() {
        checkRunning();
        return lastReceptionDecision;
    }

    private static final int MAX_POOLED_INTERFERENCE = 2;
    private static final int MAX_POOLED_CARRIERS = 8_192;
    private final ArrayDeque<InterferenceAccumulator> interferenceWorkspaces = new ArrayDeque<>(2);

    FrequencyEngine(ServerLevel level) {
        this.level = Objects.requireNonNull(level);
        this.pathAttenuation = new MinecraftMaterialPropagation(level);

        MinecraftWaveMediumResolver resolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0), FrequencyMaterialClassifier.METAL, new WaveMedium(3000.0, 6.0, 0.0)), List.of());
        this.reflectionResolver = resolver;
        this.receptionWave = new MinecraftCombinedWavePath(pathAttenuation, resolver);
    }

    public StructureProviderRegistry structureProviders() {
        checkWritable();
        return receptionProviders();
    }

    private StructureProviderRegistry receptionProviders() {
        if (structureProviders == null) {
            structureProviders = new StructureProviderRegistry(level);
            structurePreparationRevision = structureProviders.captureRevision();
        }
        return structureProviders;
    }

    MinecraftMaterialPropagation.WorldCacheStats materialCacheStats() {
        return pathAttenuation.worldCacheStats();
    }

    private final class EmitterRegistration implements FrequencyRegistration {
        private final FrequencyEmitter emitter;
        private final Long ownerChunk;
        private final Entity ownerEntity;
        private boolean removed;

        private EmitterRegistration(FrequencyEmitter emitter, Long ownerChunk, Entity ownerEntity) {
            this.emitter = emitter;
            this.ownerChunk = ownerChunk;
            this.ownerEntity = ownerEntity;
        }

        @Override
        public void close() {
            if (removed) return;

            if (!stopped) {
                checkWritable();

                Double frequency = emitters.remove(emitter);
                if (frequency != null) {
                    removeFromIndex(emitter, frequency);
                    broadbandEmitters.remove(emitter);
                    emitterBandwidths.remove(emitter);
                    emitterSetRevision++;

                    Vec3 fixedPosition = fixedEmitterPositions.remove(emitter);

                    if (fixedPosition != null) {
                        fixedEmitterSpatialIndex.remove(emitter);

                        double[] bounds = fixedEmitterBounds;
                        if (fixedPosition.x <= bounds[0] || fixedPosition.y <= bounds[1] || fixedPosition.z <= bounds[2] || fixedPosition.x >= bounds[3] || fixedPosition.y >= bounds[4] || fixedPosition.z >= bounds[5]) {
                            fixedEmitterBoundsDirty = true;
                        }
                    } else {
                        removeFromLiveIndex(emitter, frequency);
                    }
                }

                emitterMotionSamples.remove(emitter);
                entityEmitterOwners.remove(emitter);
                movingEmitters.remove(emitter);
                if (ownerChunk != null) {
                    Set<FrequencyRegistration> bucket = chunkRegistrations.get(ownerChunk);
                    if (bucket != null) {
                        bucket.remove(this);

                        if (bucket.isEmpty()) {
                            chunkRegistrations.remove(ownerChunk);
                        }
                    }
                }

                if (ownerEntity != null) {
                    Set<FrequencyRegistration> bucket = entityRegistrations.get(ownerEntity);
                    if (bucket != null) {
                        bucket.remove(this);

                        if (bucket.isEmpty()) {
                            entityRegistrations.remove(ownerEntity);
                        }
                    }
                }
            }

            removed = true;
        }
    }

    private final class ReceiverRegistration implements FrequencyRegistration {
        private final FrequencyReceiver receiver;
        private boolean subscribed;
        private double subscribedMinHz;
        private double subscribedMaxHz;
        private ReceiverSubscriptionIndex.Entry subscriptionEntry;
        private ReceiverSubscriptionIndex.Entry liveFallbackEntry;
        private boolean fixedWorldReceiver;
        private boolean hasWorldPositionSample;
        private boolean tracksWorldSnapshot;
        private final Long ownerChunk;
        private final Entity ownerEntity;
        private boolean removed;
        private ReceptionRequest activeReceptionRequest;
        private ArrayDeque<ReceptionRequest> waitingReceptionRequests;
        private boolean repeatedReception;
        private int motionWorkPairs;
        private ReceptionWorkOrder.MotionBalance motionBalance;
        private long motionWorkNanos, motionWorkTick = Long.MIN_VALUE;

        private ReceiverRegistration(FrequencyReceiver receiver, Long ownerChunk, Entity ownerEntity) {
            this.receiver = receiver;
            this.ownerChunk = ownerChunk;
            this.ownerEntity = ownerEntity;
        }

        @Override
        public void close() {
            if (removed) {
                return;
            }

            if (!stopped) {
                checkWritable();

                if (waitingReceptionRequests != null) {
                    receptionWaitingRequests -= waitingReceptionRequests.size();
                    waitingReceptionRequests.clear();
                }

                activeReceptionRequest = null;
                repeatedReception = false;

                unsubscribe();
                receivers.remove(receiver);

                if (ownerChunk != null) {
                    Set<FrequencyRegistration> bucket = chunkRegistrations.get(ownerChunk);
                    if (bucket != null) {
                        bucket.remove(this);
                        if (bucket.isEmpty()) {
                            chunkRegistrations.remove(ownerChunk);
                        }
                    }
                }

                if (ownerEntity != null) {
                    Set<FrequencyRegistration> bucket = entityRegistrations.get(ownerEntity);
                    if (bucket != null) {
                        bucket.remove(this);

                        if (bucket.isEmpty()) {
                            entityRegistrations.remove(ownerEntity);
                        }
                    }
                }

                if (ownerEntity != null) {
                    ReceiverOwnerPosition tracked = receiverOwnerPositions.get(ownerEntity);
                    if (tracked != null && --tracked.receiverCount == 0) {
                        receiverOwnerPositions.remove(ownerEntity);
                    }
                }
            }

            removed = true;
        }

        private void unsubscribe() {
            if (!subscribed) {
                return;
            }

            pendingReceiverSpatialRefreshes.remove(this);

            if (tracksWorldSnapshot && ownerEntity != null) {
                ReceiverOwnerPosition owner = receiverOwnerPositions.get(ownerEntity);

                if (owner != null) {
                    owner.snapshotTrackingCount--;
                }
            }

            tracksWorldSnapshot = false;

            if (liveFallbackEntry != null) {
                receiverLiveFallbackIndex.remove(liveFallbackEntry);
                liveFallbackEntry = null;
            }

            if (hasWorldPositionSample) {
                receiverSpatialIndex.remove(receiver);
                hasWorldPositionSample = false;
            }

            receiverSubscriptionIndex.remove(subscriptionEntry);
            subscriptionEntry = null;

            subscribed = false;
            fixedWorldReceiver = false;
            subscribedReceiverCount--;
        }
    }

    public FrequencyRegistration register(FrequencyEmitter emitter) {
        return registerInternal(emitter, null, null);
    }

    public FrequencyRegistration registerReceiver(FrequencyReceiver receiver) {
        return registerReceiverInternal(receiver, null, null);
    }

    public <T extends FrequencyEmitter & MountedFrequencyEndpoint> FrequencyRegistration registerMountedEmitter(T emitter) {
        MountedEndpointState state = Objects.requireNonNull(emitter.mountedState());
        state.checkRegistration(level);
        return registerEntityBound(state.owner(), emitter);
    }

    public <T extends FrequencyReceiver & MountedFrequencyEndpoint> FrequencyRegistration registerMountedReceiver(T receiver) {
        MountedEndpointState state = Objects.requireNonNull(receiver.mountedState());
        state.checkRegistration(level);
        return registerReceiverEntityBound(state.owner(), receiver);
    }

    public void publishMountedEndpoint(MountedFrequencyEndpoint endpoint, MountedEndpointState.Capture capture) {
        checkWritable();
        MountedEndpointState state = Objects.requireNonNull(endpoint.mountedState());
        state.checkOwner(level);
        FrequencyEmitter emitter = endpoint instanceof FrequencyEmitter tx && emitters.containsKey(tx) ? tx : null;
        ReceiverRegistration receiver = endpoint instanceof FrequencyReceiver rx ? receivers.get(rx) : null;
        if (emitter == null && receiver == null) throw new IllegalStateException("Mounted endpoint is not registered");
        if ((emitter != null && entityEmitterOwners.get(emitter) != state.owner()) || (receiver != null && receiver.ownerEntity != state.owner())) throw new IllegalStateException("Mounted endpoint ownership changed");

        MountedEndpointState.Sample next = state.prepare(capture);
        FrequencyMotionSnapshot previous = state.motionSnapshot(level), motion = next.motion();
        if (emitter != null) {
            EmitterMotionSample last = emitterMotionSamples.get(emitter);
            boolean continuous = capture.continuous() && (last == null || last.tick != level.getServer().getTickCount() || Objects.equals(last.motion, motion));
            sampleEmitterMotion(emitter, motion, FrequencyAccelerationTracker.Frame.WORLD, null, continuous);
        }

        state.publish(next);
        if (receiver != null && receiver.tracksWorldSnapshot && (previous.x() != motion.x() || previous.y() != motion.y() || previous.z() != motion.z())) markReceiverRegistrationDirty(receiver);
    }

    public FrequencyRegistration subscribeReceiver(FrequencyReceiver receiver) {
        return subscribeReceiverInternal(receiver, false);
    }

    public FrequencyRegistration subscribeFixedWorldReceiver(FrequencyReceiver receiver) {
        return subscribeReceiverInternal(receiver, true);
    }

    private FrequencyRegistration subscribeReceiverInternal(FrequencyReceiver receiver, boolean fixedWorld) {
        Objects.requireNonNull(receiver);
        checkWritable();

        ReceiverRegistration registration = receivers.get(receiver);

        if (registration == null) {
            throw new IllegalStateException("Receiver is not registered");
        }

        if (registration.subscribed) {
            throw new IllegalStateException("Receiver is already subscribed");
        }

        if (fixedWorld && registration.ownerChunk == null) {
            throw new IllegalArgumentException("Fixed-world subscription requires a chunk-bound receiver");
        }

        captureReceiverSubscriptionBand(registration);
        registration.subscriptionEntry = receiverSubscriptionIndex.add(receiver, registration.subscribedMinHz, registration.subscribedMaxHz);
        registration.liveFallbackEntry = receiverLiveFallbackIndex.add(receiver, registration.subscribedMinHz, registration.subscribedMaxHz);

        registration.fixedWorldReceiver = fixedWorld;
        registration.subscribed = true;
        subscribedReceiverCount++;

        if (fixedWorld) {
            enableReceiverSnapshotTracking(registration);
            markReceiverRegistrationDirty(registration);
        }

        return new FrequencyRegistration() {
            private boolean closed;

            @Override
            public void close() {
                if (closed) {
                    return;
                }

                if (!stopped) {
                    checkWritable();
                    if (!registration.removed) {
                        registration.unsubscribe();
                    }
                }

                closed = true;
            }
        };
    }

    boolean blockEndpointsRegistered(BlockFrequencyEndpoints.Endpoints endpoints) {
        return !stopped && (endpoints.emitter() == null || emitters.containsKey(endpoints.emitter())) && (endpoints.receiver() == null || receivers.containsKey(endpoints.receiver()));
    }

    void refreshBlockEndpointTuning(BlockFrequencyEndpoints.Endpoints endpoints) {
        if (endpoints.emitter() != null) updateEmitter(endpoints.emitter());
        if (endpoints.receiver() != null) {
            var registration = receivers.get(endpoints.receiver());
            if (registration != null && registration.subscribed) updateReceiverSubscription(endpoints.receiver());
        }
    }

    public void updateReceiverSubscription(FrequencyReceiver receiver) {
        Objects.requireNonNull(receiver);
        checkWritable();

        ReceiverRegistration registration = receivers.get(receiver);
        if (registration == null || !registration.subscribed) {
            throw new IllegalStateException("Receiver has no active subscription");
        }

        captureReceiverSubscriptionBand(registration);
        receiverSubscriptionIndex.update(registration.subscriptionEntry, registration.subscribedMinHz, registration.subscribedMaxHz);
        if (registration.liveFallbackEntry != null) {
            receiverLiveFallbackIndex.update(registration.liveFallbackEntry, registration.subscribedMinHz, registration.subscribedMaxHz);
        }
    }

    private void captureReceiverSubscriptionBand(ReceiverRegistration registration) {
        double frequency = registration.receiver.tunedFrequencyHz();
        double tolerance = registration.receiver.toleranceHz();

        if (!Double.isFinite(frequency) || frequency <= 0.0 || !Double.isFinite(tolerance) || tolerance < 0.0) {
            throw new IllegalArgumentException("Invalid receiver subscription tuning");
        }

        double bandwidth = receiverBandwidth(registration.receiver);
        double skirt = receiverSkirt(registration.receiver);
        registration.subscribedMinHz = receiverLow(frequency, bandwidth, skirt);
        registration.subscribedMaxHz = receiverHigh(frequency, bandwidth, skirt);
    }

    boolean receiverSubscriptionCovers(FrequencyReceiver receiver, double frequencyHz) {
        Objects.requireNonNull(receiver);
        checkRunning();

        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            return false;
        }

        ReceiverRegistration registration = receivers.get(receiver);
        return registration != null && registration.subscribed && frequencyHz >= registration.subscribedMinHz && frequencyHz <= registration.subscribedMaxHz;
    }

    public void forEachReceiverSubscribedTo(double frequencyHz, java.util.function.Consumer<FrequencyReceiver> consumer) {
        Objects.requireNonNull(consumer);
        checkRunning();

        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid discovery frequency");
        }

        activeQueries++;
        try {
            receiverSubscriptionIndex.forEachContaining(frequencyHz, consumer);
        } finally {
            activeQueries--;
        }
    }

    private void enableReceiverSnapshotTracking(ReceiverRegistration registration) {
        if (registration.tracksWorldSnapshot) {
            return;
        }

        registration.tracksWorldSnapshot = true;
        if (registration.ownerEntity != null) {
            ReceiverOwnerPosition owner = receiverOwnerPositions.get(registration.ownerEntity);

            if (owner != null) {
                if (owner.snapshotTrackingCount++ == 0) {
                    owner.initialized = false;
                }
            }
        }
    }

    public void updateReceiverWorldPosition(FrequencyReceiver receiver) {
        Objects.requireNonNull(receiver);
        checkWritable();

        ReceiverRegistration registration = receivers.get(receiver);

        if (registration == null || !registration.subscribed) {
            throw new IllegalStateException("Receiver must be registered and subscribed");
        }

        Vec3 position = FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position()));
        receiverSpatialIndex.update(receiver, position.x, position.y, position.z);

        enableReceiverSnapshotTracking(registration);
        registration.hasWorldPositionSample = true;
        pendingReceiverSpatialRefreshes.remove(registration);

        if (registration.fixedWorldReceiver && registration.liveFallbackEntry != null) {
            receiverLiveFallbackIndex.remove(registration.liveFallbackEntry);
            registration.liveFallbackEntry = null;
        }
    }

    public void markReceiverWorldPositionDirty(FrequencyReceiver receiver) {
        Objects.requireNonNull(receiver);
        checkWritable();

        ReceiverRegistration registration = receivers.get(receiver);
        if (registration == null || !registration.subscribed) {
            throw new IllegalStateException("Receiver must be registered and subscribed");
        }

        enableReceiverSnapshotTracking(registration);
        markReceiverRegistrationDirty(registration);
    }

    private void markReceiverRegistrationDirty(ReceiverRegistration registration) {
        if (registration.removed || !registration.subscribed) {
            return;
        }

        if (registration.fixedWorldReceiver && registration.liveFallbackEntry == null) {
            registration.liveFallbackEntry = receiverLiveFallbackIndex.add(registration.receiver, registration.subscribedMinHz, registration.subscribedMaxHz);
        }

        if (registration.hasWorldPositionSample) {
            receiverSpatialIndex.remove(registration.receiver);
            registration.hasWorldPositionSample = false;
        }

        pendingReceiverSpatialRefreshes.add(registration);
    }

    public int processDirtyReceiverWorldPositions(int maxUpdates) {
        return processPendingReceiverPositions(maxUpdates, true);
    }

    int processDirtyReceiverWorldPositionsForTick(int maxAttempts) {
        return processPendingReceiverPositions(maxAttempts, false);
    }

    private int processPendingReceiverPositions(int maxAttempts, boolean failFast) {
        checkWritable();
        if (maxAttempts < 0) {
            throw new IllegalArgumentException("Negative spatial refresh budget");
        }

        int attempts = Math.min(maxAttempts, pendingReceiverSpatialRefreshes.size());
        int refreshed = 0;

        for (int i = 0; i < attempts; i++) {
            if (pendingReceiverSpatialRefreshes.isEmpty()) {
                break;
            }

            ReceiverRegistration registration = pendingReceiverSpatialRefreshes.iterator().next();
            if (registration.removed || !registration.subscribed) {
                pendingReceiverSpatialRefreshes.remove(registration);
                continue;
            }

            try {
                updateReceiverWorldPosition(registration.receiver);
                refreshed++;
            } catch (RuntimeException exception) {
                if (failFast) {
                    throw exception;
                }

                pendingReceiverSpatialRefreshes.remove(registration);
                pendingReceiverSpatialRefreshes.add(registration);

                long tick = level.getServer().getTickCount();
                if (tick >= nextReceiverRefreshWarningTick) {
                    LOGGER.warn("Receiver spatial refresh failed; queued for retry", exception);
                    nextReceiverRefreshWarningTick = tick + 1_200L;
                }
            }
        }

        return refreshed;
    }

    public int pendingReceiverWorldPositionRefreshCount() {
        checkRunning();
        return pendingReceiverSpatialRefreshes.size();
    }

    void forEachReceiverSubscribedSnapshotInRange(double frequencyHz, Vec3 worldCenter, double rangeMeters, java.util.function.Consumer<FrequencyReceiver> consumer) {
        Objects.requireNonNull(worldCenter);
        Objects.requireNonNull(consumer);
        checkRunning();

        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid discovery frequency");
        }

        activeQueries++;

        try {
            receiverSpatialIndex.forEachWithin(worldCenter.x, worldCenter.y, worldCenter.z, rangeMeters, receiver -> {
                ReceiverRegistration registration = receivers.get(receiver);
                if (registration == null || !registration.subscribed) {
                    return;
                }

                if (frequencyHz >= registration.subscribedMinHz && frequencyHz <= registration.subscribedMaxHz) {
                    consumer.accept(receiver);
                }
            });
        } finally {
            activeQueries--;
        }
    }

    void forEachReceiverSubscribedLiveInRange(double frequencyHz, Vec3 worldCenter, double rangeMeters, java.util.function.Consumer<FrequencyReceiver> consumer) {
        Objects.requireNonNull(worldCenter);
        Objects.requireNonNull(consumer);
        checkRunning();

        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid discovery frequency");
        }

        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) {
            throw new IllegalArgumentException("Invalid discovery range");
        }

        if (!Double.isFinite(worldCenter.x) || !Double.isFinite(worldCenter.y) || !Double.isFinite(worldCenter.z)) {
            throw new IllegalArgumentException("Invalid world-space center");
        }

        double rangeSquared = rangeMeters * rangeMeters;
        activeQueries++;
        try {
            receiverSubscriptionIndex.forEachContaining(frequencyHz, receiver -> {
                Vec3 worldPosition = Objects.requireNonNull(FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position())));
                if (!Double.isFinite(worldPosition.x) || !Double.isFinite(worldPosition.y) || !Double.isFinite(worldPosition.z)) {
                    throw new IllegalStateException("Invalid receiver world position");
                }

                double dx = worldPosition.x - worldCenter.x;
                double dy = worldPosition.y - worldCenter.y;
                double dz = worldPosition.z - worldCenter.z;

                if (Math.abs(dx) > rangeMeters || Math.abs(dy) > rangeMeters || Math.abs(dz) > rangeMeters) {
                    return;
                }

                boolean withinRange;

                if (rangeMeters > 1.0e154) {
                    withinRange = Math.hypot(Math.hypot(dx, dy), dz) <= rangeMeters;
                } else {
                    withinRange = Math.fma(dx, dx, Math.fma(dy, dy, dz * dz)) <= rangeSquared;
                }

                if (withinRange) {
                    consumer.accept(receiver);
                }
            });
        } finally {
            activeQueries--;
        }
    }

    public void forEachSubscribedReceiverInRange(double frequencyHz, Vec3 worldCenter, double rangeMeters, java.util.function.Consumer<FrequencyReceiver> consumer) {
        Objects.requireNonNull(worldCenter);
        Objects.requireNonNull(consumer);
        checkRunning();

        if (!Double.isFinite(frequencyHz) || frequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid discovery frequency");
        }

        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) {
            throw new IllegalArgumentException("Invalid discovery range");
        }

        if (!Double.isFinite(worldCenter.x) || !Double.isFinite(worldCenter.y) || !Double.isFinite(worldCenter.z)) {
            throw new IllegalArgumentException("Invalid world-space center");
        }

        double rangeSquared = rangeMeters * rangeMeters;

        activeQueries++;
        try {
            receiverSpatialIndex.forEachWithin(worldCenter.x, worldCenter.y, worldCenter.z, rangeMeters, receiver -> {
                ReceiverRegistration registration = receivers.get(receiver);

                if (registration == null || !registration.subscribed || !registration.fixedWorldReceiver || !registration.hasWorldPositionSample || registration.liveFallbackEntry != null) {
                    return;
                }

                if (frequencyHz >= registration.subscribedMinHz && frequencyHz <= registration.subscribedMaxHz) {
                    consumer.accept(receiver);
                }
            });

            receiverLiveFallbackIndex.forEachContaining(frequencyHz, receiver -> {
                Vec3 world = Objects.requireNonNull(FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position())));
                if (!Double.isFinite(world.x) || !Double.isFinite(world.y) || !Double.isFinite(world.z)) {
                    throw new IllegalStateException("Invalid receiver world position");
                }

                double dx = world.x - worldCenter.x;
                double dy = world.y - worldCenter.y;
                double dz = world.z - worldCenter.z;

                if (Math.abs(dx) > rangeMeters || Math.abs(dy) > rangeMeters || Math.abs(dz) > rangeMeters) {
                    return;
                }

                boolean withinRange = rangeMeters > 1.0e154 ? Math.hypot(Math.hypot(dx, dy), dz) <= rangeMeters : Math.fma(dx, dx, Math.fma(dy, dy, dz * dz)) <= rangeSquared;
                if (withinRange) {
                    consumer.accept(receiver);
                }
            });

        } finally {
            activeQueries--;
        }
    }

    public void forEachSubscribedReceiverForEmitterInRange(FrequencyEmitter emitter, double rangeMeters, java.util.function.Consumer<FrequencyReceiver> consumer) {
        Objects.requireNonNull(emitter);
        Objects.requireNonNull(consumer);
        checkRunning();

        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) {
            throw new IllegalArgumentException("Invalid discovery range");
        }

        Double registeredFrequency = emitters.get(emitter);
        if (registeredFrequency == null) {
            throw new IllegalStateException("Emitter is not registered");
        }

        if (!emitter.isEmitting()) {
            return;
        }

        FrequencySignal signal = Objects.requireNonNull(emitter.signal());
        if (Double.compare(registeredFrequency, signal.frequencyHz()) != 0) {
            throw new IllegalStateException("Emitter frequency changed without updateEmitter()");
        }

        Vec3 sourceWorldPosition = FrequencySpace.worldPosition(level, Objects.requireNonNull(emitter.position()));
        if (Double.compare(emitterBandwidths.getOrDefault(emitter, 0.0), signal.bandwidthHz()) != 0) {
            throw new IllegalStateException("Emitter bandwidth changed without updateEmitter()");
        }
        if (signal.bandwidthHz() == 0.0) {
            forEachSubscribedReceiverInRange(signal.frequencyHz(), sourceWorldPosition, rangeMeters, consumer);
            return;
        }

        double rangeSquared = rangeMeters * rangeMeters;
        activeQueries++;
        try {
            receiverSubscriptionIndex.forEachOverlapping(signal.lowFrequencyHz(), signal.highFrequencyHz(), receiver -> {
                ReceiverRegistration registration = receivers.get(receiver);
                if (registration == null || !registration.subscribed) return;
                if (receivedPowerFraction(signal, receiver.tunedFrequencyHz(), receiverBandwidth(receiver), receiverSkirt(receiver)) <= 0.0) return;
                Vec3 position = FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position()));
                double dx = position.x - sourceWorldPosition.x;
                double dy = position.y - sourceWorldPosition.y;
                double dz = position.z - sourceWorldPosition.z;
                if (rangeMeters > 1.0e154 ? Math.hypot(Math.hypot(dx, dy), dz) <= rangeMeters : Math.abs(dx) <= rangeMeters && Math.abs(dy) <= rangeMeters && Math.abs(dz) <= rangeMeters && Math.fma(dx, dx, Math.fma(dy, dy, dz * dz)) <= rangeSquared) consumer.accept(receiver);
            });
        } finally {
            activeQueries--;
        }
    }

    public FrequencyRegistration registerReceiverChunkBound(BlockPos ownerPos, FrequencyReceiver receiver) {
        Objects.requireNonNull(ownerPos);
        long chunkKey = ChunkPos.asLong(ownerPos.getX() >> 4, ownerPos.getZ() >> 4);

        return registerReceiverInternal(receiver, chunkKey, null);
    }

    FrequencyRegistration registerReceiverEntityBound(Entity owner, FrequencyReceiver receiver) {
        Objects.requireNonNull(owner);

        if (owner.isRemoved() || owner.level() != level) {
            throw new IllegalArgumentException("Receiver owner is removed or belongs to another level");
        }

        return registerReceiverInternal(receiver, null, owner);
    }

    private FrequencyRegistration registerReceiverInternal(FrequencyReceiver receiver, Long ownerChunk, Entity ownerEntity) {
        Objects.requireNonNull(receiver);
        checkWritable();

        if (receivers.containsKey(receiver)) {
            throw new IllegalStateException("Receiver already registered");
        }

        ReceiverRegistration registration = new ReceiverRegistration(receiver, ownerChunk, ownerEntity);
        receivers.put(receiver, registration);

        if (ownerChunk != null) {
            chunkRegistrations.computeIfAbsent(ownerChunk, unused -> new HashSet<>()).add(registration);
        }

        if (ownerEntity != null) {
            entityRegistrations.computeIfAbsent(ownerEntity, unused -> new HashSet<>()).add(registration);
        }

        if (ownerEntity != null) {
            receiverOwnerPositions.computeIfAbsent(ownerEntity, unused -> new ReceiverOwnerPosition()).receiverCount++;
        }

        return registration;
    }

    public FrequencyRegistration registerChunkBound(BlockPos ownerPos, FrequencyEmitter emitter) {
        Objects.requireNonNull(ownerPos);
        long chunkKey = ChunkPos.asLong(ownerPos.getX() >> 4, ownerPos.getZ() >> 4);
        return registerInternal(emitter, chunkKey, null);
    }

    FrequencyRegistration registerEntityBound(Entity owner, FrequencyEmitter emitter) {
        Objects.requireNonNull(owner);

        if (owner.isRemoved() || owner.level() != level) {
            throw new IllegalArgumentException("Emitter owner is removed or belongs to another level");
        }

        return registerInternal(emitter, null, owner);
    }

    private FrequencyRegistration registerInternal(FrequencyEmitter emitter, Long ownerChunk, Entity ownerEntity) {
        Objects.requireNonNull(emitter);
        checkWritable();

        if (emitters.containsKey(emitter)) {
            throw new IllegalStateException("Emitter already registered");
        }

        FrequencySignal signal = Objects.requireNonNull(emitter.signal());
        double frequency = signal.frequencyHz();

        Vec3 fixedWorldPosition = ownerChunk != null && emitter.hasFixedWorldPosition() ? Objects.requireNonNull(FrequencySpace.worldPosition(level, Objects.requireNonNull(emitter.position()))) : null;
        EmitterRegistration registration = new EmitterRegistration(emitter, ownerChunk, ownerEntity);

        if (fixedWorldPosition != null) {
            fixedEmitterSpatialIndex.update(emitter, fixedWorldPosition.x, fixedWorldPosition.y, fixedWorldPosition.z);
            fixedEmitterPositions.put(emitter, fixedWorldPosition);

            if (!fixedEmitterBoundsDirty) {
                expandFixedEmitterBounds(fixedWorldPosition);
            }
        } else {
            addToLiveIndex(emitter, frequency);
        }

        emitters.put(emitter, frequency);
        emitterBandwidths.put(emitter, signal.bandwidthHz());
        if (signal.bandwidthHz() > 0.0) broadbandEmitters.put(emitter, signal.lowFrequencyHz(), signal.highFrequencyHz());
        addToIndex(emitter, frequency);
        emitterSetRevision++;

        if (ownerChunk != null) {
            chunkRegistrations.computeIfAbsent(ownerChunk, unused -> new HashSet<>()).add(registration);
        }

        if (ownerEntity != null) {
            entityRegistrations.computeIfAbsent(ownerEntity, unused -> new HashSet<>()).add(registration);
            entityEmitterOwners.put(emitter, ownerEntity);
        }

        return registration;
    }

    private static void closeOwnerRegistrations(Set<FrequencyRegistration> registrations) {
        if (registrations == null) return;

        for (FrequencyRegistration registration : registrations) {
            registration.close();
        }
    }

    void onEntityLeave(Entity entity) {
        Objects.requireNonNull(entity);
        checkWritable();

        closeOwnerRegistrations(entityRegistrations.remove(entity));
    }

    void onTrackedEntityTick(Entity entity) {
        ReceiverOwnerPosition tracked = receiverOwnerPositions.get(entity);
        if (tracked == null || tracked.snapshotTrackingCount == 0) {
            return;
        }

        checkWritable();

        Vec3 position = Objects.requireNonNull(entity.position(), "Tracked entity position is unavailable");
        if (tracked.initialized && tracked.x == position.x && tracked.y == position.y && tracked.z == position.z) {
            return;
        }

        tracked.x = position.x;
        tracked.y = position.y;
        tracked.z = position.z;
        tracked.initialized = true;

        onEntityPositionChanged(entity);
    }

    void onEntityPositionChanged(Entity entity) {
        Objects.requireNonNull(entity);
        checkWritable();
        Set<FrequencyRegistration> owned = entityRegistrations.get(entity);

        if (owned == null) {
            return;
        }

        for (FrequencyRegistration registration : owned) {
            if (registration instanceof ReceiverRegistration receiver && receiver.tracksWorldSnapshot) {
                markReceiverRegistrationDirty(receiver);
            }
        }
    }

    void onChunkUnload(long chunkKey) {
        checkWritable();
        receptionWorldEpoch++;
        pathAttenuation.clearCachedPaths();

        closeOwnerRegistrations(chunkRegistrations.remove(chunkKey));
    }

    FrequencyRegistration registerSublevelBound(UUID sublevelId, FrequencyEmitter emitter) {
        Objects.requireNonNull(sublevelId);
        Objects.requireNonNull(emitter);
        checkWritable();

        return bindSublevel(sublevelId, register(emitter));
    }

    FrequencyRegistration registerReceiverSublevelBound(UUID sublevelId, FrequencyReceiver receiver) {
        Objects.requireNonNull(sublevelId);
        Objects.requireNonNull(receiver);
        checkWritable();

        return bindSublevel(sublevelId, registerReceiver(receiver));
    }

    private FrequencyRegistration bindSublevel(UUID sublevelId, FrequencyRegistration delegate) {
        final class BoundRegistration implements FrequencyRegistration {
            private boolean closed;

            @Override
            public void close() {
                if (closed) {
                    return;
                }

                delegate.close();
                closed = true;

                if (delegate instanceof ReceiverRegistration receiver) {
                    Set<ReceiverRegistration> owned = sublevelReceiverRegistrations.get(sublevelId);
                    if (owned != null) {
                        owned.remove(receiver);

                        if (owned.isEmpty()) {
                            sublevelReceiverRegistrations.remove(sublevelId);
                        }
                    }
                }

                Set<FrequencyRegistration> registrations = sublevelRegistrations.get(sublevelId);
                if (registrations != null) {
                    registrations.remove(this);

                    if (registrations.isEmpty()) {
                        sublevelRegistrations.remove(sublevelId);
                    }
                }
            }
        }

        FrequencyRegistration bound = new BoundRegistration();
        if (delegate instanceof ReceiverRegistration receiver) {
            sublevelReceiverRegistrations.computeIfAbsent(sublevelId, unused -> new HashSet<>()).add(receiver);
        }

        sublevelRegistrations.computeIfAbsent(sublevelId, unused -> new HashSet<>()).add(bound);

        return bound;
    }

    void onSublevelPoseChanged(UUID sublevelId) {
        Objects.requireNonNull(sublevelId);
        checkWritable();
        Set<ReceiverRegistration> owned = sublevelReceiverRegistrations.get(sublevelId);

        if (owned == null) {
            return;
        }

        for (ReceiverRegistration receiver : owned) {
            if (receiver.tracksWorldSnapshot) {
                markReceiverRegistrationDirty(receiver);
            }
        }
    }

    private static boolean hasTrackedSnapshot(Set<ReceiverRegistration> registrations) {
        if (registrations == null) {
            return false;
        }

        for (ReceiverRegistration registration : registrations) {
            if (!registration.removed && registration.subscribed && registration.tracksWorldSnapshot) {
                return true;
            }
        }

        return false;
    }

    void forEachTrackedReceiverSublevelId(java.util.function.Consumer<UUID> consumer) {
        Objects.requireNonNull(consumer);
        if (stopped) {
            return;
        }

        checkRunning();

        for (Map.Entry<UUID, Set<ReceiverRegistration>> entry : sublevelReceiverRegistrations.entrySet()) {
            if (hasTrackedSnapshot(entry.getValue())) {
                consumer.accept(entry.getKey());
            }
        }
    }

    boolean hasTrackedReceiverSublevel(UUID sublevelId) {
        Objects.requireNonNull(sublevelId);

        if (stopped) {
            return false;
        }

        checkRunning();
        return hasTrackedSnapshot(sublevelReceiverRegistrations.get(sublevelId));
    }

    void onSublevelRemoved(UUID sublevelId) {
        if (stopped) return;

        Objects.requireNonNull(sublevelId);
        checkWritable();
        receptionWorldEpoch++;

        Set<FrequencyRegistration> registrations = sublevelRegistrations.remove(sublevelId);
        sublevelReceiverRegistrations.remove(sublevelId);
        closeOwnerRegistrations(registrations);
    }

    public void updateEmitter(FrequencyEmitter emitter) {
        Objects.requireNonNull(emitter);
        checkWritable();

        Double previousFrequency = emitters.get(emitter);
        if (previousFrequency == null) throw new IllegalStateException("Emitter is not registered");

        FrequencySignal signal = Objects.requireNonNull(emitter.signal());
        double newFrequency = signal.frequencyHz();

        double previousBandwidth = emitterBandwidths.getOrDefault(emitter, 0.0);
        double newBandwidth = signal.bandwidthHz();
        if (Double.compare(previousFrequency, newFrequency) == 0 && Double.compare(previousBandwidth, newBandwidth) == 0) return;

        if (Double.compare(previousFrequency, newFrequency) != 0) {
            removeFromIndex(emitter, previousFrequency);
            addToIndex(emitter, newFrequency);

            if (!fixedEmitterPositions.containsKey(emitter)) {
                removeFromLiveIndex(emitter, previousFrequency);
                addToLiveIndex(emitter, newFrequency);
            }
        }

        broadbandEmitters.remove(emitter);
        if (newBandwidth > 0.0) broadbandEmitters.put(emitter, signal.lowFrequencyHz(), signal.highFrequencyHz());
        emitterBandwidths.put(emitter, newBandwidth);
        emitters.put(emitter, newFrequency);
        emitterSetRevision++;
    }

    public void sampleEmitterMotion(FrequencyEmitter emitter, FrequencyMotionSnapshot motion, FrequencyAccelerationTracker.Frame frame, UUID sublevelId, boolean continuous) {
        Objects.requireNonNull(emitter);
        Objects.requireNonNull(motion);
        Objects.requireNonNull(frame);
        checkWritable();

        if (!emitters.containsKey(emitter)) {
            throw new IllegalStateException("Emitter is not registered");
        }

        long tick = level.getServer().getTickCount();
        EmitterMotionSample sample = emitterMotionSamples.computeIfAbsent(emitter, unused -> new EmitterMotionSample());
        if (continuous && sample.tick == tick && sample.frame == frame && Objects.equals(sample.sublevelId, sublevelId)) {
            return;
        }

        FrequencyAccelerationTracker.Acceleration acceleration = sample.tracker.observe(motion, tick, level.dimension(), sublevelId, frame, continuous);

        sample.tick = tick;
        sample.motion = motion;
        sample.acceleration = acceleration;
        sample.frame = frame;
        sample.sublevelId = sublevelId;
        sample.entityId = null;
        sample.teleportEpoch = Long.MIN_VALUE;
        movingEmitterTick = Long.MIN_VALUE;
    }

    public void sampleEmitterMotion(FrequencyEmitter emitter, Entity entity, boolean continuous) {
        Objects.requireNonNull(emitter);
        Objects.requireNonNull(entity);
        checkWritable();

        if (!emitters.containsKey(emitter)) {
            throw new IllegalStateException("Emitter is not registered");
        }

        if (entity.isRemoved() || entity.level() != level) {
            throw new IllegalArgumentException("Emitter entity is removed or belongs to another level");
        }

        long epoch = FrequencyMotion.teleportEpoch(entity);
        UUID entityId = entity.getUUID();

        EmitterMotionSample previous = emitterMotionSamples.get(emitter);
        boolean sourceContinuous = continuous && (previous == null || (Objects.equals(previous.entityId, entityId) && previous.teleportEpoch == epoch));

        FrequencyMotion.EntityCapture captured = FrequencyMotion.captureEntityDetailed(level, entity);
        sampleEmitterMotion(emitter, captured.motion(), captured.frame(), captured.sublevelId(), sourceContinuous && !captured.unavailableBody());

        EmitterMotionSample current = emitterMotionSamples.get(emitter);
        current.entityId = entityId;
        current.teleportEpoch = epoch;
    }

    private static double receiverBandwidth(FrequencyReceiver receiver) {
        double bandwidth = receiver.bandwidthHz();
        if (!Double.isFinite(bandwidth) || bandwidth < 0.0) throw new IllegalArgumentException("Invalid receiver bandwidth");
        return bandwidth;
    }

    private static double receiverSkirt(FrequencyReceiver receiver) {
        double skirt = receiver.filterSkirtHz();
        if (!Double.isFinite(skirt) || skirt < 0.0) throw new IllegalArgumentException("Invalid receiver filter skirt");
        return skirt;
    }

    private static double receiverLow(double frequency, double bandwidth, double skirt) {
        return Math.max(0.0, frequency - bandwidth * 0.5 - skirt);
    }

    private static double receiverHigh(double frequency, double bandwidth, double skirt) {
        double maximum = frequency + bandwidth * 0.5 + skirt;
        if (!Double.isFinite(maximum)) throw new IllegalArgumentException("Receiver spectrum overflow");
        return maximum;
    }

    private static boolean overlaps(FrequencySignal signal, double low, double high) {
        return signal.highFrequencyHz() >= low && signal.lowFrequencyHz() <= high;
    }

    private static double receivedPowerFraction(FrequencySignal signal, double frequency, double bandwidth, double skirt) {
        return FrequencySpectrum.receivedPowerFraction(signal.frequencyHz(), signal.bandwidthHz(), frequency, bandwidth, skirt);
    }

    private boolean broadband(FrequencyEmitter emitter) {
        return emitterBandwidths.getOrDefault(emitter, 0.0) > 0.0;
    }

    public void forEachMatching(FrequencyReceiver receiver, BiConsumer<FrequencyEmitter, FrequencySignal> consumer) {
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(consumer);
        checkRunning();

        double frequency = receiver.tunedFrequencyHz();
        double bandwidth = receiverBandwidth(receiver);
        double skirt = receiverSkirt(receiver);
        if (!Double.isFinite(frequency) || frequency <= 0.0) throw new IllegalArgumentException("Invalid receiver tuning");
        double low = receiverLow(frequency, bandwidth, skirt);
        double high = receiverHigh(frequency, bandwidth, skirt);

        activeQueries++;
        try {
            for (FrequencyBucket bucket : byFrequency.subMap(low, true, high, true).values()) {
                for (int i = 0; i < bucket.size; i++) {
                    FrequencyEmitter emitter = bucket.get(i);
                    if (broadband(emitter) || !emitter.isEmitting()) continue;
                    FrequencySignal signal = Objects.requireNonNull(emitter.signal());
                    if (receivedPowerFraction(signal, frequency, bandwidth, skirt) > 0.0) consumer.accept(emitter, signal);
                }
            }
            broadbandEmitters.forEachOverlapping(low, high, emitter -> {
                if (!emitter.isEmitting()) return;
                FrequencySignal signal = Objects.requireNonNull(emitter.signal());
                if (receivedPowerFraction(signal, frequency, bandwidth, skirt) > 0.0) consumer.accept(emitter, signal);
            });
        } finally {
            activeQueries--;
        }
    }

    public void forEachMatchingInRange(FrequencyReceiver receiver, double rangeMeters, FrequencyMatchConsumer consumer) {
        Objects.requireNonNull(consumer);
        forEachInRange(receiver, rangeMeters, consumer, null);
    }

    private static boolean dopplerSpectrumMatches(FrequencySignal signal, double shiftedFrequency, double receiverFrequency, double bandwidth, double skirt) {
        double factor = shiftedFrequency / signal.frequencyHz();
        double shiftedBandwidth = signal.bandwidthHz() * factor;
        return shiftedFrequency > 0.0 && shiftedBandwidth >= 0.0
                && Double.isFinite(shiftedBandwidth)
                && FrequencySpectrum.receivedPowerFraction(shiftedFrequency, shiftedBandwidth, receiverFrequency, bandwidth, skirt) > 0.0;
    }

    public void forEachDopplerMatchingInRange(FrequencyReceiver receiver, double rangeMeters, double minPropagationSpeed, double maxEmitterSpeed, double maxReceiverSpeed, FrequencyDopplerMatchConsumer consumer) {
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(consumer);
        checkRunning();

        FrequencyMotionSnapshot receiverMotion = Objects.requireNonNull(receiver.motionSnapshot(level));

        forEachDopplerMatchingInRange(receiver, receiverMotion, rangeMeters, minPropagationSpeed, maxEmitterSpeed, maxReceiverSpeed, emitter -> Objects.requireNonNull(emitter.motionSnapshot(level)), consumer);
    }

    void forEachDopplerMatchingInRange(FrequencyReceiver receiver, FrequencyMotionSnapshot receiverMotion, double rangeMeters, double minPropagationSpeed, double maxEmitterSpeed, double maxReceiverSpeed, Function<FrequencyEmitter, FrequencyMotionSnapshot> emitterMotion, FrequencyDopplerMatchConsumer consumer) {
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(receiverMotion);
        Objects.requireNonNull(emitterMotion);
        Objects.requireNonNull(consumer);
        checkRunning();

        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) {
            throw new IllegalArgumentException("Invalid signal range");
        }

        double frequency = receiver.tunedFrequencyHz();
        double bandwidth = receiverBandwidth(receiver);
        double skirt = receiverSkirt(receiver);
        double tolerance = bandwidth * 0.5 + skirt;

        FrequencyDopplerBounds.Range candidates = FrequencyDopplerBounds.candidateRange(frequency, tolerance, minPropagationSpeed, maxEmitterSpeed, maxReceiverSpeed);

        double receiverSpeed = Math.hypot(Math.hypot(receiverMotion.vx(), receiverMotion.vy()), receiverMotion.vz());
        if (receiverSpeed > maxReceiverSpeed) {
            throw new IllegalArgumentException("Receiver velocity exceeds the declared Doppler bound");
        }

        double rangeSquared = rangeMeters * rangeMeters;

        activeQueries++;

        try {
            for (FrequencyBucket bucket : byFrequency.subMap(candidates.minHz(), true, candidates.maxHz(), true).values()) {
                for (int i = 0; i < bucket.size; i++) {
                    FrequencyEmitter emitter = bucket.get(i);
                    if (!broadband(emitter)) acceptDopplerCandidate(emitter, receiverMotion, emitterMotion, frequency, bandwidth, skirt, rangeSquared, minPropagationSpeed, maxEmitterSpeed, candidates, consumer);
                }
            }
            broadbandEmitters.forEachOverlapping(candidates.minHz(), candidates.maxHz(), emitter -> acceptDopplerCandidate(emitter, receiverMotion, emitterMotion, frequency, bandwidth, skirt, rangeSquared, minPropagationSpeed, maxEmitterSpeed, candidates, consumer));
        } finally {
            activeQueries--;
        }
    }

    public void forEachAccelerationDopplerMatchingInRange(FrequencyReceiver receiver, double rangeMeters, double minPropagationSpeed, double maxEmitterSpeed, double maxEmitterAcceleration, double maxReceiverSpeed, FrequencyDopplerMatchConsumer consumer) {
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(consumer);
        checkRunning();

        if (maxEmitterAcceleration == 0.0) {
            forEachDopplerMatchingInRange(receiver, rangeMeters, minPropagationSpeed, maxEmitterSpeed, maxReceiverSpeed, consumer);
            return;
        }

        FrequencyMotionSnapshot receiverMotion = Objects.requireNonNull(receiver.motionSnapshot(level));

        double frequency = receiver.tunedFrequencyHz();
        double bandwidth = receiverBandwidth(receiver);
        double skirt = receiverSkirt(receiver);
        double tolerance = bandwidth * 0.5 + skirt;

        FrequencyDopplerBounds.Range candidates = FrequencyAccelerationDopplerBounds.candidateRange(frequency, tolerance, minPropagationSpeed, rangeMeters, maxEmitterSpeed, maxEmitterAcceleration, maxReceiverSpeed);

        double receiverSpeed = Math.hypot(Math.hypot(receiverMotion.vx(), receiverMotion.vy()), receiverMotion.vz());
        if (receiverSpeed > maxReceiverSpeed) {
            throw new IllegalArgumentException("Receiver velocity exceeds the declared Doppler bound");
        }

        double rangeSquared = rangeMeters * rangeMeters;
        long tick = level.getServer().getTickCount();

        activeQueries++;

        try {
            for (FrequencyBucket bucket : byFrequency.subMap(candidates.minHz(), true, candidates.maxHz(), true).values()) {
                for (int i = 0; i < bucket.size; i++) {
                    FrequencyEmitter emitter = bucket.get(i);
                    if (!broadband(emitter)) acceptAccelerationDopplerCandidate(emitter, receiverMotion, frequency, bandwidth, skirt, rangeSquared, minPropagationSpeed, maxEmitterSpeed, maxEmitterAcceleration, tick, candidates, consumer);
                }
            }
            broadbandEmitters.forEachOverlapping(candidates.minHz(), candidates.maxHz(), emitter -> acceptAccelerationDopplerCandidate(emitter, receiverMotion, frequency, bandwidth, skirt, rangeSquared, minPropagationSpeed, maxEmitterSpeed, maxEmitterAcceleration, tick, candidates, consumer));
        } finally {
            activeQueries--;
        }
    }

    private void acceptDopplerCandidate(FrequencyEmitter emitter, FrequencyMotionSnapshot receiverMotion, Function<FrequencyEmitter, FrequencyMotionSnapshot> emitterMotion, double frequency, double bandwidth, double skirt, double rangeSquared, double minPropagationSpeed, double maxEmitterSpeed, FrequencyDopplerBounds.Range candidates, FrequencyDopplerMatchConsumer consumer) {
        if (!emitter.isEmitting()) return;

        FrequencySignal signal = Objects.requireNonNull(emitter.signal());
        if (!overlaps(signal, candidates.minHz(), candidates.maxHz())) return;

        if (signal.propagationSpeed() < minPropagationSpeed) {
            throw new IllegalArgumentException("Signal propagation speed is below the declared minimum");
        }

        FrequencyMotionSnapshot sourceMotion = Objects.requireNonNull(emitterMotion.apply(emitter));

        double dx = receiverMotion.x() - sourceMotion.x();
        double dy = receiverMotion.y() - sourceMotion.y();
        double dz = receiverMotion.z() - sourceMotion.z();

        double distanceSquared = dx * dx + dy * dy + dz * dz;
        if (!(distanceSquared <= rangeSquared)) return;

        double emitterSpeed = Math.hypot(Math.hypot(sourceMotion.vx(), sourceMotion.vy()), sourceMotion.vz());
        if (emitterSpeed > maxEmitterSpeed) {
            throw new IllegalArgumentException("Emitter velocity exceeds the declared Doppler bound");
        }

        double receivedFrequency = FrequencyDoppler.receivedFrequencyHz(signal.frequencyHz(), signal.propagationSpeed(), sourceMotion, receiverMotion);

        if (!dopplerSpectrumMatches(signal, receivedFrequency, frequency, bandwidth, skirt)) {
            return;
        }

        consumer.accept(emitter, signal, distanceSquared, receivedFrequency);
    }

    private void acceptAccelerationDopplerCandidate(FrequencyEmitter emitter, FrequencyMotionSnapshot receiverMotion, double frequency, double bandwidth, double skirt, double rangeSquared, double minPropagationSpeed, double maxEmitterSpeed, double maxEmitterAcceleration, long tick, FrequencyDopplerBounds.Range candidates, FrequencyDopplerMatchConsumer consumer) {
        if (!emitter.isEmitting()) return;

        FrequencySignal signal = Objects.requireNonNull(emitter.signal());

        if (!overlaps(signal, candidates.minHz(), candidates.maxHz())) return;

        if (signal.propagationSpeed() < minPropagationSpeed) {
            throw new IllegalArgumentException("Signal propagation speed is below the declared minimum");
        }

        EmitterMotionSample sampled = emitterMotionSamples.get(emitter);
        boolean currentSample = sampled != null && sampled.tick == tick;
        FrequencyMotionSnapshot sourceMotion = currentSample ? sampled.motion : Objects.requireNonNull(emitter.motionSnapshot(level));

        double dx = receiverMotion.x() - sourceMotion.x();
        double dy = receiverMotion.y() - sourceMotion.y();
        double dz = receiverMotion.z() - sourceMotion.z();

        double distanceSquared = dx * dx + dy * dy + dz * dz;

        if (!(distanceSquared <= rangeSquared)) {
            return;
        }

        double emitterSpeed = Math.hypot(Math.hypot(sourceMotion.vx(), sourceMotion.vy()), sourceMotion.vz());
        if (emitterSpeed > maxEmitterSpeed) {
            throw new IllegalArgumentException("Emitter velocity exceeds the declared Doppler bound");
        }

        FrequencyAccelerationTracker.Acceleration acceleration = currentSample ? sampled.acceleration : null;
        double receivedFrequency;

        if (acceleration == null || (acceleration.ax() == 0.0 && acceleration.ay() == 0.0 && acceleration.az() == 0.0) || distanceSquared == 0.0) {
            receivedFrequency = FrequencyDoppler.receivedFrequencyHz(signal.frequencyHz(), signal.propagationSpeed(), sourceMotion, receiverMotion);
        } else {
            double ax = acceleration.ax();
            double ay = acceleration.ay();
            double az = acceleration.az();

            double magnitude = Math.hypot(Math.hypot(ax, ay), az);

            if (!Double.isFinite(magnitude) || magnitude > maxEmitterAcceleration) {
                throw new IllegalArgumentException("Emitter acceleration exceeds the declared Doppler bound");
            }

            receivedFrequency = FrequencyRetardedDoppler.calculate(signal.frequencyHz(), signal.propagationSpeed(), sourceMotion, receiverMotion, ax, ay, az).receivedFrequencyHz();
        }

        if (!dopplerSpectrumMatches(signal, receivedFrequency, frequency, bandwidth, skirt)) {
            return;
        }

        consumer.accept(emitter, signal, distanceSquared, receivedFrequency);
    }

    private static boolean refractionRequested() {
        return FrequencyMaterialConfig.refractionEnabled() && FrequencyMaterialRules.captureRefractionSpeeds().configured();
    }

    public void receiveInRange(FrequencyReceiver receiver, double rangeMeters, FrequencyReceptionConsumer consumer) {
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(consumer);
        validateReceptionRequest(receiver, rangeMeters);

        ReceiverRegistration registration = receivers.get(receiver);

        if (registration == null || (registration.activeReceptionRequest == null && (FrequencyMaterialConfig.workerThreads() == 0 || (!FrequencyMaterialAttenuation.enabled() && !FrequencyMaterialConfig.reflectionEnabled() && !refractionRequested())))) {
            lastReceptionDecision = "synchronous";
            forEachReceivedInRange(receiver, rangeMeters, consumer);
            return;
        }

        queueReceptionRequest(new ReceptionRequest(receiver, registration, rangeMeters, consumer, null, 0));
    }

    public void receiveInRange(FrequencyReceiver receiver, double rangeMeters, FrequencyReceptionBatchConsumer consumer) {
        Objects.requireNonNull(receiver);
        Objects.requireNonNull(consumer);
        validateReceptionRequest(receiver, rangeMeters);

        ReceiverRegistration registration = receivers.get(receiver);

        if (registration == null) {
            throw new IllegalStateException("Batch receiver must be registered");
        }

        queueReceptionRequest(new ReceptionRequest(receiver, registration, rangeMeters, null, consumer, 0));
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public boolean isReceptionPending(FrequencyReceiver receiver, FrequencyReceptionBatchConsumer.Raw consumer) {
        checkRunning();
        Objects.requireNonNull(consumer);
        var registration = receivers.get(receiver);
        if (registration == null) return false;
        var active = registration.activeReceptionRequest;
        if (active != null && active.batchConsumer() == consumer) return true;
        var waiting = registration.waitingReceptionRequests;
        if (waiting != null) for (var request : waiting) if (request.batchConsumer() == consumer) return true;
        return false;
    }

    private void validateReceptionRequest(FrequencyReceiver receiver, double rangeMeters) {
        checkRunning();

        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) {
            throw new IllegalArgumentException("Invalid signal range");
        }

        double frequency = receiver.tunedFrequencyHz();
        double tolerance = receiver.toleranceHz();

        if (!Double.isFinite(frequency) || frequency <= 0.0 || !Double.isFinite(tolerance) || tolerance < 0.0) {
            throw new IllegalArgumentException("Invalid receiver tuning");
        }
    }

    private void queueReceptionRequest(ReceptionRequest request) {
        ReceiverRegistration registration = request.registration();
        ArrayDeque<ReceptionRequest> waiting = registration.waitingReceptionRequests;

        if (registration.activeReceptionRequest != null && waiting != null && !waiting.isEmpty()) {
            ReceptionRequest previous = waiting.peekLast();
            if (Double.compare(previous.range(), request.range()) == 0 && previous.consumer() == request.consumer() && previous.batchConsumer() == request.batchConsumer()) {
                waiting.removeLast();
                waiting.addLast(request);
                receptionSupersededRequests++;
                lastReceptionDecision = "coalesced_request";
                return;
            }
        }

        if (pendingReceptionBatchCount() >= MAX_QUEUED_RECEPTION) {
            throw new IllegalStateException("Spectra reception queue capacity exceeded");
        }

        if (registration.activeReceptionRequest == null) {
            registration.activeReceptionRequest = request;
            boolean first = receptionQueue.isEmpty();
            receptionQueue.addLast(request);
            if (first && !receptionProcessing) scheduleReceptionWakeup(true);
        } else {
            if (waiting == null) {
                waiting = new ArrayDeque<>();
                registration.waitingReceptionRequests = waiting;
            }
            waiting.addLast(request);
            registration.repeatedReception = true;
            receptionWaitingRequests++;
        }

        lastReceptionDecision = "queued_request";
    }

    void forEachReceivedInRange(FrequencyReceiver receiver, double rangeMeters, FrequencyReceptionConsumer consumer) {
        Objects.requireNonNull(consumer);
        forEachWaveInRange(receiver, rangeMeters, (emitter, signal, distance, amplitude, delay, phase, wave) -> consumer.accept(emitter, signal, distance, amplitude, delay, phase));
    }

    private void forEachWaveInRange(FrequencyReceiver receiver, double rangeMeters, WaveConsumer consumer) {
        Objects.requireNonNull(receiver);
        checkRunning();
        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) throw new IllegalArgumentException("Invalid signal range");
        double frequency = receiver.tunedFrequencyHz(), tolerance = receiver.toleranceHz();
        if (!Double.isFinite(frequency) || frequency <= 0.0 || !Double.isFinite(tolerance) || tolerance < 0.0) {
            throw new IllegalArgumentException("Invalid receiver tuning");
        }

        MotionPlan motion = motionPlan(receiver, null, rangeMeters);
        if (motion == null) {
            if (structureProviders == null || !FrequencyMaterialAttenuation.enabled() && !FrequencyMaterialConfig.reflectionEnabled() && !refractionRequested() || !structureProviders.hasStructures()) {
                forEachInRange(receiver, rangeMeters, null, (emitter, signal, distance, amplitude, delay, phase) -> consumer.accept(emitter, signal, distance, amplitude, delay, phase, null));
                return;
            }
            var position = FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position()));
            motion = new MotionPlan(FrequencySpectralReception.at(position, null), false, false, FrequencyMaterialConfig.reflectionEnabled(), refractionRequested(), FrequencySimulationTime.ticks(level));
        }

        var sampled = motion.receiver();
        Vec3 position = new Vec3(sampled.x(), sampled.y(), sampled.z());
        deliverMotionReception(receiver, position, rangeMeters, motion, frequency, receiverBandwidth(receiver), receiverSkirt(receiver), consumer);
    }

    private StructureProviderRegistry activeStructureProviders() {
        var providers = structureProviders;
        return providers != null && providers.hasStructures() ? providers : null;
    }

    private MotionPlan motionPlan(FrequencyReceiver receiver, Vec3 position, double range) {
        activeQueries++;
        try {
            return captureMotionPlan(receiver, position, range);
        } finally {
            activeQueries--;
        }
    }

    private MotionPlan captureMotionPlan(FrequencyReceiver receiver, Vec3 position, double range) {
        long tick = FrequencySimulationTime.ticks(level);
        boolean hasShips = SableStructureAccess.hasLoadedSublevels(level);
        if (movingEmitterTick != tick || movingEmitterGameTime != level.getGameTime() || movingEmitterRevision != emitterSetRevision) {
            movingEmitters.clear();
            for (FrequencyBucket bucket : liveByFrequency.values()) {
                for (int i = 0; i < bucket.size; i++) {
                    FrequencyEmitter emitter = bucket.get(i);
                    var sampled = emitterMotionSamples.get(emitter);
                    Entity owner = entityEmitterOwners.get(emitter);
                    var motion = sampled != null && sampled.tick == level.getServer().getTickCount() ? sampled.motion
                            : captureEndpointMotion(emitter, owner, hasShips);
                    if (FrequencySpectralReception.moving(motion)) movingEmitters.put(emitter, motion);
                }
            }
            movingEmitterTick = tick;
            movingEmitterGameTime = level.getGameTime();
            movingEmitterRevision = emitterSetRevision;
        }
        var registration = receivers.get(receiver);
        var sampled = captureEndpointMotion(receiver, registration == null ? null : registration.ownerEntity, hasShips);
        boolean reflection = FrequencyMaterialConfig.reflectionEnabled() && FrequencyMaterialConfig.maxPropagationPaths() > 1;
        boolean endpointsMoving = !movingEmitters.isEmpty() || FrequencySpectralReception.moving(sampled);
        boolean possibleReflectors = reflection && hasShips;
        boolean refraction = (hasShips || endpointsMoving) && refractionRequested();
        boolean possibleRefractors = hasShips && refraction;
        var providers = structureProviders;
        boolean registeredWaves = providers != null && (reflection || refractionRequested()) && providers.hasStructures();
        if (!endpointsMoving && !possibleReflectors && !possibleRefractors && !registeredWaves) return null;
        if (position == null) position = FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position()));
        boolean nearbyShips = (possibleReflectors || possibleRefractors) && !pathAttenuation.waveReceiverCandidates(position, range + 16.0).isEmpty();
        boolean nearbyRegistered = registeredWaves && providers.hasStructuresNear(position, range + 17.0);
        boolean reflectors = possibleReflectors && nearbyShips || reflection && nearbyRegistered;
        boolean refractors = possibleRefractors && nearbyShips || nearbyRegistered && refractionRequested();
        if (!endpointsMoving && !reflectors && !refractors) return null;
        return new MotionPlan(FrequencySpectralReception.at(position, sampled), reflectors, refractors, reflection, refraction || refractors, tick);
    }

    private FrequencyMotionSnapshot captureEndpointMotion(FrequencyEndpoint endpoint, Entity owner, boolean hasShips) {
        if (!DEFAULT_ENDPOINT_MOTION.get(endpoint.getClass())) return endpoint.motionSnapshot(level);
        Vec3 extra = endpoint.additionalWorldVelocityMetersPerSecond();
        if (extra == null) return endpoint.motionSnapshot(level);
        boolean extraMoving = extra.x != 0.0 || extra.y != 0.0 || extra.z != 0.0;
        if (!extraMoving && owner != null && owner.position() != null && owner.position().equals(endpoint.position())) {
            return FrequencyMotion.captureEntity(level, owner);
        }
        if (hasShips) return endpoint.motionSnapshot(level);
        if (!extraMoving) return null;
        Vec3 position = Objects.requireNonNull(endpoint.position());
        return new FrequencyMotionSnapshot(position.x, position.y, position.z, extra.x, extra.y, extra.z);
    }

    private List<ParallelCandidate> motionCandidates(FrequencyReceiver receiver, Vec3 position, double range, double frequency, double bandwidth, double skirt, MotionPlan plan) {
        ArrayList<ParallelCandidate> candidates = new ArrayList<>();
        double rangeSquared = range * range;
        if (FrequencySpectralReception.moving(plan.receiver()) || plan.reflectors() || plan.refractors()) {
            for (FrequencyBucket bucket : liveByFrequency.values()) {
                for (int i = 0; i < bucket.size; i++) {
                    acceptMotionCandidate(bucket.get(i), position, rangeSquared, frequency, bandwidth, skirt, plan, candidates);
                }
            }
            fixedEmitterSpatialIndex.forEachWithin(position.x, position.y, position.z, range, emitter -> acceptMotionCandidate(emitter, position, rangeSquared, frequency, bandwidth, skirt, plan, candidates));
        } else {
            forEachMatchingInRange(receiver, range, (emitter, signal, distance) -> {
                if (!movingEmitters.containsKey(emitter)) {
                    Vec3 source = fixedEmitterPositions.get(emitter);
                    if (source == null) source = FrequencySpace.worldPosition(level, Objects.requireNonNull(emitter.position()));
                    candidates.add(new ParallelCandidate(emitter, signal, source, distance));
                }
            });
            for (FrequencyEmitter emitter : movingEmitters.keySet()) {
                acceptMotionCandidate(emitter, position, rangeSquared, frequency, bandwidth, skirt, plan, candidates);
            }
        }

        return List.copyOf(candidates);
    }

    private void acceptMotionCandidate(FrequencyEmitter emitter, Vec3 position, double rangeSquared, double frequency, double bandwidth, double skirt, MotionPlan plan, List<ParallelCandidate> candidates) {
        if (!emitter.isEmitting()) return;
        Vec3 source = fixedEmitterPositions.get(emitter);
        if (source == null) source = FrequencySpace.worldPosition(level, Objects.requireNonNull(emitter.position()));
        double distance = source.distanceToSqr(position);
        if (!(distance <= rangeSquared)) return;
        FrequencySignal signal = Objects.requireNonNull(emitter.signal());
        var sourceMotion = movingEmitters.get(emitter);
        boolean moving = sourceMotion != null || FrequencySpectralReception.moving(plan.receiver()) || plan.reflectors() || plan.refractors();
        if (!moving) {
            if (receivedPowerFraction(signal, frequency, bandwidth, skirt) > 0.0) candidates.add(new ParallelCandidate(emitter, signal, source, distance));
            return;
        }

        var tx = FrequencySpectralReception.at(source, sourceMotion);
        if ((!plan.reflection() && !plan.refraction() || signal.amplitude() == 0.0) && FrequencySpectralReception.powerFraction(signal, FrequencySpectralReception.shiftedFrequency(signal, tx, plan.receiver()), frequency, bandwidth, skirt) <= 0.0) return;
        candidates.add(new ParallelCandidate(emitter, signal, source, distance, tx));
    }

    private void deliverMotionReception(FrequencyReceiver receiver, Vec3 position, double range, MotionPlan motion, double frequency, double bandwidth, double skirt, WaveConsumer consumer) {
        activeQueries++;
        boolean chunkBatch = false;
        try {
            List<ParallelCandidate> candidates = motionCandidates(receiver, position, range, frequency, bandwidth, skirt, motion);
            if (candidates.isEmpty()) return;
            boolean reflection = FrequencyMaterialConfig.reflectionEnabled();
            boolean materials = FrequencyMaterialAttenuation.enabled();
            boolean refraction = refractionRequested();
            List<? extends SubLevelAccess> ships = List.of();
            if (reflection || materials || refraction) {
                pathAttenuation.beginReceptionChunkBatch();
                chunkBatch = true;
                ships = reflection || refraction ? pathAttenuation.waveReceiverCandidates(position, range) : pathAttenuation.receiverCandidates(position, range);
            }
            WaveReceptionReflection.Capture sharedCapture = null;
            ReflectionSplit split = null;
            WavePathSolver.PreparedSurfaces sharedSurfaces = null;
            int maxPaths = reflection ? FrequencyMaterialConfig.maxPropagationPaths() : 1;
            var providers = reflection || materials || refraction ? activeStructureProviders() : null;
            FrequencySableReceptionSnapshot direct = providers == null ? null : providers.captureInput(new FrequencySableReceptionSnapshot.BatchInput(position, candidates.stream().map(ParallelCandidate::position).toList(), ships));
            boolean physicalRefraction = refraction && (!ships.isEmpty() || direct != null && direct.hasCapturedShips() || motion.refractors() || candidates.stream().anyMatch(c -> c.motion() != null));
            String rawCapture = "not requested";
            if (maxPaths > 1 || physicalRefraction) {
                var eligible = candidates.stream().filter(c -> c.signal().amplitude() > 0.0)
                        .map(ParallelCandidate::position).toList();
                if (!eligible.isEmpty()) {
                    var input = new FrequencySableReceptionSnapshot.BatchInput(position, eligible, ships);
                    var bounds = WaveReceptionReflection.bounds(level, List.of(input));
                    if (bounds != null) {
                        try {
                            sharedCapture = receptionProviders().captureGeometry(reflectionGeometry, bounds, reflectionResolver, true, direct);
                            if (sharedCapture != null && maxPaths > 1) sharedSurfaces = sharedCapture.preparedSurfaces();
                        } catch (IllegalArgumentException | IllegalStateException exception) {
                            sharedCapture = null;
                            sharedSurfaces = null;
                        }
                    }
                    if (rawSync != null) rawCapture = rawCaptureInfo(true, bounds, sharedCapture, eligible.size());
                    if (sharedCapture == null && eligible.size() > 1) split = splitReflectionGeometry(WaveReceptionReflection.coverageSession(level), input, new HashMap<>(), region -> receptionProviders().captureGeometry(reflectionGeometry, region, reflectionResolver, true, direct), rawSync != null);
                }
            }
            MaterialCandidates broadbandMaterials = null;
            int path = -1;
            for (var candidate : candidates) {
                path++;
                FrequencySignal signal = candidate.signal();
                var region = split == null ? null : split.sources().get(candidate.position());
                var capture = region == null ? sharedCapture : region.capture();
                var surfaces = region == null ? sharedSurfaces : region.surfaces(reflection, maxPaths);
                var raw = beginRawSync(signal, frequency, bandwidth, skirt);
                if (raw != null) raw.capture(rawSurfaceInfo(region == null ? rawCapture : region.raw(), capture, surfaces, maxPaths > 1));
                try {
                    if (signal.bandwidthHz() > 0.0 && signal.amplitude() > 0.0 && (reflection || refraction || materials && FrequencyMaterialRules.hasFrequencyProfiles()) && !FrequencySpectralReception.moving(candidate.motion()) && !FrequencySpectralReception.moving(motion.receiver()) && (capture != null ? capture.supportsStationaryRefraction() : ships.isEmpty() || !reflection && !refraction)) {
                        if (receivedPowerFraction(signal, frequency, bandwidth, skirt) <= 0.0) continue;
                        if (broadbandMaterials == null) {
                            broadbandMaterials = new MaterialCandidates(receiver, range);
                            broadbandMaterials.ships = ships;
                            broadbandMaterials.resolved = true;
                        }
                        var result = evaluateBroadband(signal, candidate.position(), position, candidate.distanceSquared(), range, frequency, bandwidth, skirt, reflection, refraction, capture, surfaces, maxPaths, direct, path, broadbandMaterials);
                        consumer.accept(candidate.emitter(), signal, candidate.distanceSquared(), result.amplitude(), result.delay(), result.phase(), null);
                        continue;
                    }
                    if (candidate.motion() != null && signal.bandwidthHz() > 0.0 && signal.amplitude() > 0.0 && (reflection || refraction || materials && FrequencyMaterialRules.hasFrequencyProfiles())) {
                        if (broadbandMaterials == null) {
                            broadbandMaterials = new MaterialCandidates(receiver, range);
                            broadbandMaterials.ships = ships;
                            broadbandMaterials.resolved = true;
                        }
                        var result = evaluateMovingBroadband(signal, candidate.position(), position, candidate.distanceSquared(), range, frequency, bandwidth, skirt, reflection, refraction, capture, surfaces, maxPaths, direct, path, broadbandMaterials, candidate.motion(), motion.receiver());
                        var wave = movingBroadbandWave(signal, motion.tick(), frequency, bandwidth, skirt, result);
                        if (wave.matched()) consumer.accept(candidate.emitter(), signal, candidate.distanceSquared(), wave.amplitude(), result.delay(), wave.phase(), wave);
                        continue;
                    }
                    double distance = Math.sqrt(candidate.distanceSquared());
                    double amplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), distance);
                    double delay = FrequencyPropagation.travelTimeSeconds(distance, signal.propagationSpeed());
                    double shifted = Double.NaN;
                    MinecraftJointWavePath.Result shipResult = null;
                    var directGeometry = raw == null ? null : RawWaveTrace.straight();
                    if (physicalRefraction && capture != null && amplitude != 0.0) {
                        if (capture.supportsStationaryRefraction() && !FrequencySpectralReception.moving(candidate.motion()) && !FrequencySpectralReception.moving(motion.receiver())) {
                            shipResult = capture.evaluateStationaryRefraction(candidate.position(), position, signal, range, reflection);
                        } else if (candidate.motion() != null) {
                            shipResult = capture.evaluateMovingRefraction(candidate.position(), position, signal, range, reflection, candidate.motion(), motion.receiver());
                        }
                    }
                    if (shipResult != null) {
                        shifted = shipResult.receivedFrequencyHz();
                        amplitude = shipResult.amplitude(signal.amplitude());
                        delay = shipResult.delaySeconds();
                        if (raw != null) directGeometry = RawWaveTrace.geometry(shipResult.crossingCount(), shipResult::x, shipResult::y, shipResult::z, shipResult::reflection);
                    } else if (amplitude != 0.0 && direct != null) {
                        var result = refraction && !physicalRefraction ? REFRACTED_RESULT.get() : null;
                        if (result != null && direct.evaluateRefractedWorld(path, range, signal.frequencyHz(), signal.propagationSpeed(), reflection, receptionWave, result)) {
                            amplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), result.distance()) * result.amplitudeFactor();
                            delay = result.delaySeconds();
                            if (raw != null) directGeometry = RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, index -> false);
                        } else if (reflection || materials) {
                            amplitude *= direct.factor(path, signal.frequencyHz(), reflection, receptionWave, distance);
                        }
                    } else if (amplitude != 0.0 && (reflection || materials)) {
                        amplitude *= reflection
                                ? pathAttenuation.factorForDirectWaveReception(candidate.position(), position, ships, signal.frequencyHz(), receptionWave)
                                : FrequencyMaterialRules.hasFrequencyProfiles()
                                    ? receptionWave.evaluate(candidate.position(), position, ships, signal.frequencyHz(), false)
                                    : pathAttenuation.factorForReception(candidate.position(), position, ships);
                    }
                    if (candidate.motion() != null) {
                        if (Double.isNaN(shifted)) shifted = FrequencySpectralReception.shiftedFrequency(signal, candidate.motion(), motion.receiver());
                        if (raw != null) raw.add(directGeometry, shifted, amplitude, delay, signal.phaseRadians(), false);
                        var wave = FrequencySpectralReception.evaluate(signal, motion.tick(), candidate.motion(), motion.receiver(), frequency, bandwidth, skirt, amplitude, delay, shifted, capture, surfaces, maxPaths, refraction);
                        if (wave.matched()) consumer.accept(candidate.emitter(), signal, candidate.distanceSquared(), wave.amplitude(), delay, wave.phase(), wave);
                    } else {
                        double gain = Math.sqrt(receivedPowerFraction(signal, frequency, bandwidth, skirt));
                        amplitude *= gain;
                        if (raw != null) { raw.add(directGeometry, signal.frequencyHz(), amplitude, delay, signal.phaseRadians(), true); raw.sourceFiltered(); if (signal.bandwidthHz() == 0.0) raw.enginePaths(amplitude > 0.0 ? 1 : 0); }
                        double phase = receivedPhase(signal, amplitude, delay);
                        if (surfaces != null && (surfaces.surfaceCount() != 0 || capture.diffractionEnabled()) && signal.bandwidthHz() == 0.0 && signal.amplitude() > 0.0 && Double.isFinite(amplitude)) {
                            var result = capture.evaluateReception(surfaces, candidate.position(), position, signal, signal.amplitude() * gain, amplitude, delay, maxPaths, refraction && !FrequencySpectralReception.moving(motion.receiver()));
                            if (raw != null) raw.enginePaths(result.paths());
                            if (result.paths() > (amplitude > 0.0 ? 1 : 0)) {
                                amplitude = result.amplitude();
                                phase = result.phaseRadians();
                            }
                        }
                        consumer.accept(candidate.emitter(), signal, candidate.distanceSquared(), amplitude, delay, phase, null);
                    }
                } finally {
                    finishRawSync(raw, candidate.emitter(), candidate.position(), position);
                }
            }
        } finally {
            try {
                if (chunkBatch) pathAttenuation.endReceptionChunkBatch();
            } finally {
                activeQueries--;
            }
        }
    }

    private void forEachInRange(FrequencyReceiver receiver, double rangeMeters, FrequencyMatchConsumer matchConsumer, FrequencyReceptionConsumer receptionConsumer) {
        Objects.requireNonNull(receiver);
        checkRunning();

        if (!Double.isFinite(rangeMeters) || rangeMeters < 0.0) {
            throw new IllegalArgumentException("Invalid signal range");
        }

        double frequency = receiver.tunedFrequencyHz();
        double tolerance = receiver.toleranceHz();

        if (!Double.isFinite(frequency) || frequency <= 0.0 || !Double.isFinite(tolerance) || tolerance < 0.0) {
            throw new IllegalArgumentException("Invalid receiver tuning");
        }

        double bandwidth = receiverBandwidth(receiver);
        double skirt = receiverSkirt(receiver);
        double minFrequency = receiverLow(frequency, bandwidth, skirt);
        double maxFrequency = receiverHigh(frequency, bandwidth, skirt);
        double rangeSquared = rangeMeters * rangeMeters;

        Vec3 receiverPos = Objects.requireNonNull(receiver.position());
        NavigableMap<Double, FrequencyBucket> matchingBuckets = byFrequency.subMap(minFrequency, true, maxFrequency, true);

        if (matchingBuckets.isEmpty() && broadbandEmitters.size() == 0) {
            return;
        }

        Vec3 receiverWorldPos = FrequencySpace.worldPosition(level, receiverPos);
        activeQueries++;
        boolean chunkBatchStarted = false;

        try {
            if (receptionConsumer != null && (FrequencyMaterialAttenuation.enabled() || FrequencyMaterialConfig.reflectionEnabled() || refractionRequested())) {
                pathAttenuation.beginReceptionChunkBatch();
                chunkBatchStarted = true;
            }

            MaterialCandidates shipCandidates = receptionConsumer == null ? null : new MaterialCandidates(receiver, rangeMeters);
            if (shipCandidates != null && level.getServer() != null && level.getServer().isSameThread()) {
                shipCandidates.reflectedArrivals = FrequencyMaterialConfig.reflectionEnabled() && FrequencyMaterialConfig.maxPropagationPaths() > 1;
                if (refractionRequested()) {
                    shipCandidates.ships = pathAttenuation.waveReceiverCandidates(receiverWorldPos, rangeMeters);
                    shipCandidates.resolved = true;
                    shipCandidates.refraction = true;
                }

                if (shipCandidates.reflectedArrivals || shipCandidates.refraction) shipCandidates.arrivals = new ArrayList<>();
            }
            int fixedCandidates = 0;

            if (fixedEmitterSpatialIndex.size() >= 512) {
                for (Map.Entry<Double, FrequencyBucket> entry : matchingBuckets.entrySet()) {
                    FrequencyBucket live = liveByFrequency.get(entry.getKey());
                    fixedCandidates += entry.getValue().size - (live == null ? 0 : live.size);
                }
            }

            boolean useIndex = fixedEmitterSpatialIndex.favorsIndex(receiverWorldPos.x, receiverWorldPos.y, receiverWorldPos.z, rangeMeters, fixedCandidates);
            if (useIndex) {
                for (FrequencyBucket bucket : liveByFrequency.subMap(minFrequency, true, maxFrequency, true).values()) {
                    for (int i = 0; i < bucket.size; i++) {
                        FrequencyEmitter emitter = bucket.get(i);
                        if (!broadband(emitter)) acceptRangeCandidate(emitter, receiverWorldPos, frequency, bandwidth, skirt, rangeSquared, matchConsumer, receptionConsumer, null, shipCandidates);
                    }
                }

                fixedEmitterSpatialIndex.forEachWithin(receiverWorldPos.x, receiverWorldPos.y, receiverWorldPos.z, rangeMeters, emitter -> {
                    Double registeredFrequency = emitters.get(emitter);
                    if (registeredFrequency != null && registeredFrequency >= minFrequency && registeredFrequency <= maxFrequency) {
                        if (!broadband(emitter)) acceptRangeCandidate(emitter, receiverWorldPos, frequency, bandwidth, skirt, rangeSquared, matchConsumer, receptionConsumer, fixedEmitterPositions.get(emitter), shipCandidates);
                    }
                });
            } else {
                for (FrequencyBucket bucket : matchingBuckets.values()) {
                    for (int i = 0; i < bucket.size; i++) {
                        FrequencyEmitter emitter = bucket.get(i);
                        if (!broadband(emitter)) acceptRangeCandidate(emitter, receiverWorldPos, frequency, bandwidth, skirt, rangeSquared, matchConsumer, receptionConsumer, null, shipCandidates);
                    }
                }
            }
            if (broadbandEmitters.size() != 0) {
                broadbandEmitters.forEachOverlapping(minFrequency, maxFrequency, emitter -> acceptRangeCandidate(emitter, receiverWorldPos, frequency, bandwidth, skirt, rangeSquared, matchConsumer, receptionConsumer, fixedEmitterPositions.get(emitter), shipCandidates));
            }
            if (shipCandidates != null && shipCandidates.arrivals != null) {
                deliverSyncArrivals(shipCandidates, receiverWorldPos, receptionConsumer);
            }
        } finally {
            try {
                if (chunkBatchStarted) {
                    pathAttenuation.endReceptionChunkBatch();
                }
            } finally {
                activeQueries--;
            }
        }
    }

    private void acceptRangeCandidate(FrequencyEmitter emitter, Vec3 receiverWorldPos, double frequency, double bandwidth, double skirt, double rangeSquared, FrequencyMatchConsumer matchConsumer, FrequencyReceptionConsumer receptionConsumer, Vec3 fixedWorldPosition, MaterialCandidates shipCandidates) {
        if (!emitter.isEmitting()) {
            return;
        }

        FrequencySignal signal = Objects.requireNonNull(emitter.signal());
        double powerFraction = receivedPowerFraction(signal, frequency, bandwidth, skirt);
        if (powerFraction <= 0.0) return;

        Vec3 emitterWorldPos = fixedWorldPosition != null ? fixedWorldPosition : FrequencySpace.worldPosition(level, Objects.requireNonNull(emitter.position()));

        double distanceSquared = emitterWorldPos.distanceToSqr(receiverWorldPos);
        if (!(distanceSquared <= rangeSquared)) {
            return;
        }

        if (receptionConsumer == null) {
            matchConsumer.accept(emitter, signal, distanceSquared);
            return;
        }

        double distance = Math.sqrt(distanceSquared);
        if (shipCandidates.arrivals == null && signal.bandwidthHz() > 0.0 && signal.amplitude() > 0.0 && FrequencyMaterialAttenuation.enabled() && FrequencyMaterialRules.hasFrequencyProfiles()) {
            var raw = beginRawSync(signal, frequency, bandwidth, skirt);
            if (raw != null) raw.capture("not requested");
            try {
                var result = evaluateBroadband(signal, emitterWorldPos, receiverWorldPos, distanceSquared, shipCandidates.rangeMeters, frequency, bandwidth, skirt, FrequencyMaterialConfig.reflectionEnabled(), false, null, null, 1, null, 0, shipCandidates);
                receptionConsumer.accept(emitter, signal, distanceSquared, result.amplitude(), result.delay(), result.phase());
            } finally {
                finishRawSync(raw, emitter, emitterWorldPos, receiverWorldPos);
            }
            return;
        }

        double amplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), distance);
        if (signal.bandwidthHz() != 0.0 || skirt != 0.0) amplitude *= Math.sqrt(powerFraction);

        if (amplitude != 0.0 && !shipCandidates.refraction) amplitude *= directMaterialFactor(emitterWorldPos, receiverWorldPos, signal, shipCandidates);

        double travelTime = FrequencyPropagation.travelTimeSeconds(distance, signal.propagationSpeed());
        if (shipCandidates.arrivals != null) {
            double sourceAmplitude = signal.amplitude();
            if (signal.bandwidthHz() != 0.0 || skirt != 0.0) sourceAmplitude *= Math.sqrt(powerFraction);
            shipCandidates.arrivals.add(new SyncArrival(emitter, signal, emitterWorldPos, distanceSquared, amplitude, travelTime, sourceAmplitude));
        } else {
            var raw = beginRawSync(signal, frequency, bandwidth, skirt);
            if (raw != null) {
                try {
                    raw.capture("not requested");
                    if (signal.bandwidthHz() == 0.0) raw.enginePaths(amplitude > 0.0 ? 1 : 0);
                    raw.add(RawWaveTrace.straight(), signal.frequencyHz(), amplitude, travelTime, signal.phaseRadians(), true);
                } finally {
                    finishRawSync(raw, emitter, emitterWorldPos, receiverWorldPos);
                }
            }
            receptionConsumer.accept(emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase(signal, amplitude, travelTime));
        }
    }

    private FrequencyBroadbandReception.Result evaluateBroadband(FrequencySignal signal, Vec3 source, Vec3 receiver, double distanceSquared, double range, double frequency, double bandwidth, double skirt, boolean reflection, boolean refraction, WaveReceptionReflection.Capture capture, WavePathSolver.PreparedSurfaces surfaces, int maxPaths, FrequencySableReceptionSnapshot snapshot, int path, MaterialCandidates candidates) {
        double distance = Math.sqrt(distanceSquared);
        double directAmplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), distance), directDelay = FrequencyPropagation.travelTimeSeconds(distance, signal.propagationSpeed());
        boolean materials = snapshot == null ? FrequencyMaterialAttenuation.enabled() : snapshot.materialsEnabled();
        double[] breakpoints = materials && FrequencyMaterialRules.hasFrequencyProfiles() ? FrequencyMaterialRules.frequencyBandBreakpoints(signal.lowFrequencyHz(), signal.highFrequencyHz()) : null;
        boolean diffraction = reflection && capture != null && surfaces != null && maxPaths > 1 && capture.mayHaveStationaryDiffraction(source, receiver, signal.frequencyHz());
        boolean worldRefraction = refraction && snapshot != null && !snapshot.hasCapturedShips() && (!snapshot.hasRegisteredStructureCapture() || capture == null || !capture.hasCapturedShips());
        var rawTrace = RawWaveTrace.current();
        class Sampler implements FrequencyBroadbandReception.PathSampler {
            private StationaryBandPath direct, straight;
            private List<StationaryBandPath> reflected;
            private boolean first = true;

            @Override
            public void sample(double hz, FrequencyBroadbandReception.Paths arrivals) {
                if (rawTrace != null) rawTrace.sample(hz);
                var raw = rawTrace == null ? null : RawWaveTrace.current();
                RawWaveTrace.Geometry geometry = raw == null ? null : RawWaveTrace.straight();
                boolean prepare = first && breakpoints != null;
                first = false;
                FrequencySignal carrier = null;
                double amplitude, delay, phase = signal.phaseRadians();
                if (direct != null) {
                    geometry = raw == null ? null : direct.rawGeometry();
                    amplitude = direct.amplitudeAt(hz);
                    delay = direct.delay();
                    phase = direct.phase();
                } else {
                    if (refraction || snapshot == null) carrier = new FrequencySignal(hz, signal.amplitude(), signal.phaseRadians(), signal.propagationSpeed());
                    amplitude = directAmplitude;
                    delay = directDelay;
                    boolean refracted = false;
                    if (refraction) {
                        if (worldRefraction) {
                            var result = REFRACTED_RESULT.get();
                            if (snapshot.evaluateRefractedWorld(path, range, hz, signal.propagationSpeed(), reflection, receptionWave, result)) {
                                amplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), result.distance()) * result.amplitudeFactor();
                                delay = result.delaySeconds();
                                refracted = true;
                                if (raw != null) geometry = RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, index -> false);
                                if (prepare) direct = snapshot.prepareStationaryBandDirect(path, carrier, result);
                            }
                        } else if (capture != null) {
                            var result = capture.evaluateStationaryRefraction(source, receiver, carrier, range, reflection);
                            if (result != null) {
                                amplitude = result.amplitude(signal.amplitude());
                                delay = result.delaySeconds();
                                refracted = true;
                                if (raw != null) geometry = RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, result::reflection);
                                if (prepare) direct = capture.prepareStationaryBandDirect(source, receiver, carrier, result);
                            }
                        }
                    }

                    if (!refracted && amplitude != 0.0) {
                        double factor = straight != null ? straight.amplitudeAt(hz) : snapshot != null ? snapshot.factor(path, hz, reflection, receptionWave, distance) : directMaterialFactor(source, receiver, carrier, candidates);
                        if (prepare && snapshot != null && !reflection && !refraction) straight = snapshot.prepareStraightBandFactor(path, distance, hz, factor);
                        amplitude *= factor;
                    }
                }

                if (raw != null) raw.add(geometry, hz, amplitude, delay, phase, false);
                arrivals.add(amplitude, delay, phase);
                if (Double.isFinite(amplitude) && reflection && capture != null && surfaces != null && maxPaths > 1) {
                    if (diffraction) {
                        if (carrier == null) carrier = new FrequencySignal(hz, signal.amplitude(), signal.phaseRadians(), signal.propagationSpeed());
                        if (capture.forEachReceptionDiffractionBandComponent(source, receiver, carrier, maxPaths, refraction, (shifted, received, pathDelay, offset) -> arrivals.add(received, pathDelay, offset))) {
                            if (raw != null) raw.enginePaths(arrivals.activeCount());
                            return;
                        }
                    }

                    if (!diffraction && prepare && refraction) reflected = capture.prepareStationaryBandComponents(surfaces, source, receiver, carrier, maxPaths);
                    if (reflected != null) {
                        for (var bandPath : reflected) {
                            double received = bandPath.amplitudeAt(hz);
                            if (raw != null) raw.add(bandPath.rawGeometry(), hz, received, bandPath.delay(), bandPath.phase(), false);
                            arrivals.add(received, bandPath.delay(), bandPath.phase());
                        }
                    } else {
                        if (carrier == null) carrier = new FrequencySignal(hz, signal.amplitude(), signal.phaseRadians(), signal.propagationSpeed());
                        capture.forEachStationaryBandComponent(surfaces, source, receiver, carrier, maxPaths, refraction, (shifted, received, pathDelay, offset) -> arrivals.add(received, pathDelay, offset));
                    }
                }
                if (raw != null) raw.enginePaths(arrivals.activeCount());
            }
        }
        return FrequencyBroadbandReception.evaluate(signal, frequency, bandwidth, skirt, breakpoints, diffraction, new Sampler());
    }

    private FrequencyBroadbandReception.MovingResult evaluateMovingBroadband(FrequencySignal signal, Vec3 source, Vec3 receiver, double distanceSquared, double range, double frequency, double bandwidth, double skirt, boolean reflection, boolean refraction, WaveReceptionReflection.Capture capture, WavePathSolver.PreparedSurfaces surfaces, int maxPaths, FrequencySableReceptionSnapshot snapshot, int path, MaterialCandidates candidates, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx) {
        double distance = Math.sqrt(distanceSquared);
        double directAmplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), distance), directDelay = FrequencyPropagation.travelTimeSeconds(distance, signal.propagationSpeed());
        boolean materials = snapshot == null ? FrequencyMaterialAttenuation.enabled() : snapshot.materialsEnabled();
        double[] breakpoints = materials && FrequencyMaterialRules.hasFrequencyProfiles() ? FrequencyMaterialRules.frequencyBandBreakpoints(signal.lowFrequencyHz(), signal.highFrequencyHz()) : null;
        boolean materialProfiles = materials && FrequencyMaterialRules.hasFrequencyProfiles();
        boolean diffraction = reflection && capture != null && surfaces != null && maxPaths > 1 && capture.mayHaveMovingDiffraction(source, receiver, tx, signal.frequencyHz());
        var rawTrace = RawWaveTrace.current();
        class Sampler implements FrequencyBroadbandReception.MovingPathSampler {
            private StationaryBandPath straight;

            @Override
            public void sample(double hz, FrequencyBroadbandReception.MovingPaths arrivals) {
                if (rawTrace != null) rawTrace.sample(hz);
                var raw = rawTrace == null ? null : RawWaveTrace.current();
                try (var band = materialProfiles && hz == signal.frequencyHz() ? FrequencyMaterialRules.beginMovingBand(signal.lowFrequencyHz(), signal.highFrequencyHz()) : null) {
                    var carrier = new FrequencySignal(hz, signal.amplitude(), signal.phaseRadians(), signal.propagationSpeed());
                    double amplitude = directAmplitude;
                    double delay = directDelay;
                    double shifted = FrequencySpectralReception.shiftedFrequency(carrier, tx, rx);
                    var result = refraction && capture != null ? capture.evaluateMovingRefraction(source, receiver, carrier, range, reflection, tx, rx) : null;
                    if (result != null) {
                        amplitude = result.amplitude(signal.amplitude());
                        delay = result.delaySeconds();
                        shifted = result.receivedFrequencyHz();
                    } else if (amplitude != 0.0) {
                        double factor = straight != null ? straight.amplitudeAt(hz) : snapshot != null ? snapshot.factor(path, hz, reflection, receptionWave, distance) : directMaterialFactor(source, receiver, carrier, candidates);
                        if (hz == signal.frequencyHz() && breakpoints != null && snapshot != null && !reflection && !refraction) straight = snapshot.prepareStraightBandFactor(path, distance, hz, factor);
                        amplitude *= factor;
                    }
                    if (raw != null) raw.add(result == null ? RawWaveTrace.straight() : RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, result::reflection), shifted, amplitude, delay, signal.phaseRadians(), false);
                    arrivals.add(shifted, amplitude, delay, signal.phaseRadians());
                    if (Double.isFinite(amplitude) && reflection && capture != null && surfaces != null && maxPaths > 1) {
                        java.util.function.DoublePredicate matches = shiftedHz -> FrequencySpectralReception.powerFraction(signal, signal.frequencyHz() * (shiftedHz / hz), frequency, bandwidth, skirt) > 0.0;
                        if (diffraction && capture.forEachReceptionDiffractionComponent(tx, rx, carrier, maxPaths, refraction, matches, arrivals::add)) {
                            if (band != null) arrivals.materialBreakpoints(band.breakpoints());
                            return;
                        }
                        if (!refraction || !capture.forEachJointSpectralComponent(surfaces, tx, rx, carrier, maxPaths, matches, arrivals::add)) {
                            capture.forEachSpectralComponent(surfaces, tx, rx, carrier, maxPaths, matches, arrivals::add);
                        }
                    }
                    if (band != null) arrivals.materialBreakpoints(band.breakpoints());
                }
            }
        }
        var sampler = new Sampler();
        if (diffraction) return FrequencyBroadbandReception.evaluateMovingVariable(signal, frequency, bandwidth, skirt, breakpoints, sampler);
        return snapshot != null ? FrequencyBroadbandReception.evaluateMovingCaptured(signal, frequency, bandwidth, skirt, breakpoints, sampler) : FrequencyBroadbandReception.evaluateMoving(signal, frequency, bandwidth, skirt, breakpoints, sampler);
    }

    private static FrequencySpectralReception.Wave movingBroadbandWave(FrequencySignal signal, long tick, double frequency, double bandwidth, double skirt, FrequencyBroadbandReception.MovingResult result) {
        var center = result.center();
        var builder = new FrequencySpectralReception.Builder(signal, tick, frequency, bandwidth, skirt, center.count());
        double directGain = center.count() == 0 ? 0.0 : builder.gain(center.frequency(0));
        if (Double.isFinite(result.amplitude())) {
            for (int i = 0; i < center.count(); i++) builder.add(center.frequency(i), center.amplitude(i), center.delay(i), center.phase(i));
        }
        var wave = builder.finish(directGain);
        return new FrequencySpectralReception.Wave(result.matched(), result.amplitude(), Double.isFinite(result.amplitude()) ? wave.phase() : Double.NaN, directGain, wave.components(), wave.referenceTick());
    }

    private double directMaterialFactor(Vec3 source, Vec3 receiver, FrequencySignal signal, MaterialCandidates candidates) {
        boolean reflection = FrequencyMaterialConfig.reflectionEnabled();
        if (!reflection && !FrequencyMaterialAttenuation.enabled()) return 1.0;
        if (!candidates.resolved) {
            candidates.ships = reflection ? pathAttenuation.waveReceiverCandidates(receiver, candidates.rangeMeters) : pathAttenuation.receiverCandidates(receiver, candidates.rangeMeters);
            candidates.resolved = true;
        }

        return reflection ? pathAttenuation.factorForDirectWaveReception(source, receiver, candidates.ships, signal.frequencyHz(), receptionWave)
                : FrequencyMaterialRules.hasFrequencyProfiles() ? receptionWave.evaluate(source, receiver, candidates.ships, signal.frequencyHz(), false)
                : pathAttenuation.factorForReception(source, receiver, candidates.ships);
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public record VisualPath(List<Vec3> points, double amplitude, double frequencyHz, double delaySeconds, double phaseRadians, int interactions) {
        public static final int MAX_POINTS = 256;
        public static final int REFLECTION = 1, REFRACTION = 2, DIFFRACTION = 4;

        public VisualPath(List<Vec3> points, double amplitude, double frequencyHz, double delaySeconds, double phaseRadians) {
            this(points, amplitude, frequencyHz, delaySeconds, phaseRadians, points.isEmpty() ? 0 : REFLECTION);
        }

        public VisualPath {
            points = List.copyOf(points);
            if ((interactions & ~(REFLECTION | REFRACTION | DIFFRACTION)) != 0 || points.isEmpty() != (interactions == 0)) throw new IllegalArgumentException("Invalid propagation interactions");
            if (points.size() > MAX_POINTS) throw new IllegalArgumentException("Too many propagation points");
            for (Vec3 point : points) if (!Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)) throw new IllegalArgumentException("Invalid propagation point");
            if (!Double.isFinite(amplitude) || amplitude < 0.0 || !Double.isFinite(frequencyHz) || frequencyHz <= 0.0 || !Double.isFinite(delaySeconds) || delaySeconds < 0.0 || !Double.isFinite(phaseRadians)) throw new IllegalArgumentException("Invalid visual arrival");
        }
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public record VisualReception(Vec3 transmitter, Vec3 receiver, double directPowerFraction, double combinedAmplitude, boolean completeWithinSearch, List<VisualPath> paths) {
        public VisualReception {
            paths = List.copyOf(paths);
            if (paths.size() > 8) throw new IllegalArgumentException("Too many propagation paths");
        }
    }

    private record VisualScene(FrequencySableReceptionSnapshot snapshot, WaveReceptionReflection.Capture capture, FrequencyMaterialRules.FrequencyProfileSnapshot profiles, boolean reflection, boolean refraction, int maxPaths, long tick) {}

    private record VisualArrival(List<Vec3> points, int interactions, double frequency, double amplitude, double delay, double offset) {}

    private VisualScene captureVisualScene(Vec3 from, Vec3 to, double searchRange, boolean movingEndpoints) {
        boolean reflection = FrequencyMaterialConfig.reflectionEnabled();
        boolean refraction = refractionRequested();
        int maxPaths = FrequencyMaterialConfig.maxPropagationPaths();
        var profiles = FrequencyMaterialRules.captureFrequencyProfiles();
        long tick = FrequencySimulationTime.ticks(level);
        if (!reflection && !refraction && !FrequencyMaterialAttenuation.enabled()) return new VisualScene(null, null, profiles, false, false, 1, tick);
        activeQueries++;
        try {
            var ships = reflection || refraction ? pathAttenuation.waveReceiverCandidates(to, searchRange) : pathAttenuation.receiverCandidates(to, searchRange);
            var registry = receptionProviders();
            var input = new FrequencySableReceptionSnapshot.BatchInput(to, List.of(from), ships);
            var snapshot = registry.captureInput(input);
            WaveReceptionReflection.Capture capture = null;
            if (reflection && maxPaths > 1 || refraction && (snapshot.hasCapturedShips() || movingEndpoints || registry.hasStructuresNear(to, searchRange + 17.0))) {
                var bounds = WaveReceptionReflection.bounds(level, List.of(input));
                if (bounds == null) return null;
                if (visualReflectionGeometry == null) visualReflectionGeometry = new WaveMaterialGeometryCache();
                capture = registry.captureGeometry(visualReflectionGeometry, bounds, reflectionResolver, true, snapshot);
                if (capture == null) return null;
            }

            return new VisualScene(snapshot, capture, profiles, reflection, refraction, maxPaths, tick);
        } finally {
            activeQueries--;
        }
    }

    private static List<Vec3> visualPoints(MinecraftJointWavePath.Result result, boolean geometry) {
        if (!geometry) return List.of();
        var points = new ArrayList<Vec3>(result.crossingCount());
        for (int i = 0; i < result.crossingCount(); i++) points.add(new Vec3(result.x(i), result.y(i), result.z(i)));
        return points;
    }

    private static int visualInteractions(MinecraftJointWavePath.Result result) {
        int interactions = 0;
        for (int i = 0; i < result.crossingCount(); i++) interactions |= result.reflection(i) ? VisualPath.REFLECTION : VisualPath.REFRACTION;
        return interactions;
    }

    private List<VisualArrival> visualArrivals(VisualScene scene, FrequencySignal signal, FrequencySignal carrier, Vec3 from, Vec3 to, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, double searchRange, double center, double bandwidth, double skirt, boolean unfiltered, boolean geometry, boolean diffraction, WavePathSolver.PreparedSurfaces surfaces) {
        double distance = from.distanceTo(to);
        double amplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), distance);
        double delay = FrequencyPropagation.travelTimeSeconds(distance, signal.propagationSpeed());
        double shifted = FrequencySpectralReception.shiftedFrequency(carrier, tx, rx);
        List<Vec3> points = List.of();
        int interactions = 0;
        boolean moving = FrequencySpectralReception.moving(tx) || FrequencySpectralReception.moving(rx) || scene.capture() != null && !scene.capture().supportsStationaryRefraction();
        boolean refracted = false;
        if (scene.refraction() && scene.snapshot() != null && !scene.snapshot().hasCapturedShips() && !moving && (!scene.snapshot().hasRegisteredStructureCapture() || scene.capture() == null || !scene.capture().hasCapturedShips())) {
            var result = REFRACTED_RESULT.get();
            if (scene.snapshot().evaluateRefractedWorld(0, searchRange, carrier.frequencyHz(), signal.propagationSpeed(), scene.reflection(), receptionWave, result)) {
                amplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), result.distance()) * result.amplitudeFactor();
                delay = result.delaySeconds();
                if (geometry) {
                    var crossings = new ArrayList<Vec3>(result.crossingCount());
                    for (int i = 0; i < result.crossingCount(); i++) crossings.add(new Vec3(result.x(i), result.y(i), result.z(i)));
                    points = crossings;
                    if (!points.isEmpty()) interactions = VisualPath.REFRACTION;
                }
                refracted = true;
            }
        } else if (scene.refraction() && scene.capture() != null) {
            var result = moving ? scene.capture().evaluateMovingRefraction(from, to, carrier, searchRange, scene.reflection(), tx, rx) : scene.capture().evaluateStationaryRefraction(from, to, carrier, searchRange, scene.reflection());
            if (result != null) {
                amplitude = result.amplitude(signal.amplitude());
                delay = result.delaySeconds();
                if (moving) shifted = result.receivedFrequencyHz();
                points = visualPoints(result, geometry);
                if (geometry) interactions = visualInteractions(result);
                refracted = true;
            }
        }

        if (!refracted && scene.snapshot() != null && amplitude != 0.0) amplitude *= scene.snapshot().factor(0, carrier.frequencyHz(), scene.reflection(), receptionWave, distance);
        var arrivals = new ArrayList<VisualArrival>(scene.maxPaths());
        arrivals.add(new VisualArrival(points, interactions, shifted, amplitude, delay, signal.phaseRadians()));
        if (!Double.isFinite(amplitude) || !scene.reflection() || scene.capture() == null || surfaces == null || scene.maxPaths() <= 1 || signal.amplitude() == 0.0) return arrivals;
        java.util.function.DoublePredicate matches = hz -> unfiltered || FrequencySpectralReception.powerFraction(signal, signal.frequencyHz() * (hz / carrier.frequencyHz()), center, bandwidth, skirt) > 0.0;
        if (diffraction) {
            boolean complete = geometry ? scene.capture().forEachVisualDiffractionComponent(tx, rx, carrier, scene.maxPaths(), scene.refraction(), matches, (path, kinds, hz, received, pathDelay, offset) -> arrivals.add(new VisualArrival(path, kinds, hz, received, pathDelay, offset))) : scene.capture().forEachReceptionDiffractionComponent(tx, rx, carrier, scene.maxPaths(), scene.refraction(), matches, (hz, received, pathDelay, offset) -> arrivals.add(new VisualArrival(List.of(), 0, hz, received, pathDelay, offset)));
            if (complete) return arrivals;
        }
        if (scene.refraction()) {
            boolean complete = geometry ? scene.capture().forEachJointVisualPath(surfaces, tx, rx, carrier, scene.maxPaths(), matches, result -> arrivals.add(new VisualArrival(visualPoints(result, true), visualInteractions(result), moving ? result.receivedFrequencyHz() : carrier.frequencyHz(), result.amplitude(signal.amplitude()), result.delaySeconds(), result.phaseOffset(signal.phaseRadians())))) : scene.capture().forEachJointSpectralComponent(surfaces, tx, rx, carrier, scene.maxPaths(), matches, (hz, received, pathDelay, offset) -> arrivals.add(new VisualArrival(List.of(), 0, hz, received, pathDelay, offset)));
            if (complete) return arrivals;
        }
        if (geometry) {
            scene.capture().forEachSpectralReflection(surfaces, tx, rx, carrier, scene.maxPaths(), matches, (bounces, hz, received, pathDelay, offset) -> arrivals.add(new VisualArrival(bounces.stream().map(bounce -> new Vec3(bounce.point().x(), bounce.point().y(), bounce.point().z())).toList(), VisualPath.REFLECTION, hz, received, pathDelay, offset)));
        } else {
            scene.capture().forEachSpectralComponent(surfaces, tx, rx, carrier, scene.maxPaths(), matches, (hz, received, pathDelay, offset) -> arrivals.add(new VisualArrival(List.of(), 0, hz, received, pathDelay, offset)));
        }
        return arrivals;
    }

    private VisualReception evaluateVisualScene(VisualScene scene, FrequencySignal signal, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, double searchRange, double center, double bandwidth, double skirt, boolean unfiltered, boolean geometry, BooleanSupplier obsolete) {
        Vec3 from = new Vec3(tx.x(), tx.y(), tx.z()), to = new Vec3(rx.x(), rx.y(), rx.z());
        var unavailable = new VisualReception(from, to, 0.0, Double.NaN, false, List.of());
        if (scene == null || obsolete.getAsBoolean()) return unavailable;
        FrequencyMaterialRules.useCapturedFrequencyProfiles(scene.profiles());
        try {
            var surfaces = scene.capture() == null ? null : scene.capture().preparedSurfaces();
            if (scene.reflection() && scene.maxPaths() > 1 && surfaces == null) return unavailable;
            var paths = new ArrayList<VisualPath>();
            boolean diffraction = scene.reflection() && scene.capture() != null && surfaces != null && scene.maxPaths() > 1 && (signal.bandwidthHz() == 0.0 ? scene.capture().diffractionEnabled() : scene.capture().mayHaveMovingDiffraction(from, to, tx, signal.frequencyHz()));
            double combined, directGain;
            if (signal.bandwidthHz() == 0.0) {
                var arrivals = visualArrivals(scene, signal, signal, from, to, tx, rx, searchRange, center, bandwidth, skirt, unfiltered, geometry, diffraction, surfaces);
                var accumulator = new WaveMultipathMath.Accumulator();
                directGain = unfiltered ? 1.0 : FrequencySpectralReception.powerFraction(signal, arrivals.getFirst().frequency(), center, bandwidth, skirt);
                for (var arrival : arrivals) {
                    if (!Double.isFinite(arrival.amplitude()) || !Double.isFinite(arrival.frequency()) || !Double.isFinite(arrival.delay())) return unavailable;
                    double gain = unfiltered ? 1.0 : FrequencySpectralReception.powerFraction(signal, arrival.frequency(), center, bandwidth, skirt);
                    double filtered = arrival.amplitude() * Math.sqrt(gain);
                    accumulator.add(filtered, signal.frequencyHz(), arrival.delay(), arrival.offset());
                    if (geometry && filtered > 0.0) paths.add(visualPath(scene, signal, arrival, filtered));
                }
                combined = accumulator.amplitude();
            } else {
                boolean profiles = scene.snapshot() != null && scene.snapshot().materialsEnabled() && FrequencyMaterialRules.hasFrequencyProfiles();
                double[] breakpoints = profiles ? FrequencyMaterialRules.frequencyBandBreakpoints(signal.lowFrequencyHz(), signal.highFrequencyHz()) : null;
                var carrierPaths = new ArrayList<VisualArrival>(8);
                FrequencyBroadbandReception.MovingPathSampler sampler = (hz, sampled) -> {
                    if (obsolete.getAsBoolean()) {
                        sampled.add(Double.NaN, 0.0, 0.0, 0.0);
                        return;
                    }

                    try (var band = profiles && hz == signal.frequencyHz() ? FrequencyMaterialRules.beginMovingBand(signal.lowFrequencyHz(), signal.highFrequencyHz()) : null) {
                        var carrier = new FrequencySignal(hz, signal.amplitude(), signal.phaseRadians(), signal.propagationSpeed());
                        boolean showGeometry = geometry && hz == signal.frequencyHz() && carrierPaths.isEmpty();
                        var arrivals = visualArrivals(scene, signal, carrier, from, to, tx, rx, searchRange, center, bandwidth, skirt, unfiltered, showGeometry, diffraction, surfaces);
                        if (showGeometry) carrierPaths.addAll(arrivals);
                        for (var arrival : arrivals) sampled.add(arrival.frequency(), arrival.amplitude(), arrival.delay(), arrival.offset());
                        if (band != null) sampled.materialBreakpoints(band.breakpoints());
                    }
                };
                var result = diffraction ? FrequencyBroadbandReception.evaluateMovingVariable(signal, center, bandwidth, skirt, breakpoints, sampler, unfiltered) : FrequencyBroadbandReception.evaluateMoving(signal, center, bandwidth, skirt, breakpoints, sampler, unfiltered, null);
                combined = result.amplitude();
                if (!Double.isFinite(combined)) return unavailable;
                directGain = unfiltered ? 1.0 : result.center().count() == 0 ? 0.0 : FrequencySpectralReception.powerFraction(signal, result.center().frequency(0), center, bandwidth, skirt);
                for (var arrival : carrierPaths) {
                    double gain = unfiltered ? 1.0 : FrequencySpectralReception.powerFraction(signal, arrival.frequency(), center, bandwidth, skirt);
                    double filtered = arrival.amplitude() * Math.sqrt(gain);
                    if (filtered > 0.0) paths.add(visualPath(scene, signal, arrival, filtered));
                }
            }

            return new VisualReception(from, to, directGain, combined, Double.isFinite(combined), paths);
        } finally {
            FrequencyMaterialRules.clearCapturedFrequencyProfiles();
        }
    }

    private static VisualPath visualPath(VisualScene scene, FrequencySignal signal, VisualArrival arrival, double amplitude) {
        double phase = FrequencyMath.phaseAtTime(signal.frequencyHz(), 0.0, arrival.offset(), arrival.delay());
        phase = FrequencyMath.phaseAtTick(signal.frequencyHz(), scene.tick(), phase);
        return new VisualPath(arrival.points(), amplitude, arrival.frequency(), arrival.delay(), phase, arrival.interactions());
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public boolean scheduleVisualReception(FrequencySignal signal, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, double center, double bandwidth, double skirt, double searchRange, BooleanSupplier obsolete, java.util.function.Consumer<VisualReception> callback) {
        return scheduleVisualScene(signal, tx, rx, center, bandwidth, skirt, searchRange, false, true, obsolete, callback);
    }

    private boolean scheduleVisualScene(FrequencySignal signal, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, double center, double bandwidth, double skirt, double searchRange, boolean unfiltered, boolean geometry, BooleanSupplier obsolete, java.util.function.Consumer<VisualReception> callback) {
        checkRunning();
        Vec3 from = new Vec3(tx.x(), tx.y(), tx.z()), to = new Vec3(rx.x(), rx.y(), rx.z());
        VisualScene scene = captureVisualScene(from, to, searchRange, FrequencySpectralReception.moving(tx) || FrequencySpectralReception.moving(rx));
        var server = level.getServer();
        Runnable task = () -> {
            VisualReception result = new VisualReception(from, to, 0.0, Double.NaN, false, List.of());
            try {
                if (!obsolete.getAsBoolean()) result = evaluateVisualScene(scene, signal, tx, rx, searchRange, center, bandwidth, skirt, unfiltered, geometry, obsolete);
            } catch (RuntimeException ignored) {
            } finally {
                VisualReception received = result;
                if (server.isSameThread()) completeVisualScene(scene, received, tx, rx, searchRange, obsolete, callback);
                else server.execute(() -> completeVisualScene(scene, received, tx, rx, searchRange, obsolete, callback));
            }
        };
        if (FrequencyMaterialConfig.workerThreads() == 0) {
            task.run();
            return true;
        }
        return FrequencyApi.workers(server).execute(task);
    }

    private void completeVisualScene(VisualScene scene, VisualReception result, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, double searchRange, BooleanSupplier obsolete, java.util.function.Consumer<VisualReception> callback) {
        if (result.completeWithinSearch()) {
            boolean current = false;
            try {
                current = !obsolete.getAsBoolean() && visualSceneCurrent(scene, tx, rx, searchRange);
            } catch (RuntimeException exception) {
                LOGGER.warn("Visual reception validation failed", exception);
            }
            if (!current) result = new VisualReception(result.transmitter(), result.receiver(), 0.0, Double.NaN, false, List.of());
        }
        callback.accept(result);
    }

    private boolean visualSceneCurrent(VisualScene scene, FrequencyMotionSnapshot tx, FrequencyMotionSnapshot rx, double searchRange) {
        if (stopped || scene == null) return false;
        var snapshot = scene.snapshot();
        if (snapshot == null || !snapshot.hasRegisteredStructureCapture()) {
            return structureProviders == null || !structureProviders.hasStructures() || snapshot == null && !FrequencyMaterialAttenuation.enabled() && !FrequencyMaterialConfig.reflectionEnabled() && !refractionRequested();
        }

        if (scene.profiles() != FrequencyMaterialRules.captureFrequencyProfiles() || scene.reflection() != FrequencyMaterialConfig.reflectionEnabled() || scene.refraction() != refractionRequested() || scene.maxPaths() != FrequencyMaterialConfig.maxPropagationPaths()) return false;
        if (!snapshot.capturedStateStillCurrent()) return false;
        var capture = scene.capture();
        if (capture != null && !capture.current(visualReflectionGeometry)) return false;
        boolean movingEndpoints = FrequencySpectralReception.moving(tx) || FrequencySpectralReception.moving(rx);
        if ((movingEndpoints || snapshot.hasCapturedShips() || capture != null && capture.hasCapturedShips()) && !FrequencyReceptionFreshness.shipSampleWithinAge(scene.tick(), FrequencySimulationTime.ticks(level))) {
            if (movingEndpoints) return false;
            var to = new Vec3(rx.x(), rx.y(), rx.z());
            var ships = scene.reflection() || scene.refraction() ? pathAttenuation.waveReceiverCandidates(to, searchRange) : pathAttenuation.receiverCandidates(to, searchRange);
            if (!snapshot.stationaryShipDependenciesCurrent(ships) || capture != null && !capture.stationaryDependenciesCurrent(level)) return false;
        }
        return true;
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public boolean scheduleVisualRangeSample(FrequencySignal signal, FrequencyMotionSnapshot transmitter, Vec3 to, double searchRange, BooleanSupplier obsolete, DoubleConsumer callback) {
        return scheduleVisualScene(signal, transmitter, FrequencySpectralReception.at(to, null), signal.frequencyHz(), signal.bandwidthHz(), 0.0, searchRange, true, false, obsolete, result -> callback.accept(result.combinedAmplitude()));
    }

    FrequencyDopplerReception dopplerReception(FrequencyEmitter emitter, FrequencyReceiver receiver) {
        checkRunning();
        Objects.requireNonNull(emitter);
        Objects.requireNonNull(receiver);
        activeQueries++;
        boolean chunkBatchStarted = false;
        try {
            FrequencySignal signal = Objects.requireNonNull(emitter.signal());
            if (signal.bandwidthHz() != 0.0) throw new IllegalArgumentException("Doppler arrivals require a narrowband signal");
            long tick = FrequencySimulationTime.ticks(level);
            FrequencyMotionSnapshot tx = Objects.requireNonNull(emitter.motionSnapshot(level));
            FrequencyMotionSnapshot rx = Objects.requireNonNull(receiver.motionSnapshot(level));
            Vec3 from = new Vec3(tx.x(), tx.y(), tx.z()), to = new Vec3(rx.x(), rx.y(), rx.z());
            double distance = from.distanceTo(to);
            double delay = FrequencyPropagation.travelTimeSeconds(distance, signal.propagationSpeed());
            double sourceAmplitude = emitter.isEmitting() ? signal.amplitude() : 0.0;
            boolean reflection = FrequencyMaterialConfig.reflectionEnabled();
            int maxPaths = reflection ? FrequencyMaterialConfig.maxPropagationPaths() : 1;
            if (sourceAmplitude == 0.0) return WaveReceptionReflection.directDoppler(tick, tx, rx, signal, 0.0, delay, true);
            double amplitude = FrequencyPropagation.amplitudeAtDistance(sourceAmplitude, distance);
            boolean materials = FrequencyMaterialAttenuation.enabled();
            var providers = reflection || materials ? activeStructureProviders() : null;
            FrequencySableReceptionSnapshot direct = null;
            List<? extends SubLevelAccess> ships = List.of();
            if (reflection || materials) {
                pathAttenuation.beginReceptionChunkBatch();
                chunkBatchStarted = true;
                ships = reflection ? pathAttenuation.waveReceiverCandidates(to, distance) : pathAttenuation.receiverCandidates(to, distance);
                if (providers != null) direct = providers.captureInput(new FrequencySableReceptionSnapshot.BatchInput(to, List.of(from), ships));
                double factor = direct != null ? direct.factor(0, signal.frequencyHz(), reflection, receptionWave, distance) : reflection
                        ? pathAttenuation.factorForDirectWaveReception(from, to, ships, signal.frequencyHz(), receptionWave)
                        : FrequencyMaterialRules.hasFrequencyProfiles()
                            ? receptionWave.evaluate(from, to, ships, signal.frequencyHz(), false)
                            : pathAttenuation.factorForReception(from, to, ships);
                amplitude *= factor;
            }
            if (!Double.isFinite(amplitude) || amplitude < 0.0) throw new IllegalStateException("Direct reception unavailable");
            if (maxPaths <= 1) return WaveReceptionReflection.directDoppler(tick, tx, rx, signal, amplitude, delay, true);
            var input = new FrequencySableReceptionSnapshot.BatchInput(to, List.of(from), ships);
            var bounds = WaveReceptionReflection.bounds(level, List.of(input));
            if (bounds != null) {
                WaveReceptionReflection.Capture capture = null;
                try {
                    capture = receptionProviders().captureGeometry(reflectionGeometry, bounds, reflectionResolver, true, direct);
                } catch (IllegalArgumentException | IllegalStateException exception) {
                    capture = null;
                }
                if (capture != null && capture.preparedSurfaces() != null) {
                    return capture.evaluateDoppler(tx, rx, signal, sourceAmplitude, amplitude, delay, maxPaths);
                }
            }

            return WaveReceptionReflection.directDoppler(tick, tx, rx, signal, amplitude, delay, false);
        } finally {
            try {
                if (chunkBatchStarted) pathAttenuation.endReceptionChunkBatch();
            } finally {
                activeQueries--;
            }
        }
    }

    private static double receivedPhase(FrequencySignal signal, double amplitude, double delay) {
        if (!Double.isFinite(amplitude) || !Double.isFinite(delay) || delay < 0.0) return Double.NaN;
        return FrequencyMath.phaseAtTime(signal.frequencyHz(), 0.0, signal.phaseRadians(), delay);
    }

    private void deliverSyncArrivals(MaterialCandidates candidates, Vec3 receiver, FrequencyReceptionConsumer consumer) {
        if (candidates.arrivals.isEmpty()) return;
        FrequencySableReceptionSnapshot refracted = null;
        if (candidates.refraction && refractionRequested()) {
            try {
                refracted = receptionProviders().captureInput(new FrequencySableReceptionSnapshot.BatchInput(receiver, candidates.arrivals.stream().map(SyncArrival::position).toList(), candidates.ships));
            } catch (IllegalArgumentException | IllegalStateException exception) {
                refracted = null;
            }
        }

        WaveReceptionReflection.Capture sharedEntry = null;
        ReflectionSplit split = null;
        WavePathSolver.PreparedSurfaces sharedSurfaces = null;
        int maxPaths = FrequencyMaterialConfig.maxPropagationPaths();
        boolean shipRefraction = candidates.refraction && !candidates.ships.isEmpty();
        String rawCapture = "not requested";
        if (candidates.reflectedArrivals || shipRefraction) {
            if (!candidates.resolved) {
                candidates.ships = pathAttenuation.waveReceiverCandidates(receiver, candidates.rangeMeters);
                candidates.resolved = true;
            }

            var input = new FrequencySableReceptionSnapshot.BatchInput(receiver, candidates.arrivals.stream().filter(a -> a.sourceAmplitude() > 0.0).map(SyncArrival::position).toList(), candidates.ships);
            var bounds = WaveReceptionReflection.bounds(level, List.of(input));
            boolean captureMotion = shipRefraction || candidates.reflectedArrivals && FrequencyMaterialConfig.diffractionEnabled() && !candidates.ships.isEmpty();
            if (bounds != null) {
                try {
                    sharedEntry = receptionProviders().captureGeometry(reflectionGeometry, bounds, reflectionResolver, captureMotion, refracted);
                    if (sharedEntry != null && candidates.reflectedArrivals) sharedSurfaces = sharedEntry.preparedSurfaces();
                } catch (IllegalArgumentException | IllegalStateException exception) {
                    sharedEntry = null;
                    sharedSurfaces = null;
                }
            }
            if (rawSync != null) rawCapture = rawCaptureInfo(true, bounds, sharedEntry, input.emitters().size());
            if (sharedEntry == null && input.emitters().size() > 1) {
                var direct = refracted;
                split = splitReflectionGeometry(WaveReceptionReflection.coverageSession(level), input, new HashMap<>(), region -> receptionProviders().captureGeometry(reflectionGeometry, region, reflectionResolver, captureMotion, direct), rawSync != null);
            }
        }

        int count = candidates.arrivals.size();
        double[] amplitudes = new double[count];
        double[] phases = new double[count];
        double[] delays = candidates.refraction ? new double[count] : null;
        for (int i = 0; i < count; i++) {
            SyncArrival arrival = candidates.arrivals.get(i);
            var region = split == null ? null : split.sources().get(arrival.position());
            var entry = region == null ? sharedEntry : region.capture();
            var surfaces = region == null ? sharedSurfaces : region.surfaces(candidates.reflectedArrivals, maxPaths);
            var raw = rawSync == null ? null : beginRawSync(arrival.signal(), candidates.receiver.tunedFrequencyHz(), receiverBandwidth(candidates.receiver), receiverSkirt(candidates.receiver));
            if (raw != null) raw.capture(rawSurfaceInfo(region == null ? rawCapture : region.raw(), entry, surfaces, candidates.reflectedArrivals));
            try {
                if (arrival.signal().bandwidthHz() > 0.0 && arrival.signal().amplitude() > 0.0 && (entry != null ? entry.supportsStationaryRefraction() : candidates.ships == null || candidates.ships.isEmpty())) {
                    var result = evaluateBroadband(arrival.signal(), arrival.position(), receiver, arrival.distanceSquared(), candidates.rangeMeters, candidates.receiver.tunedFrequencyHz(), receiverBandwidth(candidates.receiver), receiverSkirt(candidates.receiver), FrequencyMaterialConfig.reflectionEnabled(), candidates.refraction, entry, surfaces, maxPaths, refracted, i, candidates);
                    amplitudes[i] = result.amplitude();
                    phases[i] = result.phase();
                    if (delays != null) delays[i] = result.delay();
                    continue;
                }
                double amplitude = arrival.amplitude();
                double delay = arrival.delay();
                var directGeometry = raw == null ? null : RawWaveTrace.straight();
                if (candidates.refraction && amplitude != 0.0) {
                    var shipResult = shipRefraction && entry != null ? entry.evaluateStationaryRefraction(arrival.position(), receiver, arrival.signal(), candidates.rangeMeters, FrequencyMaterialConfig.reflectionEnabled()) : null;
                    if (shipResult != null) {
                        amplitude = shipResult.amplitude(arrival.sourceAmplitude());
                        delay = shipResult.delaySeconds();
                        if (raw != null) directGeometry = RawWaveTrace.geometry(shipResult.crossingCount(), shipResult::x, shipResult::y, shipResult::z, shipResult::reflection);
                    } else if (!shipRefraction && refracted != null) {
                        var result = REFRACTED_RESULT.get();
                        if (refracted.evaluateRefractedWorld(i, candidates.rangeMeters, arrival.signal().frequencyHz(), arrival.signal().propagationSpeed(), FrequencyMaterialConfig.reflectionEnabled(), receptionWave, result)) {
                            amplitude = FrequencyPropagation.amplitudeAtDistance(arrival.sourceAmplitude(), result.distance()) * result.amplitudeFactor();
                            delay = result.delaySeconds();
                            if (raw != null) directGeometry = RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, index -> false);
                        } else {
                            amplitude *= directMaterialFactor(arrival.position(), receiver, arrival.signal(), candidates);
                        }
                    } else {
                        amplitude *= directMaterialFactor(arrival.position(), receiver, arrival.signal(), candidates);
                    }
                }

                if (raw != null) { raw.add(directGeometry, arrival.signal().frequencyHz(), amplitude, delay, arrival.signal().phaseRadians(), true); raw.sourceFiltered(); if (arrival.signal().bandwidthHz() == 0.0) raw.enginePaths(amplitude > 0.0 ? 1 : 0); }
                double phase = receivedPhase(arrival.signal(), amplitude, delay);
                if (surfaces != null && (surfaces.surfaceCount() != 0 || entry.diffractionEnabled()) && arrival.sourceAmplitude() > 0.0 && arrival.signal().bandwidthHz() == 0.0 && Double.isFinite(amplitude)) {
                    var result = entry.evaluateReception(surfaces, arrival.position(), receiver, arrival.signal(), arrival.sourceAmplitude(), amplitude, delay, maxPaths, candidates.refraction);
                    if (raw != null) raw.enginePaths(result.paths());
                    if (result.paths() > (amplitude > 0.0 ? 1 : 0)) {
                        amplitude = result.amplitude();
                        phase = result.phaseRadians();
                    }
                }

                amplitudes[i] = amplitude;
                phases[i] = phase;
                if (delays != null) delays[i] = delay;
            } finally {
                finishRawSync(raw, arrival.emitter(), arrival.position(), receiver);
            }
        }

        for (int i = 0; i < count; i++) {
            SyncArrival arrival = candidates.arrivals.get(i);
            consumer.accept(arrival.emitter(), arrival.signal(), arrival.distanceSquared(), amplitudes[i], delays == null ? arrival.delay() : delays[i], phases[i]);
        }
    }

    public double sampleResonanceInRange(FrequencyReceiver receiver, double rangeMeters, double timeSeconds, double naturalFrequencyHz, double dampingRatio) {
        if (!Double.isFinite(timeSeconds))
            throw new IllegalArgumentException("Invalid simulation time");

        if (!Double.isFinite(naturalFrequencyHz) || naturalFrequencyHz <= 0.0)
            throw new IllegalArgumentException("Invalid natural frequency");

        if (!Double.isFinite(dampingRatio) || dampingRatio <= 0.0)
            throw new IllegalArgumentException("Invalid damping ratio");

        final double[] sum = {0.0};

        forEachWaveInRange(receiver, rangeMeters, (emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase, wave) -> {
            sum[0] += wave != null ? wave.resonance(timeSeconds, naturalFrequencyHz, dampingRatio) : Double.isFinite(receivedPhase) ? FrequencyResonance.sampleReceived(signal.frequencyHz(), amplitude, receivedPhase, timeSeconds, 0.0, naturalFrequencyHz, dampingRatio) : Double.NaN;
        });

        return sum[0];
    }

    public double sampleResonanceNow(FrequencyReceiver receiver, double rangeMeters, double naturalFrequencyHz, double dampingRatio) {
        checkRunning();

        if (!Double.isFinite(naturalFrequencyHz) || naturalFrequencyHz <= 0.0) {
            throw new IllegalArgumentException("Invalid natural frequency");
        }

        if (!Double.isFinite(dampingRatio) || dampingRatio <= 0.0) {
            throw new IllegalArgumentException("Invalid damping ratio");
        }

        long tick = FrequencySimulationTime.ticks(level);
        final double[] sum = {0.0};

        forEachWaveInRange(receiver, rangeMeters, (emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase, wave) -> {
            sum[0] += wave != null ? wave.resonanceAtTick(tick, naturalFrequencyHz, dampingRatio) : Double.isFinite(receivedPhase) ? FrequencyResonance.sampleReceivedAtTick(signal.frequencyHz(), amplitude, receivedPhase, tick, 0.0, naturalFrequencyHz, dampingRatio) : Double.NaN;
        });

        return sum[0];
    }

    public double sampleInterferenceInRange(FrequencyReceiver receiver, double rangeMeters, double timeSeconds) {
        if (!Double.isFinite(timeSeconds)) throw new IllegalArgumentException("Invalid simulation time");
        final double[] sum = {0.0};

        forEachWaveInRange(receiver, rangeMeters, (emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase, wave) -> {
            sum[0] += wave != null ? wave.sample(timeSeconds) : Double.isFinite(receivedPhase) ? FrequencyPropagation.sampleReceived(signal.frequencyHz(), amplitude, receivedPhase, timeSeconds, 0.0) : Double.NaN;
        });

        return sum[0];
    }

    public double sampleInterferenceWindowMeanSquareInRange(FrequencyReceiver receiver, double rangeMeters, long endTick, double windowSeconds) {
        if (endTick < 0L) {
            throw new IllegalArgumentException("Invalid end tick");
        }

        if (!Double.isFinite(windowSeconds) || windowSeconds <= 0.0) {
            throw new IllegalArgumentException("Observation window must be finite and positive");
        }

        checkRunning();
        InterferenceAccumulator accumulator = interferenceWorkspaces.pollFirst();
        if (accumulator == null) {
            accumulator = new InterferenceAccumulator(endTick, windowSeconds);
        } else {
            accumulator.reset(endTick, windowSeconds);
        }

        final InterferenceAccumulator workspace = accumulator;
        try {
            forEachWaveInRange(receiver, rangeMeters, (emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase, wave) -> workspace.addWave(signal, amplitude, receivedPhase, wave));
            return workspace.meanSquareWindow(windowSeconds);
        } finally {
            if (!stopped && interferenceWorkspaces.size() < MAX_POOLED_INTERFERENCE && workspace.additionalCount + 1 <= MAX_POOLED_CARRIERS) {
                interferenceWorkspaces.addFirst(workspace);
            }
        }
    }

    public double sampleInterferenceWindowMeanSquareNow(FrequencyReceiver receiver, double rangeMeters, double windowSeconds) {
        checkRunning();
        return sampleInterferenceWindowMeanSquareInRange(receiver, rangeMeters, FrequencySimulationTime.ticks(level), windowSeconds);
    }

    public double sampleInterferenceMeanSquareInRange(FrequencyReceiver receiver, double rangeMeters) {
        InterferenceAccumulator accumulator = new InterferenceAccumulator();
        forEachWaveInRange(receiver, rangeMeters, (emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase, wave) -> accumulator.addWave(signal, amplitude, receivedPhase, wave));

        return accumulator.meanSquare();
    }

    public double sampleInterferenceRmsInRange(FrequencyReceiver receiver, double rangeMeters) {
        return Math.sqrt(sampleInterferenceMeanSquareInRange(receiver, rangeMeters));
    }

    public double sampleInterferenceNow(FrequencyReceiver receiver, double rangeMeters) {
        checkRunning();

        long tick = FrequencySimulationTime.ticks(level);
        final double[] sum = {0.0};

        forEachWaveInRange(receiver, rangeMeters, (emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase, wave) -> {
            sum[0] += wave != null ? wave.sampleAtTick(tick) : Double.isFinite(receivedPhase) ? FrequencyPropagation.sampleReceivedAtTick(signal.frequencyHz(), amplitude, receivedPhase, tick, 0.0) : Double.NaN;
        });

        return sum[0];
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public boolean isVisualEndpointRegistered(FrequencyEndpoint endpoint) {
        checkRunning();
        if (endpoint instanceof MountedFrequencyEndpoint mounted && (mounted.mountedState().owner().isRemoved() || mounted.mountedState().owner().level() != level)) return false;
        return endpoint instanceof FrequencyEmitter tx && emitters.containsKey(tx) || endpoint instanceof FrequencyReceiver rx && receivers.containsKey(rx);
    }

    @org.jetbrains.annotations.ApiStatus.Internal
    public void forEachVisualEndpoint(boolean receiver, java.util.function.Consumer<FrequencyEndpoint> consumer) {
        checkRunning();
        Iterable<? extends FrequencyEndpoint> endpoints = receiver ? receivers.keySet() : emitters.keySet();
        for (var endpoint : endpoints) if (!(endpoint instanceof MountedFrequencyEndpoint mounted) || !mounted.mountedState().owner().isRemoved() && mounted.mountedState().owner().level() == level) consumer.accept(endpoint);
    }

    public int emitterCount() {
        checkRunning();
        return emitters.size();
    }

    public int receiverCount() {
        checkRunning();
        return receivers.size();
    }

    public int subscribedReceiverCount() {
        checkRunning();
        return subscribedReceiverCount;
    }

    public int pendingReceptionBatchCount() {
        checkRunning();

        int count = receptionWaitingRequests + receptionQueue.size() + stagedReception.size() + assemblingReception.size() + syncReception.size();
        for (SharedReceptionBatch batch : activeReception) {
            count += batch.receivers.size() - batch.nextReceiver;
        }

        return count;
    }

    String receptionDebugState() {
        checkRunning();

        int computing = 0;
        int ready = 0;
        int failed = 0;

        for (SharedReceptionBatch batch : activeReception) {
            if (batch.failure != null) {
                failed++;
            } else if (batch.results != null) {
                ready++;
            } else {
                computing++;
            }
        }

        return "pending=" + pendingReceptionBatchCount() + " queued=" + receptionQueue.size() + " staged=" + stagedReception.size() + " assembling=" + assemblingReception.size() + " synchronous=" + syncReception.size() + " waitingRequests=" + receptionWaitingRequests + " computingBatches=" + computing + " readyBatches=" + ready + " failedBatches=" + failed + " frameOutstanding=" + (receptionFrameQueue == null ? 0 : receptionFrameQueue.pendingCount()) + " submittedBatches=" + submittedReceptionBatches + " workers=" + FrequencyMaterialConfig.workerThreads() + " exhaustedReflectionRequests=" + receptionExhaustedReflectionRequests + " lastDecision=" + lastReceptionDecision;
    }

    int submittedReceptionBatchCount() {
        checkRunning();
        return submittedReceptionBatches;
    }

    private int runningReceptionBatchCount() {
        int running = 0;

        for (SharedReceptionBatch batch : activeReception) {
            if (batch.results == null) {
                running++;
            }
        }

        return running;
    }

    int inFlightReceptionBatchCount() {
        checkRunning();
        return runningReceptionBatchCount();
    }

    int peakInFlightReceptionBatchCount() {
        checkRunning();
        return peakInFlightReceptionBatches;
    }

    private PreparedReception prepareReception(ReceptionRequest request, EmitterCaptureFrame frame) {
        long started = System.nanoTime();

        try {
            FrequencyReceiver receiver = request.receiver();
            if (receivers.get(receiver) != request.registration()) {
                return null;
            }

            double frequency = receiver.tunedFrequencyHz();
            double tolerance = receiver.toleranceHz();

            if (!Double.isFinite(frequency) || frequency <= 0.0 || !Double.isFinite(tolerance) || tolerance < 0.0) {
                return null;
            }

            Vec3 position = FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position()));
            double bandwidth = receiverBandwidth(receiver);
            double skirt = receiverSkirt(receiver);
            double low = receiverLow(frequency, bandwidth, skirt);
            double high = receiverHigh(frequency, bandwidth, skirt);
            MotionPlan motion = motionPlan(receiver, position, request.range());
            List<ParallelCandidate> shared = null;
            if (frame != null) {
                activeQueries++;
                try {
                    shared = motion == null ? frame.denseCandidates(position, low, high, request.range())
                            : frame.denseMotionCandidates(position, request.range(), motion);
                } finally {
                    activeQueries--;
                }
            }
            List<ParallelCandidate> candidates;
            if (motion != null && shared == null) {
                activeQueries++;
                try {
                    candidates = motionCandidates(receiver, position, request.range(), frequency, bandwidth, skirt, motion);
                    if (frame != null) frame.retainMotionCandidates(position, request.range(), motion, candidates);
                } finally {
                    activeQueries--;
                }
            } else {
                candidates = shared != null ? shared : new ArrayList<>();
            }

            boolean usedFrame = motion != null || shared != null;

            if (!usedFrame && frame != null && emitters.size() >= 512 && fixedEmitterPositions.size() == emitters.size()) {
                NavigableMap<Double, FrequencyBucket> matching = byFrequency.subMap(low, true, high, true);

                int fixedCandidates = 0;
                for (FrequencyBucket bucket : matching.values()) {
                    fixedCandidates += bucket.size;
                }

                if (!fixedEmitterSpatialIndex.favorsIndex(position.x, position.y, position.z, request.range(), fixedCandidates)) {
                    usedFrame = true;
                    double rangeSquared = request.range() * request.range();

                    activeQueries++;

                    try {
                        for (FrequencyBucket bucket : matching.values()) {
                            for (FrameEmitter state : frame.states(bucket)) {
                                if (state == null || broadband(state.emitter()) || receivedPowerFraction(state.signal(), frequency, bandwidth, skirt) <= 0.0) {
                                    continue;
                                }

                                double distanceSquared = state.position().distanceToSqr(position);
                                if (!(distanceSquared <= rangeSquared)) {
                                    continue;
                                }

                                candidates.add(new ParallelCandidate(state.emitter(), state.signal(), state.position(), distanceSquared));
                            }
                        }
                        if (broadbandEmitters.size() != 0) {
                            broadbandEmitters.forEachOverlapping(low, high, emitter -> {
                                FrameEmitter state = frame.state(emitter);
                                if (state == null || receivedPowerFraction(state.signal(), frequency, bandwidth, skirt) <= 0.0) return;
                                double distanceSquared = state.position().distanceToSqr(position);
                                if (distanceSquared <= rangeSquared) candidates.add(new ParallelCandidate(state.emitter(), state.signal(), state.position(), distanceSquared));
                            });
                        }
                    } finally {
                        activeQueries--;
                    }
                }
            }

            if (!usedFrame) {
                forEachMatchingInRange(receiver, request.range(), (emitter, signal, distanceSquared) -> {
                    Vec3 emitterPosition = fixedEmitterPositions.get(emitter);
                    if (emitterPosition == null) {
                        emitterPosition = FrequencySpace.worldPosition(level, Objects.requireNonNull(emitter.position()));
                    }

                    candidates.add(new ParallelCandidate(emitter, signal, emitterPosition, distanceSquared));
                });
            }

            if (motion != null && shared == null && candidates.stream().noneMatch(candidate -> candidate.motion() != null)) motion = null;
            boolean reflection = FrequencyMaterialConfig.reflectionEnabled();
            List<? extends SubLevelAccess> ships = reflection || refractionRequested() ? pathAttenuation.waveReceiverCandidates(position, request.range()) : pathAttenuation.receiverCandidates(position, request.range());

            if (shared != null) {
                receptionSharedFrameReceivers++;
                receptionSharedFramePaths += shared.size();
            }

            FrequencyEngineDiagnostics.ProbeTracking tracking = receptionProbeTracking;
            if (tracking != null) tracking.prepared(request.receiver());
            return new PreparedReception(request, position, frequency, tolerance, bandwidth, skirt, reflection, shared != null ? shared : List.copyOf(candidates), ships == null ? List.of() : List.copyOf(ships), emitterSetRevision, level.getGameTime(), started, FrequencyReceptionRequirements.capture(receiver, bandwidth, skirt), motion);
        } finally {
            receptionPrepareNanos += System.nanoTime() - started;
        }
    }

    private void expandFixedEmitterBounds(Vec3 position) {
        double[] bounds = fixedEmitterBounds;

        bounds[0] = Math.min(bounds[0], position.x);
        bounds[1] = Math.min(bounds[1], position.y);
        bounds[2] = Math.min(bounds[2], position.z);

        bounds[3] = Math.max(bounds[3], position.x);
        bounds[4] = Math.max(bounds[4], position.y);
        bounds[5] = Math.max(bounds[5], position.z);
    }

    private Vec3[] denseFixedEmitterBounds(List<PreparedReception> selected) {
        int count = emitters.size();
        if (selected.isEmpty() || count <= 32) {
            return null;
        }

        if (fixedEmitterPositions.size() != count) {
            receptionDenseBlockedLiveBatches++;
            return null;
        }

        long revision = emitterSetRevision;
        for (PreparedReception prepared : selected) {
            if (prepared.emitterSetRevision() != revision) {
                receptionDenseBlockedRevisionBatches++;
                return null;
            }

            if (prepared.candidates().size() != count) {
                receptionDenseBlockedPartialBatches++;
                return null;
            }
        }

        receptionDenseEligibleBatches++;
        if (fixedEmitterBoundsDirty) {
            Arrays.fill(fixedEmitterBounds, 0, 3, Double.POSITIVE_INFINITY);
            Arrays.fill(fixedEmitterBounds, 3, 6, Double.NEGATIVE_INFINITY);

            for (Vec3 position : fixedEmitterPositions.values()) {
                expandFixedEmitterBounds(position);
            }

            fixedEmitterBoundsDirty = false;
        }

        return new Vec3[]{
                new Vec3(fixedEmitterBounds[0], fixedEmitterBounds[1], fixedEmitterBounds[2]),
                new Vec3(fixedEmitterBounds[3], fixedEmitterBounds[4], fixedEmitterBounds[5])
        };
    }

    private void scheduleReceptionCompletion() {
        scheduleReceptionWakeup(false);
    }

    private void scheduleReceptionWakeup(boolean submission) {
        if (receptionWakeupsBlocked && (!submission || receptionBudgetTick == level.getGameTime())) {
            if (!submission) receptionBlockedCompletionSignals.increment();
            return;
        }
        if (!receptionCompletionQueued.compareAndSet(false, true)) {
            receptionCoalescedWakeups.increment();
            return;
        }

        try {
            var server = level.getServer();
            long enqueued = System.nanoTime();
            Runnable wakeup = () -> {
                receptionCompletionQueued.set(false);
                if (!stopped) {
                    receptionWakeupQueueNanos += System.nanoTime() - enqueued;
                    receptionWakeupRuns++;
                    if (submission) receptionSubmissionWakeups++;
                    else receptionCompletionWakeups++;
                    if (hasReceptionWork()) processCompletedReceptionBatches();
                }
            };
            if (submission) server.tell(new TickTask(server.getTickCount(), wakeup));
            else server.execute(wakeup);
        } catch (RuntimeException exception) {
            receptionCompletionQueued.set(false);
            LOGGER.warn("Unable to schedule reception processing", exception);
        }
    }

    private FrequencyReceptionFrameQueue receptionFrames() {
        if (receptionFrameQueue == null) {
            receptionFrameQueue = new FrequencyReceptionFrameQueue(task -> FrequencyApi.workers(level.getServer()).execute(task), exception -> LOGGER.error("Reception frame failed", exception), this::scheduleReceptionCompletion, Math.max(1, FrequencyMaterialConfig.workerThreads()), MAX_QUEUED_RECEPTION);
        }

        return receptionFrameQueue;
    }

    private static List<Vec3> reflectionPositions(PreparedReception prepared, List<Vec3> positions) {
        List<Vec3> eligible = null;
        int count = prepared.candidates().size();
        for (int path = 0; path < count; path++) {
            FrequencySignal signal = prepared.candidates() instanceof DenseCandidateList dense
                    ? dense.states[path].signal() : prepared.candidates().get(path).signal();
            if (signal.amplitude() == 0.0) {
                if (eligible == null) eligible = new ArrayList<>(positions.subList(0, path));
            } else if (eligible != null) {
                eligible.add(positions.get(path));
            }
        }
        return eligible == null ? positions : List.copyOf(eligible);
    }

    private ReceptionReflectionGeometry captureReflectionGeometry(List<PreparedReception> group, List<FrequencySableReceptionSnapshot.BatchInput> inputs, List<FrequencySableReceptionSnapshot> snapshots, int maxPaths, String[] rawCaptureInfo) {
        if (group.isEmpty()) return null;
        boolean refraction = refractionRequested();
        boolean reflections = maxPaths > 1 && group.getFirst().reflection();
        if (!reflections && !refraction) return null;
        WaveReceptionReflection.Capture[] entries = null;
        ReceptionReflectionSplit[] splitEntries = null;
        Map<WaveMaterialGeometryCache.Bounds, WaveReceptionReflection.Capture> captured = new HashMap<>();
        var densePositions = new IdentityHashMap<FrameEmitter[], List<Vec3>>();
        var coverage = WaveReceptionReflection.coverageSession(level);
        boolean diffraction = reflections && FrequencyMaterialConfig.diffractionEnabled();
        boolean captureMotion = group.stream().anyMatch(p -> p.motion() != null || (refraction || diffraction) && !p.ships().isEmpty());
        var providers = activeStructureProviders();
        try (var session = providers == null ? null : providers.captureSession(group.size(), group.size() >= 16)) {
            for (int i = 0; i < group.size(); i++) {
                PreparedReception prepared = group.get(i);
                boolean physicalRefraction = refraction && (!prepared.ships().isEmpty() || prepared.motion() != null || snapshots.get(i).hasRegisteredStructureCapture() && snapshots.get(i).hasCapturedShips());
                if (!(reflections && prepared.reflection()) && !physicalRefraction) continue;
                var input = inputs.get(i);
                List<Vec3> eligible = physicalRefraction ? input.emitters() : prepared.candidates() instanceof DenseCandidateList dense
                        ? densePositions.computeIfAbsent(dense.states, ignored -> reflectionPositions(prepared, input.emitters()))
                        : reflectionPositions(prepared, input.emitters());
                if (eligible.isEmpty()) continue;
                var reflectionInput = eligible == input.emitters() ? input : new FrequencySableReceptionSnapshot.BatchInput(input.receiver(), eligible, prepared.ships());
                var bounds = coverage.bounds(reflectionInput);
                boolean raw = rawCaptureInfo != null;
                var snapshot = snapshots.get(i);
                if (bounds != null && !captured.containsKey(bounds)) {
                    WaveReceptionReflection.Capture entry;
                    try {
                        entry = session == null ? receptionProviders().captureGeometry(reflectionGeometry, bounds, reflectionResolver, captureMotion, snapshot) : session.capture(reflectionGeometry, bounds, reflectionResolver, snapshot);
                    } catch (IllegalArgumentException | IllegalStateException exception) {
                        entry = null;
                    }
                    captured.put(bounds, entry);
                }
                var entry = bounds == null ? null : captured.get(bounds);
                if (raw) rawCaptureInfo[i] = rawCaptureInfo(true, bounds, entry, eligible.size());
                if (entry != null) {
                    if (entries == null) entries = new WaveReceptionReflection.Capture[group.size()];
                    entries[i] = entry;
                } else {
                    var split = splitReflectionGeometry(coverage, reflectionInput, captured, region -> session == null ? receptionProviders().captureGeometry(reflectionGeometry, region, reflectionResolver, captureMotion, snapshot) : session.capture(reflectionGeometry, region, reflectionResolver, snapshot), raw);
                    if (split != null) {
                        var paths = new ReflectionRegion[input.emitters().size()];
                        for (int path = 0; path < paths.length; path++) paths[path] = split.sources().get(input.emitters().get(path));
                        if (splitEntries == null) splitEntries = new ReceptionReflectionSplit[group.size()];
                        splitEntries[i] = new ReceptionReflectionSplit(paths, split.captures());
                    }
                }
            }
        }
        return entries == null && splitEntries == null ? null : new ReceptionReflectionGeometry(entries, splitEntries);
    }

    private void computeReceptionPair(SharedReceptionBatch batch, boolean reflection, ReceptionPathSamples pathSamples, ReceptionWorkerSamples workerSamples, PreparedReception prepared, FrequencySableReceptionSnapshot snapshot, WaveReceptionReflection.Capture reflectionEntry, WavePathSolver.PreparedSurfaces reflectedSurfaces, int i, int slot, ReceptionOrderDiagnostics.WorkerStages stages, boolean deferReflection, boolean observeRaw) {
        long pairStarted = stages == null && batch.motionPairNanos == null ? 0L : System.nanoTime();
        if (stages != null) stages.pairs++;
        RawWaveTrace raw = null;
        ReceptionPairDiagnostics.Timing timing = null;
        try {
            double[] values = batch.computed;
            int path = slot - batch.offsets[i];

            FrequencySignal signal;
            double distanceSquared;

            if (prepared.candidates() instanceof DenseCandidateList dense) {
                FrameEmitter source = dense.states[path];
                signal = source.signal();
                distanceSquared = source.position().distanceToSqr(prepared.position());
            } else {
                ParallelCandidate candidate = prepared.candidates().get(path);
                signal = candidate.signal();
                distanceSquared = candidate.distanceSquared();
            }

            if (batch.pairDiagnostics != null && observeRaw) {
                var candidate = prepared.candidates().get(path);
                timing = batch.pairDiagnostics.begin(prepared.capturedTick(), path, batch.taskCount, candidate.emitter(), candidate.position(), prepared.position(), signal.frequencyHz(), signal.bandwidthHz());
            }

            long preDirectStarted = timing == null ? 0L : System.nanoTime();
            ReflectionRegion region = null;
            if (reflectionEntry == null && batch.splitReflectionEntries != null) {
                var split = batch.splitReflectionEntries[i];
                if (split != null) {
                    region = split.paths()[path];
                    if (region != null) {
                        reflectionEntry = region.capture();
                        long regionStarted = timing == null ? 0L : System.nanoTime();
                        reflectedSurfaces = region.surfaces(reflection, batch.maxPropagationPaths);
                        if (timing != null) timing.record(ReceptionPairDiagnostics.Stage.REGION_SURFACES, regionStarted);
                    }
                }
            }

            if (observeRaw) {
                raw = new RawWaveTrace(signal, prepared.capturedTick(), prepared.frequency(), prepared.bandwidth(), prepared.skirt());
                String capture = region != null ? region.raw() : batch.rawCaptureInfo == null ? null : batch.rawCaptureInfo[i];
                raw.capture(rawSurfaceInfo(capture == null ? reflection && batch.maxPropagationPaths > 1 ? "capture status not recorded" : "not requested" : capture, reflectionEntry, reflectedSurfaces, reflection && batch.maxPropagationPaths > 1));
                boolean fullDirect = batch.refraction && (!snapshot.hasCapturedShips() || prepared.motion() == null && reflectionEntry == null);
                boolean missingCapture = reflectionEntry == null && (reflection && batch.maxPropagationPaths > 1 || batch.refraction && (prepared.motion() != null || snapshot.hasCapturedShips()));
                raw.dependency(new RawWaveTrace.Dependency(snapshot, path, fullDirect, reflectionEntry, reflectionGeometry, missingCapture));
            }
            double distance = Math.sqrt(distanceSquared);
            if (!reflection && FrequencyMaterialRules.hasFrequencyProfiles()) {
                FrequencyMaterialRules.activateFrequency(signal.frequencyHz());
            }

            if (timing != null) timing.record(ReceptionPairDiagnostics.Stage.PRE_DIRECT, preDirectStarted);
            long directStarted = stages == null && timing == null ? 0L : System.nanoTime();
            double delay = Double.NaN;
            double propagationDistance = distance;
            double shifted = Double.NaN;
            boolean refracted = false;
            RawWaveTrace.Geometry directGeometry = raw == null ? null : RawWaveTrace.straight();
            var tx = prepared.motion() == null ? null : prepared.candidates() instanceof DenseCandidateList dense ? dense.states[path].motion() : prepared.candidates().get(path).motion();
            if (signal.bandwidthHz() > 0.0 && signal.amplitude() > 0.0 && (reflection || batch.refraction || snapshot.materialsEnabled() && FrequencyMaterialRules.hasFrequencyProfiles()) && !FrequencySpectralReception.moving(tx) && (prepared.motion() == null || !FrequencySpectralReception.moving(prepared.motion().receiver())) && (reflectionEntry != null ? reflectionEntry.supportsStationaryRefraction() : !snapshot.hasCapturedShips() || !reflection && !batch.refraction)) {
                if (receivedPowerFraction(signal, prepared.frequency(), prepared.bandwidth(), prepared.skirt()) > 0.0) {
                    Vec3 source = prepared.candidates() instanceof DenseCandidateList dense ? dense.states[path].position() : prepared.candidates().get(path).position();
                    var result = evaluateBroadband(signal, source, prepared.position(), distanceSquared, prepared.request().range(), prepared.frequency(), prepared.bandwidth(), prepared.skirt(), reflection, batch.refraction, reflectionEntry, reflectedSurfaces, batch.maxPropagationPaths, snapshot, path, null);
                    if (!Double.isFinite(result.amplitude())) {
                        batch.invalidReceivers.set(i, 1);
                        return;
                    }
                    values[slot] = 1.0;
                    batch.amplitudes[slot] = result.amplitude();
                    batch.travelTimes[slot] = result.delay();
                    if (batch.receivedPhases != null) batch.receivedPhases[slot] = result.phase();
                    return;
                }
            }
            if (tx != null && signal.bandwidthHz() > 0.0 && signal.amplitude() > 0.0 && (reflection || batch.refraction || snapshot.materialsEnabled() && FrequencyMaterialRules.hasFrequencyProfiles())) {
                Vec3 source = prepared.candidates() instanceof DenseCandidateList dense ? dense.states[path].position() : prepared.candidates().get(path).position();
                var result = evaluateMovingBroadband(signal, source, prepared.position(), distanceSquared, prepared.request().range(), prepared.frequency(), prepared.bandwidth(), prepared.skirt(), reflection, batch.refraction, reflectionEntry, reflectedSurfaces, batch.maxPropagationPaths, snapshot, path, null, tx, prepared.motion().receiver());
                var wave = movingBroadbandWave(signal, prepared.motion().tick(), prepared.frequency(), prepared.bandwidth(), prepared.skirt(), result);
                if (!Double.isFinite(wave.amplitude())) {
                    batch.invalidReceivers.set(i, 1);
                    return;
                }
                values[slot] = 1.0;
                batch.receivedWaves[slot] = wave;
                batch.amplitudes[slot] = wave.amplitude();
                batch.travelTimes[slot] = result.delay();
                batch.receivedPhases[slot] = wave.phase();
                if (stages != null) {
                    stages.motionPairs++;
                    stages.motionNanos += System.nanoTime() - directStarted;
                    if (FrequencySpectralReception.moving(tx) || FrequencySpectralReception.moving(prepared.motion().receiver())) stages.movingEndpointPairs++;
                    if (reflectionEntry != null && reflectionEntry.hasCapturedShips()) stages.reflectionShipPairs++;
                }
                return;
            }
            if (batch.refraction && signal.amplitude() > 0.0) {
                if (!snapshot.hasCapturedShips() && tx == null && (!snapshot.hasRegisteredStructureCapture() || reflectionEntry == null || !reflectionEntry.hasCapturedShips())) {
                    var result = REFRACTED_RESULT.get();
                    if (snapshot.evaluateRefractedWorld(path, prepared.request().range(), signal.frequencyHz(), signal.propagationSpeed(), reflection, receptionWave, result)) {
                        values[slot] = result.amplitudeFactor();
                        propagationDistance = result.distance();
                        delay = result.delaySeconds();
                        refracted = true;
                        if (raw != null) directGeometry = RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, index -> false);
                    }
                } else if (reflectionEntry != null) {
                    Vec3 sourcePosition = prepared.candidates() instanceof DenseCandidateList dense ? dense.states[path].position() : prepared.candidates().get(path).position();
                    var rx = prepared.motion() == null ? null : prepared.motion().receiver();
                    MinecraftJointWavePath.Result result = null;
                    if (reflectionEntry.supportsStationaryRefraction() && !FrequencySpectralReception.moving(tx) && !FrequencySpectralReception.moving(rx)) {
                        result = reflectionEntry.evaluateStationaryRefraction(sourcePosition, prepared.position(), signal, prepared.request().range(), reflection);
                    } else if (tx != null) {
                        result = reflectionEntry.evaluateMovingRefraction(sourcePosition, prepared.position(), signal, prepared.request().range(), reflection, tx, rx);
                    }
                    if (result != null) {
                        shifted = result.receivedFrequencyHz();
                        values[slot] = result.amplitudeFactor();
                        propagationDistance = result.distance();
                        delay = result.delaySeconds();
                        refracted = true;
                        if (raw != null) directGeometry = RawWaveTrace.geometry(result.crossingCount(), result::x, result::y, result::z, result::reflection);
                    }
                }
            }

            if (!refracted) {
                if (signal.amplitude() == 0.0) {
                    values[slot] = 1.0;
                } else if (pathSamples != null && reflection && (slot & 255) == 0 && !snapshot.hasShipIntersections(path)) {
                    var sample = FrequencyMaterialAttenuation.sampleSnapshotPath(() -> snapshot.factor(path, signal.frequencyHz(), reflection, receptionWave, distance));
                    pathSamples.add(sample);
                    values[slot] = sample.factor();
                } else if (workerSamples != null && (slot & 255) == 128) {
                    var sample = snapshot.sampleFactor(path, signal.frequencyHz(), reflection, receptionWave, distance);

                    workerSamples.add(sample);
                    values[slot] = sample.factor();
                } else {
                    values[slot] = snapshot.factor(path, signal.frequencyHz(), reflection, receptionWave, distance);
                }
            }

            if (stages != null) stages.directNanos += System.nanoTime() - directStarted;
            if (timing != null) timing.record(ReceptionPairDiagnostics.Stage.DIRECT, directStarted);
            double factor = values[slot];

            if (!Double.isFinite(factor) || factor < 0.0) {
                batch.invalidReceivers.set(i, 1);
                return;
            }

            double amplitude = FrequencyPropagation.amplitudeAtDistance(signal.amplitude(), propagationDistance) * factor;
            if (!refracted) delay = FrequencyPropagation.travelTimeSeconds(distance, signal.propagationSpeed());
            if (tx != null) {
                long motionStarted = stages == null && timing == null ? 0L : System.nanoTime();
                if (Double.isNaN(shifted)) shifted = FrequencySpectralReception.shiftedFrequency(signal, tx, prepared.motion().receiver());
                if (raw != null) raw.add(directGeometry, shifted, amplitude, delay, signal.phaseRadians(), false);
                var wave = FrequencySpectralReception.evaluate(signal, prepared.motion().tick(), tx, prepared.motion().receiver(), prepared.frequency(), prepared.bandwidth(), prepared.skirt(), amplitude, delay, shifted, reflectionEntry, reflectedSurfaces, batch.maxPropagationPaths, batch.refraction);
                if (timing != null) timing.record(ReceptionPairDiagnostics.Stage.SPECTRAL, motionStarted);
                if (stages != null) {
                    boolean movingEndpoints = FrequencySpectralReception.moving(tx) || FrequencySpectralReception.moving(prepared.motion().receiver());
                    boolean capturedReflectors = reflectionEntry != null && reflectionEntry.hasCapturedShips();
                    long elapsed = System.nanoTime() - motionStarted;
                    if (movingEndpoints || capturedReflectors) {
                        stages.motionPairs++;
                        stages.motionNanos += elapsed;
                    } else {
                        stages.stationarySpectralPairs++;
                        stages.stationarySpectralNanos += elapsed;
                    }
                    if (movingEndpoints) stages.movingEndpointPairs++;
                    if (capturedReflectors) stages.reflectionShipPairs++;
                }
                batch.receivedWaves[slot] = wave;
                batch.amplitudes[slot] = wave.amplitude();
                batch.travelTimes[slot] = delay;
                batch.receivedPhases[slot] = wave.phase();
                return;
            }
            if (signal.bandwidthHz() != 0.0 || prepared.skirt() != 0.0) {
                amplitude *= Math.sqrt(receivedPowerFraction(signal, prepared.frequency(), prepared.bandwidth(), prepared.skirt()));
            }
            if (raw != null) {
                raw.add(directGeometry, signal.frequencyHz(), amplitude, delay, signal.phaseRadians(), true);
                if (signal.bandwidthHz() == 0.0) raw.enginePaths(amplitude > 0.0 ? 1 : 0);
            }
            batch.amplitudes[slot] = amplitude;
            batch.travelTimes[slot] = delay;
            if (!deferReflection && reflectedSurfaces != null && signal.amplitude() > 0.0 && signal.bandwidthHz() == 0.0) {
                Vec3 sourcePosition = prepared.candidates() instanceof DenseCandidateList dense
                        ? dense.states[path].position() : prepared.candidates().get(path).position();
                double sourceAmplitude = signal.amplitude();
                if (prepared.skirt() != 0.0) sourceAmplitude *= Math.sqrt(receivedPowerFraction(signal, prepared.frequency(), prepared.bandwidth(), prepared.skirt()));
                if (sourceAmplitude > 0.0) {
                    long reflectionStarted = stages == null ? 0L : System.nanoTime();
                    if (raw != null) raw.sourceFiltered();
                    var result = reflectionEntry.evaluateReception(reflectedSurfaces, sourcePosition, prepared.position(), signal, sourceAmplitude, amplitude, batch.travelTimes[slot], batch.maxPropagationPaths, batch.refraction && (prepared.motion() == null || !FrequencySpectralReception.moving(prepared.motion().receiver())));
                    if (stages != null) { stages.stationaryReflectionPairs++; stages.stationaryReflectionNanos += System.nanoTime() - reflectionStarted; }
                    applyReflectionResult(batch, slot, amplitude, result);
                    if (raw != null) raw.enginePaths(result.paths());
                }
            }
        } finally {
            long rawFinalizeStarted = timing == null ? 0L : System.nanoTime();
            try {
                if (raw != null) {
                    batch.rawPaths[slot] = raw.snapshot();
                    raw.close();
                }
            } finally {
                if (timing != null) {
                    if (batch.rawPaths[slot] != null) {
                        int diffractionPaths = 0;
                        for (var arrival : batch.rawPaths[slot].paths()) if ((arrival.interactions() & VisualPath.DIFFRACTION) != 0) diffractionPaths++;
                        timing.completed(diffractionPaths);
                    }
                    timing.record(ReceptionPairDiagnostics.Stage.RAW_FINALIZE, rawFinalizeStarted);
                    timing.close();
                }
                if (stages != null || batch.motionPairNanos != null) {
                    long elapsed = System.nanoTime() - pairStarted;
                    if (stages != null) stages.pairNanos += elapsed;
                    if (batch.motionPairNanos != null) batch.motionPairNanos[slot] = elapsed;
                }
            }
        }
    }

    private static boolean sameReceiverPropagationShape(PreparedReception a, PreparedReception b) {
        if (a.capturedTick() != b.capturedTick() || a.reflection() != b.reflection() || !a.position().equals(b.position()) || !Objects.equals(a.motion(), b.motion())) return false;
        return Double.compare(a.frequency(), b.frequency()) == 0 && Double.compare(a.tolerance(), b.tolerance()) == 0 && Double.compare(a.bandwidth(), b.bandwidth()) == 0 && Double.compare(a.skirt(), b.skirt()) == 0 && Double.compare(a.request().range(), b.request().range()) == 0 && a.candidates().size() == b.candidates().size();
    }

    private static boolean sameReceiverPropagation(PreparedReception a, PreparedReception b) {
        if (!sameReceiverPropagationShape(a, b)) return false;
        var first = a.candidates();
        var next = b.candidates();
        if (first == next || first instanceof DenseCandidateList dense && (dense.sourceCandidates == next || next instanceof DenseCandidateList other && dense.states == other.states) || next instanceof DenseCandidateList captured && captured.sourceCandidates == first) return true;
        for (int i = 0; i < first.size(); i++) {
            var left = first.get(i);
            var right = next.get(i);
            if (left.emitter() != right.emitter() || !left.position().equals(right.position()) || !left.signal().equals(right.signal()) || !Objects.equals(left.motion(), right.motion()) || Double.compare(left.distanceSquared(), right.distanceSquared()) != 0) return false;
        }
        return true;
    }

    private static ReceptionPairReuse.Plan receptionPairPlan(PreparedReception prepared) {
        var reuse = new ReceptionPairReuse();
        return reuse.plan(prepared.candidates().size(), path -> firstReceptionPairSlot(prepared, path, path, reuse));
    }

    private static int firstReceptionPairSlot(PreparedReception prepared, int path, int slot, ReceptionPairReuse reuse) {
        Vec3 position;
        FrequencySignal signal;
        FrequencyMotionSnapshot motion;
        double distanceSquared;
        if (prepared.candidates() instanceof DenseCandidateList dense) {
            var candidate = dense.states[path];
            position = candidate.position();
            signal = candidate.signal();
            motion = prepared.motion() == null ? null : candidate.motion();
            distanceSquared = position.distanceToSqr(prepared.position());
        } else {
            var candidate = prepared.candidates().get(path);
            position = candidate.position();
            signal = candidate.signal();
            motion = prepared.motion() == null ? null : candidate.motion();
            distanceSquared = candidate.distanceSquared();
        }

        return reuse.firstSlot(position.x, position.y, position.z, signal, motion, distanceSquared, slot);
    }

    private static boolean reuseReceptionPair(SharedReceptionBatch batch, PreparedReception prepared, int i, int slot, ReceptionPairReuse reuse) {
        int previous = firstReceptionPairSlot(prepared, slot - batch.offsets[i], slot, reuse);
        if (previous < 0) return false;
        copyReceptionPair(batch, previous, slot);
        return true;
    }

    private static void copyReceptionPair(SharedReceptionBatch batch, int previous, int slot) {
        if (batch.rawPaths != null) batch.rawPaths[slot] = batch.rawPaths[previous];
        batch.computed[slot] = batch.computed[previous];
        batch.amplitudes[slot] = batch.amplitudes[previous];
        batch.travelTimes[slot] = batch.travelTimes[previous];
        if (batch.receivedPhases != null) batch.receivedPhases[slot] = batch.receivedPhases[previous];
        if (batch.receivedWaves != null) batch.receivedWaves[slot] = batch.receivedWaves[previous];
    }

    private static void applyReflectionResult(SharedReceptionBatch batch, int slot, double directAmplitude, WavePathSolver.Result result) {
        if (result.paths() > (directAmplitude > 0.0 ? 1 : 0)) {
            batch.amplitudes[slot] = result.amplitude();
            batch.receivedPhases[slot] = result.phaseRadians();
        }
    }

    private static final class JointReceptionGroup {
        final Vec3[] positions = new Vec3[MinecraftJointWavePath.RECEPTION_BATCH_SIZE];
        final double[] amplitudes = new double[positions.length], delays = new double[positions.length];
        final WavePathSolver.BatchOutput results = new WavePathSolver.BatchOutput(positions.length);
    }

    private static boolean stationaryJointTile(SharedReceptionBatch batch, ReceptionWorkOrder.Tile tile) {
        for (int row = 0; row < tile.receiverCount(); row++) {
            int i = tile.receiverAt(row);
            var prepared = batch.receivers.get(i);
            if (prepared.motion() != null || prepared.skirt() != 0.0 || batch.snapshots.get(i).hasCapturedShips()) return false;
        }
        return true;
    }

    private boolean computeJointReceptionGroup(SharedReceptionBatch batch, boolean reflection, ReceptionPathSamples pathSamples, ReceptionWorkerSamples workerSamples, ReceptionWorkOrder.Tile tile, WaveReceptionReflection.Capture capture, WavePathSolver.PreparedSurfaces surfaces, WavePathSolver.ReceiverGroup receiverGroup, JointReceptionGroup group, int row, int path, ReceptionOrderDiagnostics.WorkerStages stages) {
        FrequencySignal signal = null;
        Vec3 source = null;
        for (int lane = 0; lane < group.positions.length; lane++) {
            int i = tile.receiverAt(row + lane);
            var prepared = batch.receivers.get(i);
            FrequencySignal candidateSignal;
            Vec3 candidatePosition;
            if (prepared.candidates() instanceof DenseCandidateList dense) {
                var candidate = dense.states[path];
                candidateSignal = candidate.signal();
                candidatePosition = candidate.position();
            } else {
                var candidate = prepared.candidates().get(path);
                candidateSignal = candidate.signal();
                candidatePosition = candidate.position();
            }

            if (lane == 0) {
                if (candidateSignal.amplitude() <= 0.0 || candidateSignal.bandwidthHz() != 0.0) return false;
                signal = candidateSignal;
                source = candidatePosition;
            } else if (!signal.equals(candidateSignal) || !source.equals(candidatePosition)) return false;
            group.positions[lane] = prepared.position();
        }

        if (!capture.supportsJointReceptionGroup(source, group.positions)) return false;
        for (int lane = 0; lane < group.positions.length; lane++) {
            int i = tile.receiverAt(row + lane);
            int slot = batch.offsets[i] + path;
            computeReceptionPair(batch, reflection, pathSamples, workerSamples, batch.receivers.get(i), batch.snapshots.get(i), capture, surfaces, i, slot, stages, true, batch.rawPaths != null && batch.receivers.get(i).request().batchConsumer() instanceof FrequencyReceptionBatchConsumer.Raw);
            group.amplitudes[lane] = batch.invalidReceivers.get(i) == 0 ? batch.amplitudes[slot] : Double.NaN;
            group.delays[lane] = batch.travelTimes[slot];
        }

        long reflectionStarted = stages == null ? 0L : System.nanoTime();
        RawWaveTrace.Group rawGroup = null;
        if (batch.rawPaths != null) for (int lane = 0; lane < group.positions.length; lane++) {
            int i = tile.receiverAt(row + lane);
            var prepared = batch.receivers.get(i);
            if (!(prepared.request().batchConsumer() instanceof FrequencyReceptionBatchConsumer.Raw)) continue;
            if (rawGroup == null) rawGroup = new RawWaveTrace.Group(group.positions.length);
            rawGroup.observe(lane, signal, prepared.capturedTick(), prepared.frequency(), prepared.bandwidth(), prepared.skirt());
        }
        int reused, fallback = 0;
        try {
            reused = capture.evaluateJointReceptionBatch(surfaces, source, group.positions, signal, group.amplitudes, group.delays, batch.maxPropagationPaths, receiverGroup, row, group.results);
            for (int lane = 0; lane < group.positions.length; lane++) {
                int i = tile.receiverAt(row + lane);
                if (batch.invalidReceivers.get(i) != 0) continue;
                int slot = batch.offsets[i] + path;
                int paths = group.results.pathsAt(lane);
                if (paths < 0) {
                    if (receiverGroup != null) receiverGroup.select(row + lane);
                    var raw = rawGroup == null ? null : rawGroup.trace(lane);
                    if (raw != null) raw.clear();
                    try (var ignored = rawGroup == null ? null : rawGroup.lane(lane)) {
                        var result = capture.evaluateReception(surfaces, source, group.positions[lane], signal, signal.amplitude(), group.amplitudes[lane], group.delays[lane], batch.maxPropagationPaths, true);
                        applyReflectionResult(batch, slot, group.amplitudes[lane], result);
                        paths = result.paths();
                    }
                    fallback++;
                } else if (paths > (group.amplitudes[lane] > 0.0 ? 1 : 0)) {
                    batch.amplitudes[slot] = group.results.amplitudeAt(lane);
                    batch.receivedPhases[slot] = group.results.phaseAt(lane);
                }
                var raw = rawGroup == null ? null : rawGroup.trace(lane);
                if (raw != null) {
                    var combined = new ArrayList<VisualPath>();
                    if (batch.rawPaths[slot] != null) combined.addAll(batch.rawPaths[slot].paths());
                    for (var arrival : raw.paths()) if (combined.size() < 8) combined.add(arrival);
                    var previous = batch.rawPaths[slot];
                    batch.rawPaths[slot] = new RawWaveTrace.Snapshot(combined, paths, previous == null ? "not observed" : previous.capture(), previous == null ? null : previous.dependency());
                }
            }
        } finally {
            if (rawGroup != null) rawGroup.close();
        }

        if (stages != null) {
            long elapsed = System.nanoTime() - reflectionStarted;
            stages.stationaryReflectionPairs += group.positions.length;
            stages.stationaryReflectionNanos += elapsed;
            stages.pairNanos += elapsed;
            stages.jointBatchGroups++;
            stages.jointBatchPairs += group.positions.length;
            stages.jointBatchFallbackPairs += fallback;
            stages.jointBatchReusedCandidates += reused;
        }
        return true;
    }

    private WavePathSolver.ReceiverGroup receiverGroupFor(SharedReceptionBatch batch, ReceptionWorkOrder.Tile tile, WavePathSolver.PreparedSurfaces surfaces, boolean jointBatch) {
        boolean wide = surfaces.supportsReceiverMasks() && tile.receiverCount() <= 64;
        boolean joint = jointBatch && tile.receiverCount() >= 16 && tile.receiverCount() <= WavePathSolver.MAX_JOINT_GROUP_RECEIVERS && tile.paths() >= 2 && surfaces.supportsJointReceiverGroup();
        if (diagnosticDisableReceiverGroups || !wide && !joint) return null;
        var positions = new WavePathGeometry.Point[tile.receiverCount()];
        for (int row = 0; row < positions.length; row++) {
            var position = batch.receivers.get(tile.receiverAt(row)).position();
            if (!Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z)) return null;
            positions[row] = new WavePathGeometry.Point(position.x, position.y, position.z);
        }
        return joint ? WavePathSolver.beginJointReceiverGroup(positions) : WavePathSolver.beginReceiverGroup(positions, !diagnosticFlatReceiverGroups);
    }

    private FrequencyReceptionFrameQueue.Frame frameFor(SharedReceptionBatch batch, boolean reflection, int start, int end) {
        long capturedTick = batch.receivers.getFirst().capturedTick();
        ReceptionPathSamples pathSamples = receptionPathSamples;
        ReceptionWorkerSamples workerSamples = receptionWorkerSamples;
        ThreadMXBean cpuBean = receptionCpuBean;

        return new FrequencyReceptionFrameQueue.Frame() {
            @Override
            public Object receiverKey() {
                return this;
            }

            @Override
            public boolean latestOnly() {
                return false;
            }

            @Override
            public long capturedTick() {
                return capturedTick;
            }

            @Override
            public boolean notifyWhenPublished() {
                return batch.remainingPublications.decrementAndGet() == 0;
            }

            @Override
            public double[] compute(BooleanSupplier obsolete) {
                long started = System.nanoTime();
                long cpuStarted = cpuBean == null ? -1L : cpuBean.getCurrentThreadCpuTime();
                batch.firstRunNanos.accumulateAndGet(started, Math::min);
                var cacheProfile = batch.orderDiagnostics == null ? null : WavePathSolver.beginCacheProfiling();
                var stages = batch.orderDiagnostics != null && batch.orderDiagnostics.workerStagesEnabled ? new ReceptionOrderDiagnostics.WorkerStages() : null;
                var searchProfile = stages == null ? null : WavePathSolver.beginSearchProfiling();
                int reusedPairs = 0, sharedReceiverPairs = 0;

                try {
                    FrequencyMaterialRules.useCapturedFrequencyProfiles(batch.frequencyProfiles);
                    double[] values = batch.computed;
                    var motionExpiry = batch.motionExpiry;
                    if (motionExpiry != null && motionExpiry.stop(receptionObservedGameTick, end - start)) return values;
                    long geometryStarted = stages == null ? 0L : System.nanoTime();
                    var order = batch.workOrder(stages == null && pathSamples == null && workerSamples == null);
                    int total = batch.computed.length;
                    int workCount = order.workCount();
                    int workStart = workCount == total ? start : (int) ((long) workCount * start / total);
                    int workEnd = workCount == total ? end : (int) ((long) workCount * end / total);
                    if (stages != null) stages.geometryPreparationNanos += System.nanoTime() - geometryStarted;
                    JointReceptionGroup jointGroup = null;
                    for (var tile : order.tiles()) {
                        int from = Math.max(workStart, tile.firstSlot());
                        int to = Math.min(workEnd, tile.endSlot());
                        if (from >= to) continue;
                        if (motionExpiry != null && motionExpiry.stop(receptionObservedGameTick, end - from)) return values;
                        int first = tile.firstReceiver();
                        var reflectionEntry = batch.reflectionEntries == null ? null : batch.reflectionEntries[first];
                        geometryStarted = stages == null ? 0L : System.nanoTime();
                        var reflectedSurfaces = reflectionEntry == null || !reflection || batch.maxPropagationPaths <= 1 ? null : reflectionEntry.preparedSurfaces();
                        if (stages != null) stages.geometryPreparationNanos += System.nanoTime() - geometryStarted;
                        if (reflectedSurfaces != null && reflectedSurfaces.surfaceCount() == 0 && !reflectionEntry.diffractionEnabled()) reflectedSurfaces = null;

                        boolean sourceMajor = tile.sourceMajorEligible() && reflectedSurfaces != null && reflectedSurfaces.supportsImageReuse();
                        if (batch.orderDiagnostics != null) {
                            var reason = batch.forcedReceiverMajor ? ReceptionOrderDiagnostics.OrderReason.FORCED
                                    : batch.maxPropagationPaths < 4 ? ReceptionOrderDiagnostics.OrderReason.PATH_LIMIT
                                    : !ReceptionWorkOrder.eligibleReceiverCount(batch.receivers.size()) ? ReceptionOrderDiagnostics.OrderReason.BATCH_TOO_SMALL
                                    : reflectionEntry == null ? ReceptionOrderDiagnostics.OrderReason.NO_CAPTURE
                                    : !reflectionEntry.multiBounceEnabled() ? ReceptionOrderDiagnostics.OrderReason.DEPTH
                                    : reflectedSurfaces == null ? ReceptionOrderDiagnostics.OrderReason.EMPTY_GEOMETRY
                                    : !reflectedSurfaces.supportsImageReuse() ? ReceptionOrderDiagnostics.OrderReason.TOO_FEW_PLANES
                                    : !tile.sourceMajorEligible() ? ReceptionOrderDiagnostics.OrderReason.TILE_TOO_SMALL
                                    : ReceptionOrderDiagnostics.OrderReason.SOURCE_MAJOR;
                            batch.orderDiagnostics.record(reason, to - from, tile.receiverCount(), reflectedSurfaces);
                        }
                        if (!sourceMajor) {
                            int paths = tile.paths();
                            for (int row = 0; row < tile.receiverCount(); row++) {
                                int logicalStart = tile.firstSlot() + row * paths;
                                int rowFrom = Math.max(from, logicalStart);
                                int rowTo = Math.min(to, logicalStart + paths);
                                if (rowFrom >= rowTo) continue;
                                int i = tile.receiverAt(row);
                                var prepared = batch.receivers.get(i);
                                var snapshot = batch.snapshots.get(i);
                                int offset = batch.offsets[i] - logicalStart;
                                int[] copies = tile.receiverCopies();
                                boolean observeRaw = batch.rawPaths != null && prepared.request().batchConsumer() instanceof FrequencyReceptionBatchConsumer.Raw;
                                if (!observeRaw && batch.rawPaths != null && copies != null) {
                                    for (int receiver : copies) {
                                        if (batch.receivers.get(receiver).request().batchConsumer() instanceof FrequencyReceptionBatchConsumer.Raw) {
                                            observeRaw = true;
                                            break;
                                        }
                                    }
                                }

                                var pairPlan = tile.pairPlan();
                                var reuse = pairPlan == null && batch.continuousReflection && reflectedSurfaces != null && rowTo - rowFrom >= 64 && stages == null && pathSamples == null && workerSamples == null ? new ReceptionPairReuse() : null;
                                for (int work = rowFrom; work < rowTo; work++) {
                                    int slot = pairPlan == null ? work + offset : batch.offsets[i] + pairPlan.paths()[work - logicalStart];
                                    if (((pairPlan == null ? slot : work) & 255) == 0 && (obsolete.getAsBoolean() || batch.failure != null)) return null;
                                    if (motionExpiry != null && (slot & 63) == 0 && motionExpiry.stop(receptionObservedGameTick, end - work)) return values;
                                    if (reuse != null && reuse.active() && batch.invalidReceivers.get(i) == 0 && reuseReceptionPair(batch, prepared, i, slot, reuse)) {
                                        reusedPairs++;
                                    } else {
                                        computeReceptionPair(batch, reflection, pathSamples, workerSamples, prepared, snapshot, reflectionEntry, reflectedSurfaces, i, slot, stages, false, observeRaw);
                                    }

                                    if (copies != null) {
                                        int path = slot - batch.offsets[i];
                                        boolean invalid = batch.invalidReceivers.get(i) != 0;
                                        int targetPath = path;
                                        do {
                                            if (targetPath != path) {
                                                copyReceptionPair(batch, slot, batch.offsets[i] + targetPath);
                                                reusedPairs++;
                                            }
                                            for (int receiver : copies) {
                                                copyReceptionPair(batch, slot, batch.offsets[receiver] + targetPath);
                                                if (invalid) batch.invalidReceivers.set(receiver, 1);
                                            }
                                            sharedReceiverPairs += copies.length;
                                            targetPath = pairPlan == null ? -1 : pairPlan.next()[targetPath];
                                        } while (targetPath >= 0);
                                    }
                                }
                            }
                        } else {
                            boolean jointBatch = !diagnosticDisableJointBatch && batch.refraction && reflectionEntry.supportsJointReceptionBatch(reflectedSurfaces, !diagnosticDisableJointDiffractionBatch) && stationaryJointTile(batch, tile);
                            if (jointBatch && jointGroup == null) jointGroup = new JointReceptionGroup();
                            try (var receiverGroup = receiverGroupFor(batch, tile, reflectedSurfaces, jointBatch && (!reflectionEntry.diffractionEnabled() || tile.receiverCount() > 64))) {
                                int path = tile.pathAt(from);
                                int row = tile.rowAt(from);
                                for (int work = from; work < to; work++) {
                                    if ((work & 255) == 0 && (obsolete.getAsBoolean() || batch.failure != null)) return null;
                                    if (motionExpiry != null && (work & 63) == 0 && motionExpiry.stop(receptionObservedGameTick, end - work)) {
                                        batch.sourceMajorPairs.addAndGet(work - from);
                                        return values;
                                    }
                                    boolean jointGroupStart = jointBatch && row % MinecraftJointWavePath.RECEPTION_BATCH_SIZE == 0 && row + MinecraftJointWavePath.RECEPTION_BATCH_SIZE <= tile.receiverCount() && work + MinecraftJointWavePath.RECEPTION_BATCH_SIZE <= to;
                                    if (jointGroupStart && (obsolete.getAsBoolean() || batch.failure != null)) return null;
                                    if (jointGroupStart && computeJointReceptionGroup(batch, reflection, pathSamples, workerSamples, tile, reflectionEntry, reflectedSurfaces, receiverGroup, jointGroup, row, path, stages)) {
                                        work += MinecraftJointWavePath.RECEPTION_BATCH_SIZE - 1;
                                        row += MinecraftJointWavePath.RECEPTION_BATCH_SIZE;
                                        if (row == tile.receiverCount()) {
                                            row = 0;
                                            path++;
                                        }
                                        continue;
                                    }

                                    if (receiverGroup != null) receiverGroup.select(row);
                                    int i = tile.receiverAt(row);
                                    int slot = batch.offsets[i] + path;
                                    computeReceptionPair(batch, reflection, pathSamples, workerSamples, batch.receivers.get(i), batch.snapshots.get(i), reflectionEntry, reflectedSurfaces, i, slot, stages, false, batch.rawPaths != null && batch.receivers.get(i).request().batchConsumer() instanceof FrequencyReceptionBatchConsumer.Raw);
                                    if (++row == tile.receiverCount()) {
                                        row = 0;
                                        path++;
                                    }
                                }
                            }
                            batch.sourceMajorPairs.addAndGet(to - from);
                        }
                    }

                    batch.prepareCompletedViews();
                    return values;
                } finally {
                    if (reusedPairs != 0 || sharedReceiverPairs != 0) batch.reusedPairs.add(reusedPairs + sharedReceiverPairs);
                    if (sharedReceiverPairs != 0) batch.sharedReceiverPairs.add(sharedReceiverPairs);
                    FrequencyMaterialRules.clearCapturedFrequencyProfiles();
                    if (searchProfile != null) {
                        searchProfile.close();
                        batch.orderDiagnostics.recordStages(stages, searchProfile);
                    }
                    if (cacheProfile != null) {
                        cacheProfile.close();
                        batch.orderDiagnostics.recordCache(cacheProfile);
                    }
                    if (cpuStarted >= 0L) {
                        long cpuFinished = cpuBean.getCurrentThreadCpuTime();

                        if (cpuFinished >= cpuStarted) {
                            batch.workerCpuNanos.add(cpuFinished - cpuStarted);
                            batch.workerCpuSamples.increment();
                        }
                    }

                    long finished = System.nanoTime();
                    batch.workerRunNanos.add(finished - started);
                    batch.completedNanos.accumulateAndGet(finished, Math::max);
                }
            }

            @Override
            public int deliver(double[] values, int offset, long deadlineNanos) {
                if (--batch.remainingParts == 0 && batch.failure == null) {
                    batch.results = values;
                }

                return values.length;
            }

            @Override
            public void failed(Throwable failure) {
                if (batch.failure == null) {
                    batch.failure = failure;
                }
            }
        };
    }

    private int pendingCaptureReceivers() {
        return receptionQueue.size() + stagedReception.size() + assemblingReception.size();
    }

    private int pendingDeliveryReceivers() {
        int count = 0;
        for (SharedReceptionBatch batch : activeReception) count += batch.receivers.size() - batch.nextReceiver;
        return count;
    }

    private void dispatchReceptionBatchesMeasured(long deadline) {
        if (pendingCaptureReceivers() == 0 || System.nanoTime() >= deadline) return;
        long started = System.nanoTime();
        try {
            dispatchReceptionBatches(deadline);
        } finally {
            receptionDispatchNanos += System.nanoTime() - started;
        }
    }

    private boolean receptionAdmissionAvailable() {
        return FrequencyMaterialConfig.workerThreads() == 0 || receptionFrameQueue == null || receptionFrameQueue.canAdmitGroup();
    }

    private boolean likelySharedReception(List<PreparedReception> selected, PreparedReception prepared, int before) {
        if (prepared.candidates().size() < 64 || cancelExpiredMotion && prepared.motion() != null && FrequencySpectralReception.moving(prepared.motion().receiver())) return false;
        for (int i = before - 1; i >= 0; i--) {
            var previous = selected.get(i);
            if (previous.emitterSetRevision() == prepared.emitterSetRevision() && previous.ships().equals(prepared.ships()) && sameReceiverPropagation(previous, prepared)) return true;
        }
        return false;
    }

    private boolean refreshStructurePreparation() {
        long revision = structureProviders.captureRevision();
        if (revision == structurePreparationRevision) return false;
        structurePreparationRevision = revision;
        while (!stagedReception.isEmpty()) receptionQueue.addFirst(stagedReception.removeLast().request());
        for (int i = assemblingReception.size() - 1; i >= 0; i--) receptionQueue.addFirst(assemblingReception.get(i).request());
        assemblingReception.clear();
        assemblingReceptionItems = 0;
        return true;
    }

    private void dispatchReceptionBatches(long deadline) {
        if (System.nanoTime() >= deadline || activeReception.size() >= MAX_FRAME_BACKLOG || pendingCaptureReceivers() == 0 || !receptionAdmissionAvailable()) return;
        EmitterCaptureFrame emitterFrame = (emitters.size() >= 512 || emitters.size() >= 64 && FrequencyMaterialConfig.reflectionEnabled())
                && (fixedEmitterPositions.size() == emitters.size() || FrequencyMaterialConfig.reflectionEnabled()) && receptionQueue.size() + stagedReception.size() + assemblingReception.size() > 1 ? new EmitterCaptureFrame() : null;
        while (activeReception.size() < MAX_FRAME_BACKLOG && System.nanoTime() < deadline && pendingCaptureReceivers() != 0 && receptionAdmissionAvailable()) {
            if (structureProviders != null && refreshStructurePreparation()) emitterFrame = null;
            List<PreparedReception> selected = assemblingReception;
            if (!selected.isEmpty() && selected.getFirst().capturedTick() != level.getGameTime()) {
                for (int i = selected.size() - 1; i >= 0; i--) {
                    receptionQueue.addFirst(selected.get(i).request());
                }
                selected.clear();
                assemblingReceptionItems = 0;
            }

            PreparedReception firstPrepared = selected.isEmpty() ? stagedReception.peekFirst() : selected.getFirst();
            ReceptionRequest firstRequest = firstPrepared == null ? receptionQueue.peekFirst() : firstPrepared.request();
            boolean continuousReflection = heavyAsyncReflection() && firstRequest != null && firstRequest.registration().repeatedReception;
            boolean predictShared = continuousReflection && !diagnosticReceiverMajor && receptionOrderDiagnostics == null && receptionPathSamples == null && receptionWorkerSamples == null;
            int groupLimit = continuousReflection && !predictShared ? ReceptionWorkOrder.continuousPairLimit(FrequencyMaterialConfig.workerThreads(), receptionContinuousPairNanos, MAX_GROUP_ITEMS) : MAX_GROUP_ITEMS;
            int total = assemblingReceptionItems;
            int weightedLimit = continuousReflection ? ReceptionWorkOrder.continuousPairLimit(FrequencyMaterialConfig.workerThreads(), receptionContinuousWeightedPairNanos, MAX_GROUP_ITEMS) : MAX_GROUP_ITEMS;
            int estimatedShared = 0;
            if (predictShared && !ReceptionWorkOrder.eligibleReceiverCount(selected.size())) {
                for (int i = 1; i < selected.size(); i++) {
                    if (likelySharedReception(selected, selected.get(i), i)) estimatedShared += selected.get(i).candidates().size();
                }
            }
            boolean weightedLimited = false;
            while (total < groupLimit && selected.size() < MAX_GROUP_RECEIVERS && System.nanoTime() < deadline && (!stagedReception.isEmpty() || !receptionQueue.isEmpty())) {
                PreparedReception prepared = stagedReception.pollFirst();
                if (prepared != null && prepared.capturedTick() != level.getGameTime()) {
                    ReceptionRequest request = prepared.request();
                    try {
                        prepared = prepareReception(request, emitterFrame);
                    } catch (RuntimeException exception) {
                        LOGGER.warn("Reception capture failed; scheduling retry", exception);
                        retryReception(request);
                        continue;
                    }
                    if (prepared == null) {
                        discardReceptionRequest(request);
                        continue;
                    }
                }

                if (prepared == null) {
                    ReceptionRequest request = receptionQueue.removeFirst();
                    try {
                        prepared = prepareReception(request, emitterFrame);
                    } catch (RuntimeException exception) {
                        LOGGER.warn("Reception capture failed; scheduling retry", exception);
                        retryReception(request);
                        continue;
                    }

                    if (prepared == null) {
                        discardReceptionRequest(request);
                    }
                }

                if (prepared == null) {
                    continue;
                }

                int count = prepared.candidates().size();
                if (count == 0) {
                    ReceptionRequest request = prepared.request();

                    if (request.batchConsumer() != null) {
                        activeQueries++;

                        try {
                            request.batchConsumer().accept(new FrequencyReceptionBatch(request.receiver(), prepared.capturedTick(), prepared.position(), prepared.frequency(), prepared.bandwidth(), prepared.skirt(), prepared.requirements(), List.of(), new double[0], new double[0], null, null, 0));
                        } catch (RuntimeException exception) {
                            LOGGER.error("Reception batch callback failed", exception);
                        } finally {
                            activeQueries--;
                        }
                    }

                    if (emitterFrame != null) emitterFrame = new EmitterCaptureFrame();
                    completeReceptionRequest(request);
                    if (structureProviders != null && structureProviders.captureRevision() != structurePreparationRevision) break;
                    continue;
                }

                if (!selected.isEmpty() && prepared.reflection() != selected.getFirst().reflection()) {
                    stagedReception.addFirst(prepared);
                    break;
                }

                if (!selected.isEmpty() && (long) total + count > groupLimit) {
                    stagedReception.addFirst(prepared);
                    break;
                }

                int nextShared = predictShared && !ReceptionWorkOrder.eligibleReceiverCount(selected.size() + 1) ? estimatedShared + (likelySharedReception(selected, prepared, selected.size()) ? count : 0) : 0;
                if (continuousReflection && !selected.isEmpty() && !ReceptionWorkOrder.continuousCanAdmit(total, count, estimatedShared, nextShared, weightedLimit, groupLimit)) {
                    stagedReception.addFirst(prepared);
                    weightedLimited = true;
                    break;
                }

                selected.add(prepared);
                estimatedShared = nextShared;
                total += count;
                assemblingReceptionItems = total;

                if (total >= groupLimit) {
                    break;
                }
            }

            if (structureProviders != null && refreshStructurePreparation()) {
                emitterFrame = null;
                continue;
            }

            if (selected.isEmpty()) {
                assemblingReceptionItems = 0;
                break;
            }

            PreparedReception next = stagedReception.peekFirst();
            if (!weightedLimited && total < groupLimit && selected.size() < MAX_GROUP_RECEIVERS && System.nanoTime() < deadline && (next == null ? !receptionQueue.isEmpty() : next.reflection() == selected.getFirst().reflection() && (long) total + next.candidates().size() <= groupLimit)) {
                return;
            }

            if (FrequencyMaterialConfig.workerThreads() == 0) {
                for (PreparedReception prepared : selected) {
                    syncReception.addLast(prepared.request());
                }

                selected.clear();
                assemblingReceptionItems = 0;
                continue;
            }

            long boundsStart = System.nanoTime();
            Vec3[] denseBounds = denseFixedEmitterBounds(selected);
            receptionDenseBoundsNanos += System.nanoTime() - boundsStart;

            long inputsStart = System.nanoTime();

            List<FrequencySableReceptionSnapshot.BatchInput> inputs = new ArrayList<>(selected.size());
            List<ParallelCandidate> referenceCandidates = null;
            List<Vec3> sharedPositions = null;

            for (PreparedReception prepared : selected) {
                List<ParallelCandidate> candidates = prepared.candidates();
                List<Vec3> positions;

                if (candidates instanceof DenseCandidateList dense) {
                    positions = dense.positions;
                } else if (sharedPositions != null && sameCandidateOrder(referenceCandidates, candidates)) {
                    positions = sharedPositions;
                } else {
                    List<Vec3> captured = new ArrayList<>(candidates.size());

                    for (ParallelCandidate candidate : candidates) {
                        captured.add(candidate.position());
                    }

                    positions = List.copyOf(captured);

                    if (denseBounds != null && sharedPositions == null) {
                        referenceCandidates = candidates;
                        sharedPositions = positions;
                    }
                }

                inputs.add(new FrequencySableReceptionSnapshot.BatchInput(prepared.position(), positions, prepared.ships()));
            }

            receptionInputBuildNanos += System.nanoTime() - inputsStart;

            List<FrequencySableReceptionSnapshot> snapshots;
            FrequencyMaterialRules.FrequencyProfileSnapshot frequencyProfiles = FrequencyMaterialRules.captureFrequencyProfiles();
            FrequencySableReceptionSnapshot.CaptureTimings captureTimings = new FrequencySableReceptionSnapshot.CaptureTimings();
            long snapshotStart = System.nanoTime();

            try {
                snapshots = receptionProviders().captureReceptionBatch(inputs, captureTimings, denseBounds == null ? null : denseBounds[0], denseBounds == null ? null : denseBounds[1], FrequencyMaterialAttenuation.enabled() || FrequencyMaterialConfig.reflectionEnabled() || refractionRequested());
            } catch (IllegalArgumentException | IllegalStateException exception) {
                LOGGER.warn("Shared reception snapshot unavailable for {} receivers and {} paths", selected.size(), total, exception);

                for (PreparedReception prepared : selected) {
                    if (heavyAsyncReflection()) retryReception(prepared.request());
                    else syncReception.addLast(prepared.request());
                }

                selected.clear();
                assemblingReceptionItems = 0;
                continue;
            } finally {
                receptionSnapshotNanos += System.nanoTime() - snapshotStart;
                receptionSnapshotPathsNanos += captureTimings.pathsNanos();
                receptionSnapshotWorldNanos += captureTimings.worldNanos();
                receptionDenseFastReceivers += captureTimings.fastReceivers();
                receptionDenseFastPaths += captureTimings.fastPaths();

                if (captureTimings.shipBlockedReceivers() > 0) {
                    receptionDenseBlockedShipBatches++;
                }
            }

            List<PreparedReception> group = List.copyOf(selected);
            int[] offsets = new int[group.size() + 1];

            for (int i = 0; i < group.size(); i++) {
                offsets[i + 1] = offsets[i] + group.get(i).candidates().size();
            }

            int pathCount = offsets[group.size()];
            int workers = Math.max(1, FrequencyMaterialConfig.workerThreads());
            int maxPaths = FrequencyMaterialConfig.maxPropagationPaths();
            boolean heavyReflection = group.getFirst().reflection() && maxPaths >= 4 && FrequencyMaterialConfig.maxReflectionBounces() >= 2;
            continuousReflection &= heavyReflection;
            int parts = continuousReflection ? ReceptionWorkOrder.continuousTaskCount(pathCount, workers) : ReceptionWorkOrder.taskCount(pathCount, workers, heavyReflection, false);

            FrequencyReceptionFrameQueue frames = receptionFrames();

            int availableTasks = MAX_QUEUED_RECEPTION - frames.pendingCount();
            if (availableTasks < parts) {
                for (int i = selected.size() - 1; i >= 0; i--) {
                    receptionQueue.addFirst(selected.get(i).request());
                }

                selected.clear();
                assemblingReceptionItems = 0;
                return;
            }

            long reflectionStarted = System.nanoTime();
            String[] rawCaptureInfo = group.stream().anyMatch(p -> p.request().batchConsumer() instanceof FrequencyReceptionBatchConsumer.Raw) ? new String[group.size()] : null;
            var geometry = captureReflectionGeometry(group, inputs, snapshots, maxPaths, rawCaptureInfo);
            var reflectionEntries = geometry == null ? null : geometry.shared();
            var splitReflectionEntries = geometry == null ? null : geometry.split();
            receptionReflectionCaptureNanos += System.nanoTime() - reflectionStarted;
            boolean shipWave = false;
            if (reflectionEntries != null) {
                for (var capture : reflectionEntries) {
                    if (capture != null && capture.hasCapturedShips()) {
                        shipWave = true;
                        break;
                    }
                }
            }

            if (!shipWave && splitReflectionEntries != null) {
                for (var split : splitReflectionEntries) {
                    if (split != null && split.hasCapturedShips()) {
                        shipWave = true;
                        break;
                    }
                }
            }
            boolean adaptiveMotionBatch = shipWave && heavyReflection && group.size() == 1 && ReceptionWorkOrder.adaptiveMotionBatch(pathCount, workers) && FrequencyMaterialConfig.diffractionEnabled();
            if (shipWave) {
                int tasks = ReceptionWorkOrder.taskCount(pathCount, workers, heavyReflection, true);
                if (adaptiveMotionBatch) {
                    var registration = group.getFirst().request().registration();
                    boolean idle = frames.pendingCount() == 0 && activeReception.isEmpty() && stagedReception.isEmpty() && receptionQueue.isEmpty();
                    tasks = ReceptionWorkOrder.motionTaskCount(pathCount, workers, registration.motionWorkNanos, registration.motionWorkPairs, level.getGameTime(), registration.motionWorkTick, idle);
                    var motion = group.getFirst().motion();
                    if (tasks == 1 && registration.motionBalance != null && splitReflectionEntries == null && motion != null && FrequencySpectralReception.moving(motion.receiver())) tasks = registration.motionBalance.tasks(pathCount, workers, level.getGameTime(), idle);
                }
                parts = Math.min(availableTasks, tasks);
            }
            var tracking = receptionProbeTracking;
            var pairDiagnostics = tracking == null || group.size() != 1 ? null : tracking.pairDiagnostics(group.getFirst().request().receiver());
            SharedReceptionBatch batch = new SharedReceptionBatch(group, snapshots, offsets, receptionWorldEpoch, frequencyProfiles, refractionRequested(), parts, reflectionEntries, splitReflectionEntries, rawCaptureInfo, maxPaths, inputs, !diagnosticReceiverMajor, receptionOrderDiagnostics, cancelExpiredMotion, continuousReflection, adaptiveMotionBatch, pairDiagnostics);
            FrequencyReceptionFrameQueue.Frame[] work = new FrequencyReceptionFrameQueue.Frame[parts];

            for (int part = 0; part < parts; part++) {
                int from = (int) ((long) pathCount * part / parts);
                int to = (int) ((long) pathCount * (part + 1) / parts);

                work[part] = frameFor(batch, group.getFirst().reflection(), from, to);
            }

            if (!frames.offerOneShotGroup(work)) {
                throw new IllegalStateException("Reception frame submission rejected");
            }

            if (receptionRoundTiming) {
                long dispatched = batch.submittedNanos;
                if (receptionRoundFirstDispatchNanos == 0L) receptionRoundFirstDispatchNanos = dispatched;
                receptionRoundLastDispatchNanos = dispatched;
                receptionRoundBatches++;
                receptionRoundTasks += parts;
                if (shipWave) {
                    receptionRoundShipBatches++;
                    receptionRoundShipTasks += parts;
                    receptionRoundShipPairs += pathCount;
                }
            }
            activeReception.addLast(batch);
            if (batch.movingReflectors) receptionMovingReflectionBatches++;
            if (batch.motionExpiry != null) receptionMotionExpiryEligibleBatches++;
            peakInFlightReceptionBatches = Math.max(peakInFlightReceptionBatches, runningReceptionBatchCount());

            submittedReceptionBatches++;
            lastReceptionDecision = "worker_frame";

            selected.clear();
            assemblingReceptionItems = 0;
        }
    }

    private void recordProbeInvalidationReason(FrequencyReceiver receiver, FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason reason) {
        FrequencyEngineDiagnostics.ProbeTracking tracking = receptionProbeTracking;
        if (tracking != null) tracking.invalidationReason(receiver, reason);
        if (receptionOrderDiagnostics != null) receptionOrderDiagnostics.invalidated(reason);
    }

    private ReceptionOrderDiagnostics.AgeRecheckReason stationaryCaptureRecheck(PreparedReception prepared, FrequencySableReceptionSnapshot snapshot, WaveReceptionReflection.Capture reflectionCapture) {
        long now = level.getGameTime();
        if (now < prepared.capturedTick() || now - prepared.capturedTick() < 0L) return ReceptionOrderDiagnostics.AgeRecheckReason.CLOCK;
        MotionPlan motion = prepared.motion();
        if (motion != null && FrequencySpectralReception.moving(motion.receiver())) return ReceptionOrderDiagnostics.AgeRecheckReason.MOVING_RECEIVER;
        if (motion != null && (motion.reflectors() || motion.refractors()) && reflectionCapture == null) return ReceptionOrderDiagnostics.AgeRecheckReason.UNKNOWN_REFLECTION;
        if (prepared.emitterSetRevision() != emitterSetRevision || fixedEmitterPositions.size() != emitters.size()) return ReceptionOrderDiagnostics.AgeRecheckReason.EMITTER_POPULATION;
        var receiver = prepared.request().receiver();
        var currentPosition = FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position()));
        if (!prepared.position().equals(currentPosition) || prepared.frequency() != receiver.tunedFrequencyHz() || prepared.tolerance() != receiver.toleranceHz() || prepared.bandwidth() != receiverBandwidth(receiver) || prepared.skirt() != receiverSkirt(receiver) || !prepared.requirements().equals(FrequencyReceptionRequirements.capture(receiver, prepared.bandwidth(), prepared.skirt()))) return ReceptionOrderDiagnostics.AgeRecheckReason.RECEIVER_CHANGED;
        boolean hasShips = SableStructureAccess.hasLoadedSublevels(level);
        if (FrequencySpectralReception.moving(captureEndpointMotion(receiver, prepared.request().registration().ownerEntity, hasShips))) return ReceptionOrderDiagnostics.AgeRecheckReason.MOVING_RECEIVER;
        for (ParallelCandidate candidate : prepared.candidates()) {
            var emitter = candidate.emitter();
            if (FrequencySpectralReception.moving(candidate.motion()) || !DEFAULT_ENDPOINT_MOTION.get(emitter.getClass()) || emitterMotionSamples.containsKey(emitter) || !emitter.hasFixedWorldPosition() || !candidate.position().equals(fixedEmitterPositions.get(emitter)) || !emitter.isEmitting() || !candidate.signal().equals(emitter.signal()) || !Vec3.ZERO.equals(emitter.additionalWorldVelocityMetersPerSecond())) return ReceptionOrderDiagnostics.AgeRecheckReason.EMITTER_CHANGED;
        }
        if (prepared.candidates().size() != emitters.size()) {
            int[] count = {0};
            fixedEmitterSpatialIndex.forEachWithin(currentPosition.x, currentPosition.y, currentPosition.z, prepared.request().range(), emitter -> count[0]++);
            if (count[0] != prepared.candidates().size()) return ReceptionOrderDiagnostics.AgeRecheckReason.INCOMPLETE_POPULATION;
        }

        var currentShips = prepared.reflection() || refractionRequested() ? pathAttenuation.waveReceiverCandidates(currentPosition, prepared.request().range())
                : pathAttenuation.receiverCandidates(currentPosition, prepared.request().range());
        if (!snapshot.stationaryShipDependenciesCurrent(currentShips)) return ReceptionOrderDiagnostics.AgeRecheckReason.CURRENT_MATERIAL_SHIP;
        if (reflectionCapture != null && !reflectionCapture.stationaryDependenciesCurrent(level)) return ReceptionOrderDiagnostics.AgeRecheckReason.CURRENT_REFLECTION_SHIP;
        return ReceptionOrderDiagnostics.AgeRecheckReason.REVALIDATED;
    }

    private boolean receptionRefractionCurrent(SharedReceptionBatch batch, PreparedReception prepared, FrequencySableReceptionSnapshot snapshot) {
        boolean current = batch.refraction == refractionRequested();
        if (current && batch.refraction && prepared.motion() == null && !snapshot.hasCapturedShips()) {
            current = pathAttenuation.waveReceiverCandidates(prepared.position(), prepared.request().range()).isEmpty();
        }

        if (!current) recordProbeInvalidationReason(prepared.request().receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.MATERIAL);
        return current;
    }

    private enum ReceptionValidity { CURRENT, INVALID, EXPIRED }

    private ReceptionValidity receptionValidity(PreparedReception prepared, FrequencySableReceptionSnapshot snapshot, WaveReceptionReflection.Capture reflectionCapture, boolean refraction) {
        ReceptionRequest request = prepared.request();
        if (receivers.get(request.receiver()) != request.registration()) {
            recordProbeInvalidationReason(request.receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.RECEIVER);
            return ReceptionValidity.INVALID;
        }

        long started = System.nanoTime();
        try {
            if (structureProviders != null && !snapshot.hasRegisteredStructureCapture() && (FrequencyMaterialAttenuation.enabled() || FrequencyMaterialConfig.reflectionEnabled() || refraction) && structureProviders.hasStructures()) {
                recordProbeInvalidationReason(request.receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.MATERIAL);
                return ReceptionValidity.INVALID;
            }
            if ((prepared.motion() != null || snapshot.hasCapturedShips() || (reflectionCapture != null && reflectionCapture.hasCapturedShips())) && !FrequencyReceptionFreshness.shipSampleWithinAge(prepared.capturedTick(), level.getGameTime())) {
                ReceptionOrderDiagnostics.AgeRecheckReason recheck;
                activeQueries++;
                try {
                    recheck = stationaryCaptureRecheck(prepared, snapshot, reflectionCapture);
                } finally {
                    activeQueries--;
                }
                if (receptionOrderDiagnostics != null) receptionOrderDiagnostics.recordAgeRecheck(recheck);
                if (recheck != ReceptionOrderDiagnostics.AgeRecheckReason.REVALIDATED) {
                    recordProbeInvalidationReason(request.receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.CAPTURE_AGE);
                    if (receptionOrderDiagnostics != null) receptionOrderDiagnostics.ageRejected(prepared.motion() != null, snapshot.hasCapturedShips(), reflectionCapture != null && reflectionCapture.hasCapturedShips());
                    return ReceptionValidity.EXPIRED;
                }
            }
            boolean current = refraction && snapshot.hasCapturedShips() && reflectionCapture != null && reflectionCapture.supportsStationaryRefraction()
                    ? reflectionCapture.refractionGeometryCurrent(level, reflectionGeometry, snapshot)
                    : snapshot.capturedStateStillCurrent() && (reflectionCapture == null || reflectionCapture.current(reflectionGeometry));
            if (!current) {
                recordProbeInvalidationReason(request.receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.MATERIAL);
                return ReceptionValidity.INVALID;
            }

            return ReceptionValidity.CURRENT;
        } finally {
            receptionMaterialValidationNanos += System.nanoTime() - started;
        }
    }

    private void recordReceptionDelivery(PreparedReception prepared) {
        long elapsed = Math.max(0L, System.nanoTime() - prepared.capturedNanos());
        long ageTicks = Math.max(0L, level.getGameTime() - prepared.capturedTick());
        receptionDeliveredQueries++;
        FrequencyEngineDiagnostics.ProbeTracking tracking = receptionProbeTracking;
        if (tracking != null) tracking.delivered(prepared.request().receiver());
        receptionCaptureToDeliveryNanos += elapsed;
        receptionMaxCaptureToDeliveryNanos = Math.max(receptionMaxCaptureToDeliveryNanos, elapsed);
        receptionTotalResultAgeTicks += ageTicks;
        receptionMaxResultAgeTicks = Math.max(receptionMaxResultAgeTicks, ageTicks);
    }

    private void completeReceptionRequest(ReceptionRequest request) {
        ReceiverRegistration registration = request.registration();
        if (registration.activeReceptionRequest != request) {
            return;
        }

        ArrayDeque<ReceptionRequest> waiting = registration.waitingReceptionRequests;
        if (waiting == null || waiting.isEmpty()) {
            registration.activeReceptionRequest = null;
            registration.repeatedReception = false;
            return;
        }

        ReceptionRequest next = waiting.removeFirst();
        receptionWaitingRequests--;

        registration.activeReceptionRequest = next;
        receptionQueue.addLast(next);
    }

    private void notifyReceptionUnavailable(ReceptionRequest request, boolean retrying) {
        if (!(request.batchConsumer() instanceof FrequencyReceptionBatchConsumer.Raw raw)) return;
        activeQueries++;
        try {
            raw.unavailable(retrying);
        } catch (RuntimeException exception) {
            LOGGER.error("Reception availability callback failed", exception);
        } finally {
            activeQueries--;
        }
    }

    private void discardReceptionRequest(ReceptionRequest request) {
        boolean active = request.registration().activeReceptionRequest == request;
        completeReceptionRequest(request);
        if (active) notifyReceptionUnavailable(request, false);
    }

    private static boolean heavyAsyncReflection() {
        return FrequencyMaterialConfig.workerThreads() > 0 && FrequencyMaterialConfig.reflectionEnabled()
                && FrequencyMaterialConfig.maxPropagationPaths() >= 4 && FrequencyMaterialConfig.maxReflectionBounces() >= 2;
    }

    private void retryReception(ReceptionRequest request) {
        retryReception(request, false);
    }

    private void retryReception(ReceptionRequest request, boolean stale) {
        retryReception(request, stale, null);
    }

    private void retryReception(ReceptionRequest request, boolean stale, PreparedReception expired) {
        ReceiverRegistration registration = request.registration();

        if (receivers.get(request.receiver()) != registration || registration.activeReceptionRequest != request) {
            return;
        }

        FrequencyEngineDiagnostics.ProbeTracking tracking = receptionProbeTracking;
        if (stale && tracking != null) tracking.invalidated(request.receiver());
        ArrayDeque<ReceptionRequest> waiting = registration.waitingReceptionRequests;
        if (waiting != null && !waiting.isEmpty()) {
            ReceptionRequest newer = waiting.peekFirst();
            if (Double.compare(newer.range(), request.range()) == 0 && newer.consumer() == request.consumer() && newer.batchConsumer() == request.batchConsumer()) {
                receptionObsoleteRetriesAvoided++;
                if (tracking != null) tracking.avoided(request.receiver());
                completeReceptionRequest(request);
                return;
            }
        }

        if (stale) receptionStaleRetries++;
        if (tracking != null) tracking.retried(request.receiver());

        boolean catchUp = expired != null && request.retries() == MAX_RECEPTION_RETRIES && heavyAsyncReflection() && FrequencyReceptionFreshness.retryDuringCatchUp(request.retries(), MAX_RECEPTION_RETRIES, expired.capturedTick(), level.getGameTime(), System.nanoTime() - expired.capturedNanos());
        if (request.retries() >= MAX_RECEPTION_RETRIES && !catchUp) {
            if (heavyAsyncReflection()) {
                receptionExhaustedReflectionRequests++;
                if ((receptionExhaustedReflectionRequests & (receptionExhaustedReflectionRequests - 1)) == 0)
                    LOGGER.warn("Expensive reflection requests exhausted asynchronous retries: {}", receptionExhaustedReflectionRequests);
                discardReceptionRequest(request);
                return;
            } else syncReception.addLast(request);
        } else {
            ReceptionRequest retried = new ReceptionRequest(request.receiver(), registration, request.range(), request.consumer(), request.batchConsumer(), request.retries() + 1);
            if (registration.activeReceptionRequest == request) {
                registration.activeReceptionRequest = retried;
            }

            receptionQueue.addLast(retried);
        }
        notifyReceptionUnavailable(request, true);
    }

    private boolean hasReceptionWork() {
        return !receptionQueue.isEmpty() || !stagedReception.isEmpty() || !assemblingReception.isEmpty()
                || !syncReception.isEmpty() || !activeReception.isEmpty() || receptionWaitingRequests != 0
                || (receptionFrameQueue != null && receptionFrameQueue.pendingCount() != 0);
    }

    private void recordReceptionBudgetDeferral() {
        receptionBudgetDeferrals++;
        if (!syncReception.isEmpty() || (receptionFrameQueue != null && receptionFrameQueue.hasPublishedWork())) {
            receptionReadyBudgetDeferrals++;
            return;
        }

        for (SharedReceptionBatch batch : activeReception) {
            if (batch.results != null || batch.failure != null) {
                receptionReadyBudgetDeferrals++;
                return;
            }
        }
    }

    private void collectReceptionFramesAndDeliver(long workDeadline) {
        long started = System.nanoTime();
        long deliveredBefore = receptionDeliveredQueries;
        try {
            collectReceptionFramesAndDeliverInternal(workDeadline);
        } finally {
            long delivered = receptionDeliveredQueries - deliveredBefore;
            if (delivered > 0) receptionPump.recordDelivery(System.nanoTime() - started, delivered);
        }
    }

    private void collectReceptionFramesAndDeliverInternal(long workDeadline) {
        if (receptionFrameQueue != null && System.nanoTime() < workDeadline && receptionFrameQueue.needsProcessing()) {
            long started = System.nanoTime();
            receptionFrameQueue.process(workDeadline);
            receptionFrameCollectNanos += System.nanoTime() - started;
        }
        while (!activeReception.isEmpty() && System.nanoTime() < workDeadline) {
            SharedReceptionBatch batch = activeReception.peekFirst();

            if (batch.results == null && batch.failure == null) {
                if (receptionLastHeadBlockedTick != receptionObservedGameTick) {
                    receptionLastHeadBlockedTick = receptionObservedGameTick;
                    receptionHeadBlockedTicks++;
                }

                SharedReceptionBatch ready = null;
                int readyBehind = 0;

                for (SharedReceptionBatch later : activeReception) {
                    if (later != batch && (later.results != null || later.failure != null)) {
                        readyBehind++;

                        if (ready == null) {
                            ready = later;
                        }
                    }
                }

                if (ready == null) {
                    break;
                }

                if (receptionLastReadyBehindHeadTick != receptionObservedGameTick) {
                    receptionLastReadyBehindHeadTick = receptionObservedGameTick;
                    receptionReadyBehindHeadTicks++;
                }
                receptionPeakReadyBehindHead = Math.max(receptionPeakReadyBehindHead, readyBehind);

                activeReception.remove(ready);
                activeReception.addFirst(ready);
                batch = ready;
            }

            if (batch.failure != null) {
                activeReception.removeFirst();
                LOGGER.warn("Reception frame failed; retrying {} receivers", batch.receivers.size(), batch.failure);

                for (PreparedReception prepared : batch.receivers) {
                    retryReception(prepared.request());
                }

                continue;
            }

            if (!batch.profiled) {
                if (batch.motionExpiry != null && batch.motionExpiry.cancelled()) {
                    receptionMotionExpiredBatches++;
                    receptionMotionSkippedPairs += batch.motionExpiry.skippedPairs();
                }
                long collected = System.nanoTime();
                long started = batch.firstRunNanos.get();
                long completed = batch.completedNanos.get();

                if (started != Long.MAX_VALUE && completed >= started) {
                    long queued = Math.max(0L, started - batch.submittedNanos);
                    long computing = Math.max(0L, completed - started);
                    long worker = batch.workerRunNanos.sum();
                    long ready = Math.max(0L, collected - completed);

                    if (batch.adaptiveMotionBatch && (batch.motionExpiry == null || !batch.motionExpiry.cancelled())) {
                        var registration = batch.receivers.getFirst().request().registration();
                        if (batch.motionPairNanos != null) {
                            if (registration.motionBalance == null) registration.motionBalance = new ReceptionWorkOrder.MotionBalance();
                            registration.motionBalance.record(batch.motionPairNanos, batch.taskCount, computing, level.getGameTime());
                        } else registration.motionBalance = null;
                        registration.motionWorkNanos = worker;
                        registration.motionWorkPairs = batch.computed.length;
                        registration.motionWorkTick = level.getGameTime();
                    }

                    if (batch.continuousReflection && (batch.motionExpiry == null || !batch.motionExpiry.cancelled())) {
                        receptionContinuousPairNanos = ReceptionWorkOrder.updateContinuousPairNanos(receptionContinuousPairNanos, worker, batch.computed.length);
                        int weightedPairs = ReceptionWorkOrder.continuousWeightedPairs(batch.computed.length, (int) batch.sharedReceiverPairs.sum());
                        receptionContinuousWeightedPairNanos = ReceptionWorkOrder.updateContinuousPairNanos(receptionContinuousWeightedPairNanos, worker, weightedPairs);
                    }
                    receptionWorkerNanos += worker;
                    receptionWorkerViewNanos += batch.viewPreparationNanos;
                    receptionWorkerPreparedViews += batch.preparedViewCount;
                    receptionLastWorkerCompletionNanos = Math.max(receptionLastWorkerCompletionNanos, completed);
                    receptionWorkerCpuNanos += batch.workerCpuNanos.sum();
                    receptionWorkerCpuSamples += batch.workerCpuSamples.sum();
                    receptionBatchQueueNanos += queued;
                    receptionBatchComputeNanos += computing;
                    receptionBatchReadyNanos += ready;
                    receptionBatchLatencyNanos += Math.max(0L, collected - batch.submittedNanos);
                    receptionBatchMaxReadyNanos = Math.max(receptionBatchMaxReadyNanos, ready);
                    receptionBatchProfileCount++;
                    receptionBatchProfilePairs += batch.computed.length;
                    receptionReusedPairs += batch.reusedPairs.sum();
                    receptionSharedReceiverPairs += batch.sharedReceiverPairs.sum();
                    receptionBatchProfileReceivers += batch.receivers.size();
                    receptionBatchPreparationNanos += Math.max(0L, batch.submittedNanos - batch.receivers.getFirst().capturedNanos());
                    int sourceMajorPairs = batch.sourceMajorPairs.get();
                    if (sourceMajorPairs != 0) {
                        receptionSourceMajorBatches++;
                        receptionSourceMajorPairs += sourceMajorPairs;
                    }
                }

                batch.profiled = true;
            }

            if (batch.nextReceiver >= batch.receivers.size()) {
                activeReception.removeFirst();
                continue;
            }

            if (System.nanoTime() >= workDeadline) {
                break;
            }

            int index = batch.nextReceiver;
            PreparedReception prepared = batch.receivers.get(index);
            ReceptionRequest request = prepared.request();

            if (receivers.get(request.receiver()) != request.registration()) {
                batch.nextReceiver++;
                batch.nextDeliverySlot = -1;
                discardReceptionRequest(request);
                continue;
            }

            if (batch.nextDeliverySlot < 0 && batch.worldEpoch != receptionWorldEpoch) {
                batch.nextReceiver++;
                recordProbeInvalidationReason(request.receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.WORLD_EPOCH);
                retryReception(request, true);
                continue;
            }

            if (batch.nextDeliverySlot < 0 && batch.motionExpiry != null && batch.motionExpiry.cancelled()) {
                batch.nextReceiver++;
                var snapshot = batch.snapshots.get(index);
                var capture = batch.reflectionEntries == null ? null : batch.reflectionEntries[index];
                recordProbeInvalidationReason(request.receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.CAPTURE_AGE);
                if (receptionOrderDiagnostics != null) receptionOrderDiagnostics.ageRejected(prepared.motion() != null, snapshot.hasCapturedShips(), capture != null && capture.hasCapturedShips());
                retryReception(request, true, prepared);
                continue;
            }

            int from = batch.offsets[index];
            int to = batch.offsets[index + 1];

            if (batch.nextDeliverySlot < 0) {
                long validationStart = System.nanoTime();
                ReceptionValidity validity;

                try {
                    var snapshot = batch.snapshots.get(index);
                    var capture = batch.reflectionEntries == null ? null : batch.reflectionEntries[index];
                    validity = receptionRefractionCurrent(batch, prepared, snapshot) ? ReceptionValidity.CURRENT : ReceptionValidity.INVALID;
                    if (validity == ReceptionValidity.CURRENT) {
                        var split = batch.splitReflectionEntries == null ? null : batch.splitReflectionEntries[index];
                        if (split == null || split.captures().isEmpty()) validity = receptionValidity(prepared, snapshot, capture, batch.refraction);
                        else if (prepared.motion() == null && !snapshot.hasCapturedShips() && !split.hasCapturedShips()) {
                            validity = receptionValidity(prepared, snapshot, null, batch.refraction);
                            if (validity == ReceptionValidity.CURRENT) for (var region : split.captures()) {
                                if (!region.current(reflectionGeometry)) {
                                    validity = ReceptionValidity.INVALID;
                                    recordProbeInvalidationReason(request.receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.MATERIAL);
                                    break;
                                }
                            }
                        } else for (var region : split.captures()) {
                            validity = receptionValidity(prepared, snapshot, region, batch.refraction);
                            if (validity != ReceptionValidity.CURRENT) break;
                        }
                    }
                } catch (RuntimeException exception) {
                    LOGGER.warn("Parallel reception validation failed; scheduling retry", exception);
                    batch.nextReceiver++;
                    retryReception(request);
                    continue;
                } finally {
                    long elapsed = System.nanoTime() - validationStart;
                    receptionValidationNanos += elapsed;
                    receptionMaxSingleValidationNanos = Math.max(receptionMaxSingleValidationNanos, elapsed);
                }

                if (validity != ReceptionValidity.CURRENT || batch.invalidReceivers.get(index) != 0) {
                    batch.nextReceiver++;
                    if (validity == ReceptionValidity.CURRENT) recordProbeInvalidationReason(request.receiver(), FrequencyEngineDiagnostics.ProbeTracking.InvalidationReason.WORKER_INVALID);
                    retryReception(request, true, validity == ReceptionValidity.EXPIRED ? prepared : null);
                    continue;
                }

                batch.nextDeliverySlot = from;
            }

            if (request.batchConsumer() != null) {
                if (System.nanoTime() >= workDeadline) {
                    batch.nextDeliverySlot = -1;
                    break;
                }

                long deliveryStart = System.nanoTime();
                activeQueries++;

                try {
                    request.batchConsumer().accept(Objects.requireNonNull(batch.preparedViews[index], "Missing prepared reception view"));
                } catch (RuntimeException exception) {
                    LOGGER.error("Reception batch callback failed", exception);
                } finally {
                    activeQueries--;

                    long elapsed = System.nanoTime() - deliveryStart;
                    receptionDeliveryNanos += elapsed;
                    receptionMaxSingleDeliveryNanos = Math.max(receptionMaxSingleDeliveryNanos, elapsed);

                    batch.nextDeliverySlot = -1;
                    batch.nextReceiver++;
                    recordReceptionDelivery(prepared);
                    completeReceptionRequest(request);
                }

                continue;
            }

            long deliveryStart = System.nanoTime();
            activeQueries++;

            try {
                while (batch.nextDeliverySlot < to && System.nanoTime() < workDeadline) {
                    int slot = batch.nextDeliverySlot++;
                    ParallelCandidate candidate = prepared.candidates().get(slot - from);
                    if (batch.receivedWaves != null && batch.receivedWaves[slot] != null && !batch.receivedWaves[slot].matched()) continue;

                    double amplitude = batch.amplitudes[slot];
                    double travelTime = batch.travelTimes[slot];

                    try {
                        double phase = batch.receivedPhases == null ? Double.NaN : batch.receivedPhases[slot];
                        if (Double.isNaN(phase)) phase = receivedPhase(candidate.signal(), amplitude, travelTime);
                        request.consumer().accept(candidate.emitter(), candidate.signal(), candidate.distanceSquared(), amplitude, travelTime, phase);
                    } catch (RuntimeException exception) {
                        LOGGER.error("Reception callback failed", exception);
                    }
                }
            } finally {
                activeQueries--;

                long elapsed = System.nanoTime() - deliveryStart;
                receptionDeliveryNanos += elapsed;
                receptionMaxSingleDeliveryNanos = Math.max(receptionMaxSingleDeliveryNanos, elapsed);
            }

            if (batch.nextDeliverySlot < to) {
                if (batch.nextDeliverySlot == from) batch.nextDeliverySlot = -1;
                break;
            }

            batch.nextDeliverySlot = -1;
            batch.nextReceiver++;
            recordReceptionDelivery(prepared);
            completeReceptionRequest(request);
        }
    }

    private void deliverSynchronousReception(long workDeadline) {
        while (!syncReception.isEmpty() && System.nanoTime() < workDeadline) {
            ReceptionRequest request = syncReception.removeFirst();
            if (receivers.get(request.receiver()) != request.registration()) {
                completeReceptionRequest(request);
                continue;
            }

            long syncStart = System.nanoTime();
            boolean delivered = false;

            try {
                if (request.batchConsumer() == null) {
                    forEachReceivedInRange(request.receiver(), request.range(), request.consumer());
                } else {
                    FrequencyReceiver receiver = request.receiver();
                    Vec3 position = FrequencySpace.worldPosition(level, Objects.requireNonNull(receiver.position()));
                    double frequency = receiver.tunedFrequencyHz();
                    double bandwidth = receiverBandwidth(receiver);
                    double skirt = receiverSkirt(receiver);
                    FrequencyReceptionRequirements requirements = FrequencyReceptionRequirements.capture(receiver, bandwidth, skirt);
                    List<FrequencyReceptionBatch.Candidate> candidates = new ArrayList<>();
                    DoubleArrayList amplitudes = new DoubleArrayList();
                    DoubleArrayList travelTimes = new DoubleArrayList();
                    DoubleArrayList phases = new DoubleArrayList();
                    List<FrequencySpectralReception.Wave> waves = new ArrayList<>();

                    var previousRaw = rawSync;
                    IdentityHashMap<FrequencyEmitter, SyncRaw> observed = request.batchConsumer() instanceof FrequencyReceptionBatchConsumer.Raw ? new IdentityHashMap<>() : null;
                    rawSync = observed;
                    try {
                        forEachWaveInRange(request.receiver(), request.range(), (emitter, signal, distanceSquared, amplitude, travelTime, receivedPhase, wave) -> {
                            candidates.add(new DirectBatchCandidate(emitter, signal, distanceSquared));
                            amplitudes.add(amplitude);
                            travelTimes.add(travelTime);
                            phases.add(receivedPhase);
                            waves.add(wave);
                        });

                    } finally {
                        rawSync = previousRaw;
                    }
                    RawWaveTrace.Snapshot[] rawPaths = observed == null ? null : new RawWaveTrace.Snapshot[candidates.size()];
                    if (observed != null) for (int i = 0; i < candidates.size(); i++) {
                        var candidate = candidates.get(i);
                        var raw = observed.get(candidate.emitter());
                        if (raw == null) continue;
                        candidates.set(i, new RawDirectBatchCandidate(candidate.emitter(), candidate.signal(), candidate.distanceSquared(), raw.source()));
                        rawPaths[i] = raw.snapshot();
                        position = raw.receiver();
                    }
                    request.batchConsumer().accept(new FrequencyReceptionBatch(receiver, level.getGameTime(), position, frequency, bandwidth, skirt, requirements, List.copyOf(candidates), amplitudes.toDoubleArray(), travelTimes.toDoubleArray(), phases.toDoubleArray(), waves.toArray(FrequencySpectralReception.Wave[]::new), 0, rawPaths));
                }
                delivered = true;
            } catch (RuntimeException exception) {
                LOGGER.error("Deferred synchronous reception failed", exception);
            } finally {
                long elapsed = System.nanoTime() - syncStart;
                receptionSyncNanos += elapsed;
                receptionMaxSingleSyncNanos = Math.max(receptionMaxSingleSyncNanos, elapsed);

                if (delivered) completeReceptionRequest(request);
                else discardReceptionRequest(request);
            }
        }
    }

    void processCompletedReceptionBatches() {
        checkRunning();

        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Reception completion requires the server thread");
        }

        if (receptionProcessing) return;
        long gameTick = level.getGameTime();
        receptionObservedGameTick = gameTick;
        if (gameTick != receptionBudgetTick) {
            receptionBudgetTick = gameTick;
            receptionBudgetSpentNanos = 0L;
            receptionWakeupsBlocked = false;
        }

        boolean hadWork = hasReceptionWork();
        if (!hadWork) return;
        long remaining = RECEPTION_TICK_BUDGET_NS - receptionBudgetSpentNanos;

        if (remaining <= RECEPTION_BUDGET_HEADROOM_NS) {
            receptionWakeupsBlocked = true;
            recordReceptionBudgetDeferral();
            return;
        }

        long tickStart = System.nanoTime();
        if (receptionRoundTiming && hadWork && receptionRoundFirstProcessNanos == 0L) receptionRoundFirstProcessNanos = tickStart;
        long deadline = tickStart + remaining;
        long workDeadline = deadline - RECEPTION_BUDGET_HEADROOM_NS;
        long prepareBefore = receptionPrepareNanos;
        long snapshotBefore = receptionSnapshotNanos;
        long validationBefore = receptionValidationNanos;
        long deliveryBefore = receptionDeliveryNanos;
        long syncBefore = receptionSyncNanos;
        var budgetWindow = receptionBudgetWindow;
        long dispatchBefore = receptionDispatchNanos;
        long reflectionBefore = receptionReflectionCaptureNanos;
        long collectBefore = receptionFrameCollectNanos;
        long inputBefore = receptionInputBuildNanos;
        long boundsBefore = receptionDenseBoundsNanos;
        long cpuBefore = budgetWindow == null ? -1L : budgetWindow.cpuTime();

        boolean continuation = false;
        receptionProcessing = true;
        try {
            continuation = receptionPump.process(tickStart, workDeadline, FrequencyMaterialConfig.workerThreads() > 0);
        } finally {
            long elapsed = System.nanoTime() - tickStart;
            if (hadWork) {
                if (receptionTelemetryTick != gameTick) {
                    receptionTelemetryTick = gameTick;
                    receptionTelemetrySlot = receptionActiveTickCount++ % receptionActiveTickNanos.length;
                    receptionActiveTickNanos[receptionTelemetrySlot] = 0L;

                    receptionTelemetryPrepareStart = prepareBefore;
                    receptionTelemetrySnapshotStart = snapshotBefore;
                    receptionTelemetryValidationStart = validationBefore;
                    receptionTelemetryDeliveryStart = deliveryBefore;
                    receptionTelemetrySyncStart = syncBefore;
                }

                long previous = receptionActiveTickNanos[receptionTelemetrySlot];
                long total = previous + elapsed;

                receptionActiveTickNanos[receptionTelemetrySlot] = total;

                if (previous <= RECEPTION_TICK_BUDGET_NS && total > RECEPTION_TICK_BUDGET_NS) {
                    receptionOverBudgetTicks++;
                }

                if (total > receptionMaxTickNanos) {
                    receptionMaxTickNanos = total;
                    receptionWorstTickPrepareNanos = receptionPrepareNanos - receptionTelemetryPrepareStart;
                    receptionWorstTickSnapshotNanos = receptionSnapshotNanos - receptionTelemetrySnapshotStart;
                    receptionWorstTickValidationNanos = receptionValidationNanos - receptionTelemetryValidationStart;
                    receptionWorstTickDeliveryNanos = receptionDeliveryNanos - receptionTelemetryDeliveryStart;
                    receptionWorstTickSyncNanos = receptionSyncNanos - receptionTelemetrySyncStart;
                    long measured = receptionWorstTickPrepareNanos + receptionWorstTickSnapshotNanos + receptionWorstTickValidationNanos + receptionWorstTickDeliveryNanos + receptionWorstTickSyncNanos;
                    receptionWorstTickOtherNanos = Math.max(0L, total - measured);
                }
            }
            long charged = System.nanoTime() - tickStart;
            receptionBudgetSpentNanos += charged;
            receptionMainProcessingNanos += charged;
            if (budgetWindow != null && budgetWindow == receptionBudgetWindow) {
                long cpuAfter = budgetWindow.cpuTime();
                budgetWindow.record(gameTick, receptionBudgetSpentNanos, RECEPTION_TICK_BUDGET_NS, receptionPrepareNanos - prepareBefore, receptionSnapshotNanos - snapshotBefore, receptionValidationNanos - validationBefore, receptionDeliveryNanos - deliveryBefore, receptionSyncNanos - syncBefore, receptionDispatchNanos - dispatchBefore, receptionReflectionCaptureNanos - reflectionBefore, receptionFrameCollectNanos - collectBefore, receptionInputBuildNanos - inputBefore, receptionDenseBoundsNanos - boundsBefore, cpuBefore >= 0L && cpuAfter >= cpuBefore ? cpuAfter - cpuBefore : -1L);
            }
            if (receptionRoundTiming) receptionRoundPeakBudgetNanos = Math.max(receptionRoundPeakBudgetNanos, receptionBudgetSpentNanos);
            if (receptionBudgetSpentNanos + RECEPTION_BUDGET_HEADROOM_NS >= RECEPTION_TICK_BUDGET_NS) {
                receptionWakeupsBlocked = true;
                if (hasReceptionWork()) recordReceptionBudgetDeferral();
            }
            receptionProcessing = false;
        }
        if (continuation && !receptionWakeupsBlocked) scheduleReceptionWakeup(true);
    }

    record ReceptionWakeupDiagnostics(long blockedCompletionSignals, long coalescedWakeups, long budgetDeferrals, long readyBudgetDeferrals, long wakeupRuns, long wakeupQueueNanos) {
        ReceptionWakeupDiagnostics since(ReceptionWakeupDiagnostics before) {
            return new ReceptionWakeupDiagnostics(blockedCompletionSignals - before.blockedCompletionSignals, coalescedWakeups - before.coalescedWakeups, budgetDeferrals - before.budgetDeferrals, readyBudgetDeferrals - before.readyBudgetDeferrals, wakeupRuns - before.wakeupRuns, wakeupQueueNanos - before.wakeupQueueNanos);
        }

        String summary() {
            return String.format(Locale.ROOT, "blockedCompletionSignals=%d coalescedWakeups=%d budgetDeferrals=%d publishedOrReadyBudgetDeferrals=%d wakeupRuns=%d avgWakeupQueueMs=%.3f", blockedCompletionSignals, coalescedWakeups, budgetDeferrals, readyBudgetDeferrals, wakeupRuns, wakeupRuns == 0L ? 0.0 : wakeupQueueNanos * 1.0e-6 / wakeupRuns);
        }
    }

    ReceptionWakeupDiagnostics receptionWakeupDiagnostics() {
        return new ReceptionWakeupDiagnostics(receptionBlockedCompletionSignals.sum(), receptionCoalescedWakeups.sum(), receptionBudgetDeferrals, receptionReadyBudgetDeferrals, receptionWakeupRuns, receptionWakeupQueueNanos);
    }

    record ReceptionMainBreakdown(long main, long dispatch, long prepare, long snapshot, long reflectionCapture, long frameCollect, long validation, long delivery, long sync, long workerViews, long viewCount, long peakBudget, long deliveryEstimate) {
        ReceptionMainBreakdown since(ReceptionMainBreakdown before) {
            return new ReceptionMainBreakdown(main - before.main, dispatch - before.dispatch, prepare - before.prepare, snapshot - before.snapshot, reflectionCapture - before.reflectionCapture, frameCollect - before.frameCollect, validation - before.validation, delivery - before.delivery, sync - before.sync, workerViews - before.workerViews, viewCount - before.viewCount, peakBudget, deliveryEstimate);
        }

        String summary() {
            long other = Math.max(0L, main - dispatch - frameCollect - validation - delivery - sync);
            return String.format(Locale.ROOT, "mainMs=%.3f dispatchMs=%.3f prepareMs=%.3f snapshotMs=%.3f reflectionCaptureMs=%.3f frameCollectMs=%.3f validationMs=%.3f deliveryMs=%.3f synchronousMs=%.3f otherMs=%.3f peakTickBudgetMs=%.3f workerViewMs=%.3f workerViews=%d deliveryEstimateUs=%.3f", main * 1.0e-6, dispatch * 1.0e-6, prepare * 1.0e-6, snapshot * 1.0e-6, reflectionCapture * 1.0e-6, frameCollect * 1.0e-6, validation * 1.0e-6, delivery * 1.0e-6, sync * 1.0e-6, other * 1.0e-6, peakBudget * 1.0e-6, workerViews * 1.0e-6, viewCount, deliveryEstimate * 1.0e-3);
        }
    }

    ReceptionMainBreakdown receptionMainBreakdown() {
        return new ReceptionMainBreakdown(receptionMainProcessingNanos, receptionDispatchNanos, receptionPrepareNanos, receptionSnapshotNanos, receptionReflectionCaptureNanos, receptionFrameCollectNanos, receptionValidationNanos, receptionDeliveryNanos, receptionSyncNanos, receptionWorkerViewNanos, receptionWorkerPreparedViews, receptionRoundPeakBudgetNanos, receptionPump.deliveryEstimateNanos());
    }

    void beginReceptionRoundTiming() {
        receptionRoundTiming = true;
        receptionRoundPeakBudgetNanos = 0L;
        receptionRoundFirstProcessNanos = receptionRoundFirstDispatchNanos = receptionRoundLastDispatchNanos = 0L;
        receptionRoundBatches = receptionRoundTasks = receptionRoundShipBatches = receptionRoundShipTasks = 0;
        receptionRoundShipPairs = 0L;
        if (receptionFrameQueue != null) receptionFrameQueue.enableWorkerDiagnostics();
    }

    String receptionRoundWorkerDistribution() {
        return "batches=" + receptionRoundBatches + " tasks=" + receptionRoundTasks + " shipBatches=" + receptionRoundShipBatches + " shipTasks=" + receptionRoundShipTasks + " shipPairs=" + receptionRoundShipPairs + " " + receptionWorkerDiagnostics();
    }

    record ReceptionRoundTiming(long firstProcessNanos, long firstDispatchNanos, long lastDispatchNanos, int submissionWakeups, int completionWakeups) {}

    ReceptionRoundTiming receptionRoundTiming() {
        return new ReceptionRoundTiming(receptionRoundFirstProcessNanos, receptionRoundFirstDispatchNanos, receptionRoundLastDispatchNanos, receptionSubmissionWakeups, receptionCompletionWakeups);
    }

    record DenseReceptionDiagnostics(int eligibleBatches, int blockedLive, int blockedPartial, int blockedShips, int blockedRevision, long fastReceivers, long fastPaths, double boundsMs, double inputsMs) {}
    DenseReceptionDiagnostics denseReceptionDiagnostics() {
        checkRunning();

        return new DenseReceptionDiagnostics(receptionDenseEligibleBatches, receptionDenseBlockedLiveBatches, receptionDenseBlockedPartialBatches, receptionDenseBlockedShipBatches, receptionDenseBlockedRevisionBatches, receptionDenseFastReceivers, receptionDenseFastPaths, receptionDenseBoundsNanos * 1.0e-6, receptionInputBuildNanos * 1.0e-6);
    }

    record ReceptionTimings(double prepareMs, double snapshotMs, double validationMs, double deliveryMs, double synchronousMs, double workerThreadRunMs, double p95ActiveTickMs, double maxActiveTickMs, int activeTicks, int adaptiveSyncRequests, double materialValidationMs, double emitterValidationMs, double snapshotPathsMs, double snapshotWorldMs) {}

    ReceptionTimings receptionTimings() {
        checkRunning();

        int size = Math.min(receptionActiveTickCount, receptionActiveTickNanos.length);
        long[] sorted = Arrays.copyOf(receptionActiveTickNanos, size);
        Arrays.sort(sorted);
        long p95 = size == 0 ? 0L : sorted[(int) Math.ceil(size * 0.95) - 1];

        return new ReceptionTimings(receptionPrepareNanos * 1.0e-6, receptionSnapshotNanos * 1.0e-6, receptionValidationNanos * 1.0e-6, receptionDeliveryNanos * 1.0e-6, receptionSyncNanos * 1.0e-6, receptionWorkerNanos * 1.0e-6, p95 * 1.0e-6, receptionMaxTickNanos * 1.0e-6, size, adaptiveSyncRequests, receptionMaterialValidationNanos * 1.0e-6, receptionEmitterValidationNanos * 1.0e-6, receptionSnapshotPathsNanos * 1.0e-6, receptionSnapshotWorldNanos * 1.0e-6);
    }

    long exhaustedReflectionRequests() { return receptionExhaustedReflectionRequests; }

    void useMotionExpiryForDiagnostic(boolean enabled) {
        checkRunning();
        cancelExpiredMotion = enabled;
    }

    String receptionMotionExpirySummary() {
        checkRunning();
        return "movingReflectionBatches=" + receptionMovingReflectionBatches + " eligibleBatches=" + receptionMotionExpiryEligibleBatches
                + " expiredBatches=" + receptionMotionExpiredBatches + " skippedPairs=" + receptionMotionSkippedPairs;
    }

    record ReceptionFreshnessDiagnostics(long deliveredQueries, double averageCaptureToDeliveryMs, double maxCaptureToDeliveryMs, double averageAgeTicks, long maxAgeTicks, long supersededRequests, long staleRetries, long obsoleteRetriesAvoided) {}

    ReceptionFreshnessDiagnostics receptionFreshnessDiagnostics() {
        checkRunning();
        long count = receptionDeliveredQueries;
        return new ReceptionFreshnessDiagnostics(count, count == 0L ? 0.0 : receptionCaptureToDeliveryNanos * 1.0e-6 / count, receptionMaxCaptureToDeliveryNanos * 1.0e-6, count == 0L ? 0.0 : (double) receptionTotalResultAgeTicks / count, receptionMaxResultAgeTicks, receptionSupersededRequests, receptionStaleRetries, receptionObsoleteRetriesAvoided);
    }

    record ReceptionSchedulerDiagnostics(int headBlockedTicks, int readyBehindHeadTicks, int peakReadyBehindHead, int overBudgetTicks, double worstTickPrepareMs, double worstTickSnapshotMs, double worstTickValidationMs, double worstTickDeliveryMs, double worstTickSyncMs, double worstTickOtherMs, double maxSingleValidationMs, double maxSingleDeliveryMs, double maxSingleSyncMs) {}
    ReceptionSchedulerDiagnostics receptionSchedulerDiagnostics() {
        checkRunning();

        return new ReceptionSchedulerDiagnostics(receptionHeadBlockedTicks, receptionReadyBehindHeadTicks, receptionPeakReadyBehindHead, receptionOverBudgetTicks, receptionWorstTickPrepareNanos * 1.0e-6, receptionWorstTickSnapshotNanos * 1.0e-6, receptionWorstTickValidationNanos * 1.0e-6, receptionWorstTickDeliveryNanos * 1.0e-6, receptionWorstTickSyncNanos * 1.0e-6, receptionWorstTickOtherNanos * 1.0e-6, receptionMaxSingleValidationNanos * 1.0e-6, receptionMaxSingleDeliveryNanos * 1.0e-6, receptionMaxSingleSyncNanos * 1.0e-6);
    }

    void enableReceptionCpuProfiling() {
        checkRunning();

        ThreadMXBean bean = ManagementFactory.getThreadMXBean();

        if (!bean.isCurrentThreadCpuTimeSupported()) {
            return;
        }

        if (!bean.isThreadCpuTimeEnabled()) {
            try {
                bean.setThreadCpuTimeEnabled(true);
            } catch (SecurityException | UnsupportedOperationException exception) {
                return;
            }
        }

        receptionCpuBean = bean;
    }

    void enableReceptionWorkerDiagnostics() {
        checkRunning();
        receptionFrames().enableWorkerDiagnostics();
        if (receptionOrderDiagnostics == null) receptionOrderDiagnostics = new ReceptionOrderDiagnostics();
    }

    String receptionOrderSummary() {
        checkRunning();
        return receptionOrderDiagnostics == null ? "disabled" : receptionOrderDiagnostics.orderSummary();
    }

    void enableReceptionReflectionStageProfiling() {
        checkRunning();
        if (receptionOrderDiagnostics == null) receptionOrderDiagnostics = new ReceptionOrderDiagnostics();
        receptionOrderDiagnostics.workerStagesEnabled = true;
    }

    String receptionReflectionStageSummary() {
        checkRunning();
        return receptionOrderDiagnostics == null ? "disabled" : receptionOrderDiagnostics.stageSummary();
    }

    void useStationaryReflectionCacheForDiagnostic(boolean enabled) {
        checkRunning();
        reflectionGeometry.useStationaryPaths(enabled);
    }

    void useReflectionGeometryTraceForDiagnostic(boolean enabled) {
        checkRunning();
        reflectionGeometry.useReflectionGeometryTrace(enabled);
    }

    com.krimzik.spectra.math.StationaryReflectionCache.Stats stationaryReflectionCacheStats() {
        checkRunning();
        return reflectionGeometry.stationaryPathStats();
    }

    String jointPathCacheSummary() {
        checkRunning();
        return reflectionGeometry.jointPathSummary();
    }

    String shipReflectionGeometrySummary() {
        checkRunning();
        return reflectionGeometry.shipPreparationSummary();
    }

    String receptionReflectionCacheSummary() {
        checkRunning();
        return receptionOrderDiagnostics == null ? "disabled" : receptionOrderDiagnostics.cacheSummary();
    }

    String receptionInvalidationSummary() {
        checkRunning();
        return receptionOrderDiagnostics == null ? "disabled" : receptionOrderDiagnostics.invalidationSummary();
    }

    String receptionWorkerDiagnostics() {
        checkRunning();
        return receptionFrameQueue == null ? "disabled" : receptionFrameQueue.workerDiagnostics();
    }

    double receptionWorkerCpuMs() {
        checkRunning();

        return receptionCpuBean == null || receptionWorkerCpuSamples == 0L ? Double.NaN : receptionWorkerCpuNanos * 1.0e-6;
    }

    long receptionLastWorkerCompletionNanos() {
        checkRunning();
        return receptionLastWorkerCompletionNanos;
    }

    double receptionMainProcessingMs() {
        checkRunning();
        return receptionMainProcessingNanos * 1.0e-6;
    }

    void enableReceptionPathSampling() {
        checkRunning();
        receptionPathSamples = new ReceptionPathSamples();
        receptionWorkerSamples = new ReceptionWorkerSamples();
    }

    String receptionPathSamplesSummary() {
        checkRunning();
        return receptionPathSamples == null ? "disabled" : receptionPathSamples.summary();
    }

    String sharedEmitterFrameSummary() {
        checkRunning();
        return "receivers=" + receptionSharedFrameReceivers + " paths=" + receptionSharedFramePaths;
    }

    void useReceiverMajorForDiagnostic() {
        checkRunning();
        diagnosticReceiverMajor = true;
    }

    void useJointReceptionBatchForDiagnostic(boolean enabled, boolean diffraction) {
        checkRunning();
        diagnosticDisableJointBatch = !enabled;
        diagnosticDisableJointDiffractionBatch = !diffraction;
    }

    void useReceiverGroupsForDiagnostic(boolean enabled, boolean hierarchical) {
        checkRunning();
        diagnosticDisableReceiverGroups = !enabled;
        diagnosticFlatReceiverGroups = !hierarchical;
    }

    FrequencyEngineDiagnostics.PipelineState receptionPipelineState() {
        checkRunning();
        return new FrequencyEngineDiagnostics.PipelineState(receptionBatchProfileCount, receptionBatchProfilePairs, receptionBatchProfileReceivers, receptionBatchPreparationNanos, receptionBatchQueueNanos, receptionBatchComputeNanos, receptionBatchReadyNanos, receptionWorkerNanos, receptionMainProcessingNanos, receptionBudgetDeferrals, receptionMotionExpiredBatches, receptionMotionSkippedPairs, receptionExhaustedReflectionRequests, receptionReusedPairs, receptionSharedReceiverPairs);
    }

    String receptionWorkerPipelineSummary() {
        checkRunning();

        double inverse = 1.0e-6 / Math.max(1, receptionBatchProfileCount);
        double parallelism = receptionWorkerNanos / (double) Math.max(1L, receptionBatchComputeNanos);

        return String.format(Locale.ROOT, "batches=%d avgQueueMs=%.3f avgComputeSpanMs=%.3f avgReadyWaitMs=%.3f avgBatchLatencyMs=%.3f maxReadyWaitMs=%.3f effectiveWorkersPerBatch=%.2f  completionWakeups=%d submissionWakeups=%d sourceMajorBatches=%d sourceMajorPairs=%d", receptionBatchProfileCount, receptionBatchQueueNanos * inverse, receptionBatchComputeNanos * inverse, receptionBatchReadyNanos * inverse, receptionBatchLatencyNanos * inverse, receptionBatchMaxReadyNanos * 1.0e-6, parallelism, receptionCompletionWakeups, receptionSubmissionWakeups, receptionSourceMajorBatches, receptionSourceMajorPairs);
    }

    String receptionWorkerSamplesSummary() {
        checkRunning();
        return receptionWorkerSamples == null ? "disabled" : receptionWorkerSamples.summary();
    }

    void shutdown() {
        if (stopped) return;

        receptionWakeupsBlocked = true;
        if (receptionFrameQueue != null) {
            receptionFrameQueue.shutdown();
            receptionFrameQueue = null;
        }

        stopped = true;
        if (sableObserverCleanup != null) {
            sableObserverCleanup.run();
            sableObserverCleanup = null;
        }

        if (structureProviders != null) {
            structureProviders.close();
            structureProviders = null;
        }

        reflectionGeometry.invalidate(level);
        if (visualReflectionGeometry != null) {
            visualReflectionGeometry.invalidate(level);
            visualReflectionGeometry = null;
        }

        activeReception.clear();
        receptionProbeTracking = null;
        receptionBudgetWindow = null;
        receptionQueue.clear();
        stagedReception.clear();
        assemblingReception.clear();
        assemblingReceptionItems = 0;
        syncReception.clear();
        pathAttenuation.clearCachedPaths();
        interferenceWorkspaces.clear();
        emitters.clear();
        for (ReceiverRegistration registration : receivers.values()) {
            registration.activeReceptionRequest = null;

            if (registration.waitingReceptionRequests != null) {
                registration.waitingReceptionRequests.clear();
            }

            registration.repeatedReception = false;
        }

        receptionWaitingRequests = 0;
        receivers.clear();
        subscribedReceiverCount = 0;
        receiverSubscriptionIndex.clear();
        receiverLiveFallbackIndex.clear();
        receiverSpatialIndex.clear();
        pendingReceiverSpatialRefreshes.clear();
        byFrequency.clear();
        liveByFrequency.clear();
        broadbandEmitters.clear();
        emitterBandwidths.clear();
        fixedEmitterSpatialIndex.clear();
        fixedEmitterPositions.clear();
        emitterMotionSamples.clear();
        entityEmitterOwners.clear();
        movingEmitters.clear();
        chunkRegistrations.clear();
        entityRegistrations.clear();
        receiverOwnerPositions.clear();
        sublevelRegistrations.clear();
        sublevelReceiverRegistrations.clear();
    }

    private static final class FrequencyBucket {
        private FrequencyEmitter single;
        private FrequencyEmitter[] shared;
        private IdentityHashMap<FrequencyEmitter, Integer> indices;
        private int size;

        private FrequencyEmitter get(int index) {
            return shared == null ? single : shared[index];
        }

        private void add(FrequencyEmitter emitter) {
            if (size == 0) {
                single = emitter;
                size = 1;
                return;
            }

            if (size == 1) {
                if (single == emitter) return;

                shared = new FrequencyEmitter[4];
                shared[0] = single;
                shared[1] = emitter;

                indices = new IdentityHashMap<>(4);
                indices.put(single, 0);
                indices.put(emitter, 1);

                single = null;
                size = 2;
                return;
            }

            if (indices.containsKey(emitter)) return;

            if (size == shared.length) {
                shared = Arrays.copyOf(shared, shared.length * 2);
            }

            indices.put(emitter, size);
            shared[size++] = emitter;
        }

        private boolean remove(FrequencyEmitter emitter) {
            if (size == 0) return false;
            if (size == 1) {
                if (single != emitter) return false;

                single = null;
                size = 0;
                return true;
            }

            Integer index = indices.remove(emitter);
            if (index == null) return false;

            int last = --size;
            if (index != last) {
                FrequencyEmitter moved = shared[last];
                shared[index] = moved;
                indices.put(moved, index);
            }

            shared[last] = null;
            if (size == 1) {
                single = shared[0];
                shared = null;
                indices = null;
            }

            return true;
        }
    }

    private void addToLiveIndex(FrequencyEmitter emitter, double frequency) {
        liveByFrequency.computeIfAbsent(frequency, unused -> new FrequencyBucket()).add(emitter);
    }

    private void removeFromLiveIndex(FrequencyEmitter emitter, double frequency) {
        FrequencyBucket bucket = liveByFrequency.get(frequency);

        if (bucket != null && bucket.remove(emitter) && bucket.size == 0) {
            liveByFrequency.remove(frequency);
        }
    }

    private void addToIndex(FrequencyEmitter emitter, double frequency) {
        byFrequency.computeIfAbsent(frequency, unused -> new FrequencyBucket()).add(emitter);
    }

    private void removeFromIndex(FrequencyEmitter emitter, double frequency) {
        FrequencyBucket bucket = byFrequency.get(frequency);

        if (bucket != null && bucket.remove(emitter) && bucket.size == 0) {
            byFrequency.remove(frequency);
        }
    }

    static final class InterferenceAccumulator {
        private long endTick;
        private double halfWindowSeconds;

        InterferenceAccumulator() {
            this(0L, 0.0);
        }

        InterferenceAccumulator(long endTick, double windowSeconds) {
            this.endTick = endTick;
            this.halfWindowSeconds = windowSeconds * 0.5;
        }

        void reset(long endTick, double windowSeconds) {
            this.endTick = endTick;
            this.halfWindowSeconds = windowSeconds * 0.5;

            primaryFrequency = Double.NaN;
            primaryReal = 0.0;
            primaryImaginary = 0.0;
            primaryWindowPhaseShift = 0.0;
            broadbandMeanSquare = 0.0;
            additionalCount = 0;

            if (additionalIndices != null) {
                additionalIndices.clear();
            }

            invalidateDualTreeGeometry();
        }

        private double primaryFrequency = Double.NaN;
        private double primaryReal;
        private double primaryImaginary;
        private double primaryWindowPhaseShift;
        private double broadbandMeanSquare;
        private Double2IntOpenHashMap additionalIndices;
        private double[] additionalCarriers;
        private int additionalCount;
        private double[] exactTrigScratch;
        private SortedCarriers cachedDualCarriers;
        private FiniteWindowDualTree cachedDualTree;
        private int[] cachedDualOffsets;

        private boolean cachedDualGeometryDirty = true;
        private boolean cachedDualValuesDirty = true;

        private void invalidateDualTreeGeometry() {
            cachedDualGeometryDirty = true;
            cachedDualValuesDirty = true;
        }

        private boolean refreshCachedDualOffsets() {
            if (cachedDualCarriers == null || cachedDualTree == null || cachedDualOffsets == null || cachedDualOffsets.length != additionalCount + 1) {
                return false;
            }

            double[] frequencies = cachedDualCarriers.frequencies();
            for (int i = 0; i < frequencies.length; i++) {
                double hz = frequencies[i];
                if (hz == primaryFrequency) {
                    cachedDualOffsets[i] = -1;
                    continue;
                }

                if (additionalIndices == null) {
                    return false;
                }

                int offset = additionalIndices.get(hz);
                if (offset < 0) {
                    return false;
                }

                cachedDualOffsets[i] = offset;
            }

            return true;
        }

        void add(FrequencySignal signal, double receivedAmplitude, double travelTimeSeconds) {
            addPhaseAtTick(signal, receivedAmplitude, signal.phaseRadians(), travelTimeSeconds);
        }

        void addReceivedPhase(FrequencySignal signal, double receivedAmplitude, double phaseRadians) {
            addPhaseAtTick(signal, receivedAmplitude, phaseRadians, 0.0);
        }

        void addWave(FrequencySignal signal, double amplitude, double phase, FrequencySpectralReception.Wave wave) {
            if (signal.bandwidthHz() > 0.0) {
                broadbandMeanSquare = Math.fma(amplitude * 0.5, amplitude, broadbandMeanSquare);
                return;
            }

            if (wave == null || !Double.isFinite(amplitude)) {
                addReceivedPhase(signal, amplitude, phase);
                return;
            }
            var components = wave.components();
            for (int i = 0; i < components.size(); i++) addPhaseAtTick(components.frequency(i), components.amplitude(i), components.phase(i), 0.0);
        }

        private void addPhaseAtTick(FrequencySignal signal, double receivedAmplitude, double phaseRadians, double delay) {
            addPhaseAtTick(signal.frequencyHz(), receivedAmplitude, phaseRadians, delay);
        }

        private void addPhaseAtTick(double frequency, double receivedAmplitude, double phaseRadians, double delay) {
            if (receivedAmplitude == 0.0) {
                return;
            }

            cachedDualValuesDirty = true;

            if (Double.isNaN(primaryFrequency)) {
                primaryFrequency = frequency;
                invalidateDualTreeGeometry();

                if (halfWindowSeconds > 0.0) {
                    primaryWindowPhaseShift = FrequencyMath.phaseAdvanceRadians(frequency, halfWindowSeconds);
                }
            }

            int index = -1;
            double windowPhaseShift;

            if (frequency == primaryFrequency) {
                windowPhaseShift = primaryWindowPhaseShift;
            } else {
                if (additionalIndices == null) {
                    additionalIndices = new Double2IntOpenHashMap(8);
                    additionalIndices.defaultReturnValue(-1);
                    additionalCarriers = new double[32];
                }

                index = additionalIndices.get(frequency);

                if (index < 0) {
                    index = additionalCount * 4;

                    if (index + 4 > additionalCarriers.length) {
                        additionalCarriers = Arrays.copyOf(additionalCarriers, additionalCarriers.length * 2);
                    }

                    additionalCarriers[index] = frequency;
                    additionalCarriers[index + 1] = 0.0;
                    additionalCarriers[index + 2] = 0.0;
                    additionalCarriers[index + 3] = halfWindowSeconds > 0.0 ? FrequencyMath.phaseAdvanceRadians(frequency, halfWindowSeconds) : 0.0;

                    additionalIndices.put(frequency, index);
                    additionalCount++;
                    invalidateDualTreeGeometry();
                }

                windowPhaseShift = additionalCarriers[index + 3];
            }

            double phase = Double.isFinite(phaseRadians) ? FrequencyMath.phaseAtTick(frequency, endTick, phaseRadians, delay) : Double.NaN;
            if (halfWindowSeconds > 0.0) {
                phase -= windowPhaseShift;
            }

            double real = receivedAmplitude * Math.cos(phase);
            double imaginary = receivedAmplitude * Math.sin(phase);

            if (index < 0) {
                primaryReal += real;
                primaryImaginary += imaginary;
                return;
            }

            additionalCarriers[index + 1] += real;
            additionalCarriers[index + 2] += imaginary;
        }

        record SortedCarriers(double[] frequencies, double[] real, double[] imaginary) {
        }

        SortedCarriers sortedCarriers() {
            if (Double.isNaN(primaryFrequency)) {
                return new SortedCarriers(new double[0], new double[0], new double[0]);
            }

            int count = additionalCount + 1;
            double[] frequencies = new double[count];
            double[] real = new double[count];
            double[] imaginary = new double[count];

            frequencies[0] = primaryFrequency;
            for (int i = 0; i < additionalCount; i++) {
                frequencies[i + 1] = additionalCarriers[i * 4];
            }

            Arrays.sort(frequencies);
            for (int i = 0; i < count; i++) {
                double hz = frequencies[i];
                if (hz == primaryFrequency) {
                    real[i] = primaryReal;
                    imaginary[i] = primaryImaginary;
                    continue;
                }

                int offset = additionalIndices.get(hz);
                if (offset < 0) {
                    throw new IllegalStateException("Missing frequency during carrier sorting");
                }

                real[i] = additionalCarriers[offset + 1];
                imaginary[i] = additionalCarriers[offset + 2];
            }

            return new SortedCarriers(frequencies, real, imaginary);
        }

        double meanSquareWindowDualTreeProbe(double windowSeconds) {
            if (!(windowSeconds > 0.0) || !Double.isFinite(windowSeconds)) {
                throw new IllegalArgumentException("Invalid observation window");
            }

            if (Double.doubleToLongBits(windowSeconds * 0.5) != Double.doubleToLongBits(halfWindowSeconds)) {
                throw new IllegalArgumentException("Observation window differs from accumulation window");
            }

            if (Double.isNaN(primaryFrequency)) {
                return 0.0;
            }

            if (additionalCount == 0) {
                return windowSelf(primaryFrequency, primaryReal, primaryImaginary, windowSeconds);
            }

            if (cachedDualTree == null || cachedDualGeometryDirty) {
                if (refreshCachedDualOffsets()) {
                    cachedDualValuesDirty = true;
                } else {
                    SortedCarriers carriers = sortedCarriers();
                    double[] frequencies = carriers.frequencies();

                    int[] offsets = new int[frequencies.length];
                    for (int i = 0; i < frequencies.length; i++) {
                        double hz = frequencies[i];
                        if (hz == primaryFrequency) {
                            offsets[i] = -1;
                        } else {
                            int offset = additionalIndices.get(hz);
                            if (offset < 0) {
                                throw new IllegalStateException("Missing carrier frequency");
                            }

                            offsets[i] = offset;
                        }
                    }

                    cachedDualCarriers = carriers;
                    cachedDualOffsets = offsets;
                    cachedDualTree = new FiniteWindowDualTree(frequencies);
                    cachedDualValuesDirty = false;
                }

                cachedDualGeometryDirty = false;
            }

            if (cachedDualValuesDirty) {
                double[] real = cachedDualCarriers.real();
                double[] imaginary = cachedDualCarriers.imaginary();

                for (int i = 0; i < cachedDualOffsets.length; i++) {
                    int offset = cachedDualOffsets[i];

                    if (offset == -1) {
                        real[i] = primaryReal;
                        imaginary[i] = primaryImaginary;
                    } else {
                        real[i] = additionalCarriers[offset + 1];
                        imaginary[i] = additionalCarriers[offset + 2];
                    }
                }

                cachedDualValuesDirty = false;
            }

            return cachedDualTree.meanSquare(cachedDualCarriers.real(), cachedDualCarriers.imaginary(), windowSeconds);
        }

        private double meanSquare() {
            double total = Math.fma(primaryReal, primaryReal, primaryImaginary * primaryImaginary);

            int limit = additionalCount * 4;

            for (int i = 0; i < limit; i += 4) {
                double real = additionalCarriers[i + 1];
                double imaginary = additionalCarriers[i + 2];

                total += Math.fma(real, real, imaginary * imaginary);
            }

            double result = 0.5 * total + broadbandMeanSquare;

            if (!Double.isFinite(result)) {
                throw new IllegalArgumentException("Received interference power overflow");
            }

            return result;
        }

        double meanSquareWindow(double windowSeconds) {
            double result = meanSquareWindowNarrowband(windowSeconds) + broadbandMeanSquare;
            if (!Double.isFinite(result)) throw new IllegalArgumentException("Finite-window interference overflow");
            return result;
        }

        private double meanSquareWindowNarrowband(double windowSeconds) {
            if (Double.isNaN(primaryFrequency)) return 0.0;
            if (additionalCount >= 63) {
                double step = additionalCarriers[0] - primaryFrequency;
                if (isExactIntegerFrequencyGrid(step)) {
                    return meanSquareIntegerFrequencyGrid(windowSeconds, step);
                }

                InterferenceAccumulator ordered = reorderedIntegerFrequencyGrid();

                if (ordered != null) {
                    double orderedStep = ordered.additionalCarriers[0] - ordered.primaryFrequency;
                    return ordered.meanSquareIntegerFrequencyGrid(windowSeconds, orderedStep);
                }
            }

            if (additionalCount >= 1_023 && windowSeconds > 0.0 && Double.isFinite(windowSeconds) && Double.doubleToLongBits(windowSeconds * 0.5) == Double.doubleToLongBits(halfWindowSeconds)) {
                return meanSquareWindowDualTreeProbe(windowSeconds);
            }

            double total = windowSelf(primaryFrequency, primaryReal, primaryImaginary, windowSeconds);

            if (additionalCount != 0) {
                int limit = additionalCount * 4;
                double halfWindow = windowSeconds * 0.5;
                boolean reusePhase = halfWindow == halfWindowSeconds;

                int requiredTrigLength = additionalCount * 2;
                if (exactTrigScratch == null || exactTrigScratch.length < requiredTrigLength) {
                    exactTrigScratch = new double[requiredTrigLength];
                }

                double[] trig = exactTrigScratch;
                for (int src = 0; src < limit; src += 4) {
                    double hz = additionalCarriers[src];
                    double real = additionalCarriers[src + 1];
                    double imaginary = additionalCarriers[src + 2];

                    double phase = Double.isFinite(hz * halfWindow) ? (reusePhase ? additionalCarriers[src + 3] : FrequencyMath.phaseAdvanceRadians(hz, halfWindow)) : Double.NaN;
                    int phaseOffset = src / 2;
                    trig[phaseOffset] = Math.sin(phase);
                    trig[phaseOffset + 1] = Math.cos(phase);

                    total += windowSelf(hz, real, imaginary, windowSeconds);
                }

                double primaryPhase = Double.isFinite(primaryFrequency * halfWindow) ? (reusePhase ? primaryWindowPhaseShift : FrequencyMath.phaseAdvanceRadians(primaryFrequency, halfWindow)) : Double.NaN;
                double sinPrimary = Math.sin(primaryPhase);
                double cosPrimary = Math.cos(primaryPhase);
                double piWindow = Math.PI * windowSeconds;

                for (int j = 0; j < limit; j += 4) {
                    total += windowCrossCached(primaryFrequency, primaryReal, primaryImaginary, sinPrimary, cosPrimary, additionalCarriers, j, trig, j / 2, windowSeconds, piWindow);
                }

                for (int i = 0; i < limit; i += 4) {
                    double frequencyA = additionalCarriers[i];
                    double realA = additionalCarriers[i + 1];
                    double imaginaryA = additionalCarriers[i + 2];

                    double sinA = trig[i / 2];
                    double cosA = trig[i / 2 + 1];

                    for (int j = i + 4; j < limit; j += 4) {
                        total += windowCrossCached(frequencyA, realA, imaginaryA, sinA, cosA, additionalCarriers, j, trig, j / 2, windowSeconds, piWindow);
                    }
                }
            }

            if (!Double.isFinite(total)) {
                throw new IllegalArgumentException("Finite-window interference overflow");
            }

            return Math.max(0.0, total);
        }

        private boolean isExactIntegerFrequencyGrid(double step) {
            if (!Double.isFinite(step) || step == 0.0 || step != Math.rint(step) || !Double.isFinite(primaryFrequency) || primaryFrequency != Math.rint(primaryFrequency) || primaryFrequency <= 0.0 || primaryFrequency > 0x1.0p51) {
                return false;
            }

            for (int i = 1; i <= additionalCount; i++) {
                double actual = additionalCarriers[(i - 1) * 4];

                if (actual <= 0.0 || actual > 0x1.0p51 || actual != primaryFrequency + step * i) {
                    return false;
                }
            }

            return true;
        }

        private InterferenceAccumulator reorderedIntegerFrequencyGrid() {
            int count = additionalCount + 1;
            double min = primaryFrequency;
            double max = primaryFrequency;

            if (!validIntegerGridFrequency(primaryFrequency)) {
                return null;
            }

            for (int i = 0; i < additionalCount; i++) {
                double hz = additionalCarriers[i * 4];

                if (!validIntegerGridFrequency(hz)) {
                    return null;
                }

                min = Math.min(min, hz);
                max = Math.max(max, hz);
            }

            double span = max - min;
            double step = span / (count - 1);

            if (!(step >= 1.0) || step != Math.rint(step) || step * (count - 1) != span) {
                return null;
            }

            double[] data = new double[count * 4];
            boolean[] occupied = new boolean[count];

            if (!placeGridCarrier(data, occupied, primaryFrequency, primaryReal, primaryImaginary, min, step)) {
                return null;
            }

            for (int i = 0; i < additionalCount; i++) {
                int offset = i * 4;

                if (!placeGridCarrier(data, occupied, additionalCarriers[offset], additionalCarriers[offset + 1], additionalCarriers[offset + 2], min, step)) {
                    return null;
                }
            }

            for (boolean filled : occupied) {
                if (!filled) {
                    return null;
                }
            }

            InterferenceAccumulator ordered = new InterferenceAccumulator();
            int primaryOffset = (count - 1) * 4;

            ordered.primaryFrequency = data[primaryOffset];
            ordered.primaryReal = data[primaryOffset + 1];
            ordered.primaryImaginary = data[primaryOffset + 2];

            ordered.additionalCarriers = data;
            ordered.additionalCount = count - 1;

            return ordered;
        }

        private static boolean validIntegerGridFrequency(double frequency) {
            return Double.isFinite(frequency) && frequency > 0.0 && frequency <= 0x1.0p51 && frequency == Math.rint(frequency);
        }

        private static boolean placeGridCarrier(double[] data, boolean[] occupied, double frequency, double real, double imaginary, double minimum, double step) {
            double position = (frequency - minimum) / step;
            if (!(position >= 0.0 && position < occupied.length) || position != Math.rint(position)) {
                return false;
            }

            int index = (int) position;
            if (occupied[index] || frequency != minimum + step * index) {
                return false;
            }

            occupied[index] = true;
            int offset = (index == 0 ? occupied.length - 1 : index - 1) * 4;
            data[offset] = frequency;
            data[offset + 1] = real;
            data[offset + 2] = imaginary;

            return true;
        }

        private double meanSquareIntegerFrequencyGrid(double windowSeconds, double step) {
            int count = additionalCount + 1;
            double[] differenceSinc = new double[count];
            double[] sumSinc = new double[count * 2 - 1];
            double absoluteStep = Math.abs(step);

            for (int delta = 1; delta < count; delta++) {
                differenceSinc[delta] = sincWindow(absoluteStep * delta, windowSeconds);
            }

            double twiceBase = primaryFrequency * 2.0;
            for (int index = 0; index < sumSinc.length; index++) {
                sumSinc[index] = sincWindow(twiceBase + step * index, windowSeconds);
            }

            double total = 0.0;
            for (int i = 0; i < count; i++) {
                int offset = (i - 1) * 4;
                double real = i == 0 ? primaryReal : additionalCarriers[offset + 1];
                double imaginary = i == 0 ? primaryImaginary : additionalCarriers[offset + 2];

                double realSquared = real * real;
                double imaginarySquared = imaginary * imaginary;

                total += 0.5 * (realSquared + imaginarySquared - (realSquared - imaginarySquared) * sumSinc[i * 2]);
            }

            for (int i = 0; i < count; i++) {
                int offsetA = (i - 1) * 4;
                double realA = i == 0 ? primaryReal : additionalCarriers[offsetA + 1];
                double imaginaryA = i == 0 ? primaryImaginary : additionalCarriers[offsetA + 2];

                for (int j = i + 1; j < count; j++) {
                    int offsetB = (j - 1) * 4;

                    double realB = additionalCarriers[offsetB + 1];
                    double imaginaryB = additionalCarriers[offsetB + 2];
                    double imaginaryProduct = imaginaryA * imaginaryB;

                    double differenceComponent = Math.fma(realA, realB, imaginaryProduct);
                    double sumComponent = Math.fma(realA, realB, -imaginaryProduct);

                    total += Math.fma(differenceComponent, differenceSinc[j - i], -sumComponent * sumSinc[i + j]);
                }
            }

            if (!Double.isFinite(total)) {
                throw new IllegalArgumentException("Finite-window interference overflow");
            }

            return Math.max(0.0, total);
        }

        private static double windowCrossCached(double frequencyA, double realA, double imaginaryA, double sinA, double cosA, double[] data, int b, double[] trig, int phaseOffset, double windowSeconds, double piWindow) {
            double frequencyB = data[b];
            double realB = data[b + 1];
            double imaginaryB = data[b + 2];
            double sinB = trig[phaseOffset];
            double cosB = trig[phaseOffset + 1];

            if (!Double.isFinite(sinA) || !Double.isFinite(sinB)) {
                return windowCross(frequencyA, realA, imaginaryA, frequencyB, realB, imaginaryB, windowSeconds);
            }

            double differenceHz = frequencyA - frequencyB;
            double sumHz = frequencyA + frequencyB;

            double xDifference;
            double xSum;

            if (Double.isFinite(piWindow) && piWindow > 0.0) {
                xDifference = differenceHz * piWindow;
                xSum = sumHz * piWindow;
            } else {
                xDifference = Math.PI * differenceHz * windowSeconds;
                xSum = Math.PI * sumHz * windowSeconds;
            }

            double sinAcosB = sinA * cosB;
            double cosAsinB = cosA * sinB;

            double differenceSinc;
            if (Math.abs(xDifference) <= Math.PI * 0.25) {
                differenceSinc = sincWindow(differenceHz, windowSeconds);
            } else if (!Double.isFinite(xDifference)) {
                differenceSinc = 0.0;
            } else {
                differenceSinc = Math.fma(sinA, cosB, -cosAsinB) / xDifference;
            }

            double sumSinc;
            if (Math.abs(xSum) <= Math.PI * 0.25) {
                sumSinc = sincWindow(sumHz, windowSeconds);
            } else if (!Double.isFinite(xSum)) {
                sumSinc = 0.0;
            } else {
                sumSinc = Math.fma(sinA, cosB, cosAsinB) / xSum;
            }

            double differenceComponent = Math.fma(realA, realB, imaginaryA * imaginaryB);
            double sumComponent = Math.fma(realA, realB, -imaginaryA * imaginaryB);

            return Math.fma(differenceComponent, differenceSinc, -sumComponent * sumSinc);
        }


    }

    void checkRunning() {
        if (stopped) {
            throw new IllegalStateException("Frequency engine stopped");
        }

        if (!level.getServer().isSameThread()) {
            throw new IllegalStateException("Frequency engine must be accessed from the server thread");
        }
    }

    private void checkWritable() {
        checkRunning();
        if (activeQueries != 0) throw new IllegalStateException("Cannot change registrations during a signal query");
    }
}