package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.consumers.FrequencyMatchConsumer;
import com.krimzik.spectra.api.consumers.FrequencyReceptionConsumer;
import com.krimzik.spectra.api.material.*;
import com.krimzik.spectra.api.registration.FrequencyRegistration;
import com.krimzik.spectra.math.StationaryReflectionCache;
import com.krimzik.spectra.propagation.WaveMedium;
import com.krimzik.spectra.propagation.geometry.SegmentAabbClip;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.logging.LogUtils;
import com.sun.management.ThreadMXBean;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.slf4j.Logger;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;

public final class SpectraProfileCommand {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final double FREQUENCY = 915_000_000.0;
    private static final double RANGE = 64.0;
    private static final int LARGE_PRODUCTION_LIMIT = 8192;
    private static final long LARGE_PRODUCTION_TIMEOUT_NANOS = 600_000_000_000L;
    private static volatile double checksum;
    private static ThreadedProfile activeThreadedProfile;

    private static final class ThreadedProfile {
        final ServerLevel level;
        final FrequencyEngine engine;
        final Thread serverThread;
        final int emitters;
        final int receivers;
        final boolean stageProfiling;
        Receiver[] receiverSamples;
        java.util.List<FrequencyReceptionBatch> validationBatches;
        boolean streamingValidation;
        long fingerprintSum, fingerprintXor, invalidResults;
        long motionArrivals, shiftedArrivals, motionFingerprintSum, motionFingerprintXor;
        long validationNanos, maxValidationNanos, heapStart, heapPeak;
        int validatedReceivers, duplicateReceivers, incompleteReceivers;
        boolean[] receivedReceivers;
        String productionOrder = "auto";
        int repeatRound = 1;
        boolean awaitingRound;
        Emitter[] emitterSamples;
        FrequencyRegistration[] emitterRegistrations, receiverRegistrations;
        double previousMainMs, previousWorkerMs, previousCpuMs;
        StationaryReflectionCache.Stats previousCache;
        FrequencyEngine.ReceptionRoundTiming previousRoundTiming;
        FrequencyEngine.ReceptionWakeupDiagnostics previousWakeups;
        FrequencyEngine.ReceptionMainBreakdown previousMainBreakdown;

        boolean repeated() { return productionOrder.startsWith("auto_repeat"); }
        boolean endpointMotionStress() { return productionOrder.startsWith("auto_repeat_endpoint_motion"); }
        boolean shipMotionStress() { return productionOrder.startsWith("auto_repeat_ship_motion"); }
        boolean shipSpectralStress() { return productionOrder.startsWith("auto_repeat_ship_motion_spectral"); }
        boolean spectralStress() { return endpointMotionStress() || shipSpectralStress(); }
        int repeatLimit() { return shipMotionStress() ? 40 : 3; }

        long callbacks;
        long immediateCallbacks;
        long lastCallbackNanos;
        long lastCallbackTick;
        long submitNanos;
        long completionNanos;
        long startedNanos;
        long startedTick;
        long submitAllocated;
        int queued;
        boolean offThread;

        ThreadedProfile(ServerLevel level, FrequencyEngine engine, int emitters, int receivers, boolean stageProfiling) {
            this.level = level;
            this.engine = engine;
            this.emitters = emitters;
            this.receivers = receivers;
            this.stageProfiling = stageProfiling;
            this.serverThread = Thread.currentThread();
        }
    }

    private SpectraProfileCommand() {}

    public static void install() {
        NeoForge.EVENT_BUS.addListener(SpectraProfileCommand::register);
        NeoForge.EVENT_BUS.addListener(SpectraProfileCommand::onThreadedProfileTick);
        NeoForge.EVENT_BUS.addListener(SpectraProfileCommand::onThreadedProfileLevelUnload);
        NeoForge.EVENT_BUS.addListener(SpectraProfileCommand::onThreadedProfileServerStopped);
    }

    private record Emitter(Vec3 position, FrequencySignal signal, Vec3 additionalWorldVelocityMetersPerSecond) implements FrequencyEmitter {
        Emitter(Vec3 position, FrequencySignal signal) { this(position, signal, Vec3.ZERO); }

        @Override
        public boolean hasFixedWorldPosition() {
            return Vec3.ZERO.equals(additionalWorldVelocityMetersPerSecond);
        }
    }

    private record Receiver(Vec3 position, double tunedFrequencyHz, double toleranceHz, Vec3 additionalWorldVelocityMetersPerSecond) implements FrequencyReceiver {
        Receiver(Vec3 position, double tunedFrequencyHz, double toleranceHz) { this(position, tunedFrequencyHz, toleranceHz, Vec3.ZERO); }
    }

    private static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(
                Commands.literal("spectra_profile")
                        .requires(source -> source.hasPermission(2))
                        .executes(context -> profile(context.getSource(), 200, 10))
                        .then(Commands.argument("emitters", IntegerArgumentType.integer(10, 1000000))
                                .executes(context -> profile(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), 10))
                                .then(Commands.argument("nearPercent", IntegerArgumentType.integer(0, 100))
                                        .executes(context -> profile(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), IntegerArgumentType.getInteger(context, "nearPercent")))))
        );
        event.getDispatcher().register(
                Commands.literal("spectra_profile_receivers")
                        .requires(source -> source.hasPermission(2))
                        .executes(context -> profileReceivers(context.getSource(), 1000, 16))
                        .then(Commands.argument("emitters", IntegerArgumentType.integer(10, 3000))
                                .executes(context -> profileReceivers(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), 16))
                                .then(Commands.argument("receivers", IntegerArgumentType.integer(1, 1000))
                                        .executes(context -> profileReceivers(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), IntegerArgumentType.getInteger(context, "receivers")))))
                        .then(Commands.literal("threaded")
                                .executes(context -> profileThreaded(context.getSource(), 1200, 2))
                                .then(Commands.argument("emitters", IntegerArgumentType.integer(1024, 20000))
                                        .executes(context -> profileThreaded(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), 2))
                                        .then(Commands.argument("receivers", IntegerArgumentType.integer(1, 3000))
                                                .executes(context -> profileThreaded(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), IntegerArgumentType.getInteger(context, "receivers"))))))
                        .then(Commands.literal("threaded_batch")
                                .executes(context -> profileThreaded(context.getSource(), 1200, 2, true))
                                .then(Commands.argument("emitters", IntegerArgumentType.integer(1024, 20000))
                                        .executes(context -> profileThreaded(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), 2, true))
                                        .then(Commands.argument("receivers", IntegerArgumentType.integer(1, 3000))
                                                .executes(context -> profileThreaded(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), IntegerArgumentType.getInteger(context, "receivers"), true)))))
                        .then(Commands.literal("threaded_batch_raw")
                                .then(Commands.argument("emitters", IntegerArgumentType.integer(1024, 20000))
                                        .then(Commands.argument("receivers", IntegerArgumentType.integer(1, 3000))
                                                .executes(context -> profileThreaded(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), IntegerArgumentType.getInteger(context, "receivers"), true, false)))))
                        .then(Commands.literal("threaded_batch_stages")
                                .then(Commands.argument("emitters", IntegerArgumentType.integer(1024, 20000))
                                        .then(Commands.argument("receivers", IntegerArgumentType.integer(1, 3000))
                                                .executes(context -> profileThreaded(context.getSource(), IntegerArgumentType.getInteger(context, "emitters"), IntegerArgumentType.getInteger(context, "receivers"), true, false, true))))));
        event.getDispatcher().register(Commands.literal("spectra_profile_production_reflections")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("stop").executes(context -> stopThreadedProfile(context.getSource())))
                .then(productionReflectionOrder("auto", false))
                .then(productionReflectionOrder("auto_flat_groups", false))
                .then(productionReflectionOrder("auto_no_groups", false))
                .then(productionReflectionOrder("auto_no_joint_batch", false))
                .then(productionReflectionOrder("receiver_major", true))
                .then(productionReflectionOrder("auto_repeat", false))
                .then(productionReflectionOrder("auto_repeat_no_joint_batch", false))
                .then(productionReflectionOrder("auto_repeat_no_joint_diffraction", false))
                .then(productionReflectionOrder("auto_repeat_uncached", false))
                .then(productionReflectionOrder("auto_repeat_mixed", false))
                .then(productionReflectionOrder("auto_repeat_moving", false))
                .then(productionReflectionOrder("auto_repeat_endpoint_motion", false))
                .then(productionReflectionOrder("auto_repeat_endpoint_motion_uncached", false))
                .then(productionReflectionOrder("auto_repeat_ship_motion", false))
                .then(productionReflectionOrder("auto_repeat_ship_motion_no_cancel", false))
                .then(productionReflectionOrder("auto_repeat_ship_motion_spectral", false))
                .then(productionReflectionOrder("auto_repeat_ship_motion_spectral_uncached", false))
                .then(productionReflectionOrder("auto_repeat_frequency", false))
                .then(productionReflectionOrder("auto_repeat_frequency_selected_only", false))
                .then(productionReflectionOrder("auto_repeat_mixed_uncached", false))
                .then(productionReflectionOrder("auto_repeat_moving_uncached", false))
                .then(productionReflectionOrder("auto_repeat_frequency_uncached", false)));
        event.getDispatcher().register(
                Commands.literal("spectra_profile_material_lookup")
                        .requires(source -> source.hasPermission(2))
                        .executes(context -> profileMaterialLookups(context.getSource())));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> productionReflectionOrder(String name, boolean receiverMajor) {
        return Commands.literal(name)
                .executes(context -> profileThreaded(context.getSource(), 128, 128, true, false, false, true, receiverMajor, name))
                .then(Commands.argument("size", IntegerArgumentType.integer(2, name.equals("auto_repeat") ? LARGE_PRODUCTION_LIMIT : 512))
                        .executes(context -> profileThreaded(context.getSource(), IntegerArgumentType.getInteger(context, "size"), IntegerArgumentType.getInteger(context, "size"), true, false, false, true, receiverMajor, name))
                        .then(Commands.literal("stages")
                                .executes(context -> profileThreaded(context.getSource(), IntegerArgumentType.getInteger(context, "size"), IntegerArgumentType.getInteger(context, "size"), true, false, true, true, receiverMajor, name))));
    }

    private static int profile(CommandSourceStack source, int count, int nearPercent) {
        ServerLevel level = source.getLevel();
        Vec3 origin = source.getPosition();
        FrequencyEngine engine = new FrequencyEngine(level);
        FrequencyEmitter[] emitters = new FrequencyEmitter[count];
        boolean originalMaterials = FrequencyMaterialAttenuation.enabled();

        FrequencySignal signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, 343.0);

        int nearby = 0;

        try {
            for (int i = 0; i < count; i++) {
                boolean close = i % 100 < nearPercent;
                Vec3 position;

                if (close) {
                    int index = (nearby++ * 1097) % 12167;
                    position = origin.add(index % 23 - 11, index / 529 - 11, (index / 23) % 23 - 11);
                } else {
                    position = origin.add(512 + i % 32, 0, 512 + (i / 32) % 32);
                }

                Emitter emitter = new Emitter(position, signal);
                emitters[i] = emitter;
                engine.registerChunkBound(net.minecraft.core.BlockPos.containing(position), emitter);
            }

            Receiver receiver = new Receiver(origin, FREQUENCY, 0.0);
            Vec3 receiverWorld = FrequencySpace.worldPosition(level, receiver.position());

            FrequencySpatialIndex<FrequencyEmitter> index = new FrequencySpatialIndex<>();

            ThreadMXBean memory = memoryBean();
            long threadId = Thread.currentThread().threadId();
            long bytesBefore = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId);
            long buildStart = System.nanoTime();

            for (FrequencyEmitter emitter : emitters) {
                Vec3 world = FrequencySpace.worldPosition(level, emitter.position());
                index.update(emitter, world.x, world.y, world.z);
            }

            long buildNanos = System.nanoTime() - buildStart;
            long buildBytes = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId) - bytesBefore;

            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] INDEX_BUILD entries=%d time=%.3f ms allocated=%d B", index.size(), buildNanos / 1_000_000.0, buildBytes));

            Vec3[] materialTargets = new Vec3[count];
            int materialTargetCount = 0;

            for (FrequencyEmitter emitter : emitters) {
                Vec3 emitterWorld = FrequencySpace.worldPosition(level, emitter.position());

                if (emitterWorld.distanceToSqr(receiverWorld) <= RANGE * RANGE) {
                    materialTargets[materialTargetCount++] = emitterWorld;
                }
            }

            Vec3[] paths = Arrays.copyOf(materialTargets, materialTargetCount);
            int[] indexedMatches = {0};
            index.forEachWithin(receiverWorld.x, receiverWorld.y, receiverWorld.z, RANGE, emitter -> indexedMatches[0]++);
            if (indexedMatches[0] != materialTargetCount) {
                throw new IllegalStateException("Spatial index mismatch: expected " + materialTargetCount + ", found " + indexedMatches[0]);
            }

            LOGGER.info("[SPECTRA-PROFILE] matchedMaterialPaths={}", paths.length);

            double[] sink = {0.0};

            LOGGER.info("[SPECTRA-PROFILE] emitters={} nearby={} materials={}", count, nearby, FrequencyMaterialAttenuation.enabled());

            Runnable lookup = () -> engine.forEachMatching(receiver, (emitter, current) -> sink[0] += 1.0);
            Runnable rawDistance = () -> engine.forEachMatching(receiver, (emitter, current) -> sink[0] += emitter.position().distanceToSqr(receiver.position()));
            Runnable projection = () -> {
                Vec3 center = FrequencySpace.worldPosition(level, receiver.position());

                for (FrequencyEmitter emitter : emitters) {
                    Vec3 world = FrequencySpace.worldPosition(level, emitter.position());
                    sink[0] += world.distanceToSqr(center);
                }
            };

            Runnable spatial = () -> engine.forEachMatchingInRange(receiver, RANGE, (emitter, current, distanceSquared) -> sink[0] += distanceSquared);
            Runnable indexedSpatial = () -> index.forEachWithin(receiverWorld.x, receiverWorld.y, receiverWorld.z, RANGE, emitter -> {
                if (!emitter.isEmitting()) {
                    return;
                }

                FrequencySignal current = emitter.signal();
                if (current.frequencyHz() != FREQUENCY) {
                    return;
                }

                Vec3 world = FrequencySpace.worldPosition(level, emitter.position());
                double distanceSquared = world.distanceToSqr(receiverWorld);

                if (distanceSquared <= RANGE * RANGE) {
                    sink[0] += distanceSquared;
                }
            });

            Runnable reception = () -> engine.forEachReceivedInRange(receiver, RANGE, (emitter, current, distanceSquared, amplitude, travelTime, receivedPhase) -> sink[0] += amplitude + travelTime);

            measure(count, "LOOKUP", lookup, memory);
            measure(count, "RAW_DISTANCE", rawDistance, memory);
            measure(count, "PROJECTION", projection, memory);
            compareSpatialStrategies(count, spatial, indexedSpatial, memory);
            measure(count, "RECEPTION", reception, memory);

            Runnable worldMaterials = () -> {
                for (Vec3 emitterWorld : paths) {
                    sink[0] += FrequencyMaterialAttenuation.factor(level, emitterWorld, receiverWorld);
                }
            };

            Runnable sableMaterials = () -> {
                for (Vec3 emitterWorld : paths) {
                    sink[0] += FrequencySableMaterialAttenuation.factor(level, emitterWorld, receiverWorld);
                }
            };

            MinecraftMaterialPropagation batchedPropagation = new MinecraftMaterialPropagation(level);
            Runnable sableBatchedMaterials = () -> {
                var candidates = batchedPropagation.receiverCandidates(receiverWorld, RANGE);
                if (candidates == null) {
                    return;
                }

                for (Vec3 emitterWorld : paths) {
                    sink[0] += FrequencySableMaterialAttenuation.factorForSublevels(level, emitterWorld, receiverWorld, candidates);
                }
            };

            var allCandidates = batchedPropagation.receiverCandidates(receiverWorld, RANGE);
            Runnable sableSingleCandidate;

            if (allCandidates == null || allCandidates.isEmpty()) {
                sableSingleCandidate = () -> {};
            } else {
                var selected = java.util.List.of(allCandidates.get(0));

                sableSingleCandidate = () -> {
                    for (Vec3 emitterWorld : paths) {
                        sink[0] += FrequencySableMaterialAttenuation.factorForSublevels(level, emitterWorld, receiverWorld, selected);
                    }
                };
            }

            Runnable sableEmptyCandidates = () -> {
                for (Vec3 emitterWorld : paths) {
                    sink[0] += FrequencySableMaterialAttenuation.factorForSublevels(level, emitterWorld, receiverWorld, java.util.List.of());
                }
            };

            Runnable cachedWorldMaterials = () -> {
                for (Vec3 emitterWorld : paths) {
                    sink[0] += batchedPropagation.factorForReception(emitterWorld, receiverWorld, java.util.List.of());
                }
            };

            Runnable sableContainerOnly = () -> {
                for (Vec3 ignored : paths) {
                    SubLevelContainer container = SubLevelContainer.getContainer(level);
                    if (container != null) {
                        sink[0] += container.getLoadedCount();
                    }
                }
            };

            Runnable sableBoundsOnly = () -> {
                SubLevelContainer container = SubLevelContainer.getContainer(level);
                if (container == null || container.getLoadedCount() == 0) {
                    return;
                }

                var sublevels = container.getAllSubLevels();
                for (Vec3 emitterWorld : paths) {
                    double minX = Math.min(emitterWorld.x, receiverWorld.x);
                    double minY = Math.min(emitterWorld.y, receiverWorld.y);
                    double minZ = Math.min(emitterWorld.z, receiverWorld.z);
                    double maxX = Math.max(emitterWorld.x, receiverWorld.x);
                    double maxY = Math.max(emitterWorld.y, receiverWorld.y);
                    double maxZ = Math.max(emitterWorld.z, receiverWorld.z);

                    for (int i = 0; i < sublevels.size(); i++) {
                        var bounds = sublevels.get(i).boundingBox();

                        if (bounds.maxX() < minX || bounds.minX() > maxX || bounds.maxY() < minY || bounds.minY() > maxY || bounds.maxZ() < minZ || bounds.minZ() > maxZ) {
                            continue;
                        }

                        sink[0] += 1.0;
                    }
                }
            };

            Runnable sableQueryOnly = () -> {
                for (Vec3 emitterWorld : paths) {
                    BoundingBox3d bounds = new BoundingBox3d(Math.min(emitterWorld.x, receiverWorld.x), Math.min(emitterWorld.y, receiverWorld.y), Math.min(emitterWorld.z, receiverWorld.z), Math.max(emitterWorld.x, receiverWorld.x), Math.max(emitterWorld.y, receiverWorld.y), Math.max(emitterWorld.z, receiverWorld.z));

                    int matches = 0;
                    for (var sublevel : SableCompanion.INSTANCE.getAllIntersecting(level, bounds)) {
                        matches++;
                    }

                    sink[0] += matches;
                }
            };

            measure(count, "WORLD_MATERIAL_ONLY", worldMaterials, memory);
            measure(count, "SABLE_CONTAINER_ONLY", sableContainerOnly, memory);
            measure(count, "SABLE_BOUNDS_ONLY", sableBoundsOnly, memory);
            measure(count, "SABLE_MATERIAL_ONLY", sableMaterials, memory);
            measure(count, "SABLE_BATCHED_MATERIAL_ONLY", sableBatchedMaterials, memory);
            measure(count, "SABLE_SINGLE_CANDIDATE", sableSingleCandidate, memory);
            measure(count, "SABLE_EMPTY_CANDIDATES", sableEmptyCandidates, memory);
            measure(count, "WORLD_MATERIAL_CACHED_NO_SHIPS", cachedWorldMaterials, memory);
            MinecraftWaveMediumResolver waveResolver = new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), java.util.Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0), FrequencyMaterialClassifier.METAL, new WaveMedium(3000.0, 6.0, 0.0)), java.util.List.of());
            Runnable freshWaveCache = () -> {
                MinecraftWorldWavePath wave = new MinecraftWorldWavePath(new MinecraftMaterialPropagation(level), waveResolver);
                for (Vec3 emitterWorld : paths) {
                    sink[0] += wave.evaluate(emitterWorld, receiverWorld, FREQUENCY, true);
                }
            };

            MinecraftWorldWavePath cachedWave = new MinecraftWorldWavePath(batchedPropagation, waveResolver);
            for (Vec3 emitterWorld : paths) {
                sink[0] += cachedWave.evaluate(emitterWorld, receiverWorld, FREQUENCY, true);
            }

            Runnable cachedWavePaths = () -> {
                for (Vec3 emitterWorld : paths) {
                    sink[0] += cachedWave.evaluate(emitterWorld, receiverWorld, FREQUENCY, true);
                }
            };

            measure(count, "WORLD_WAVE_FRESH_CACHE", freshWaveCache, memory);
            measure(count, "WORLD_WAVE_CACHED", cachedWavePaths, memory);
            MinecraftMaterialPropagation combinedPropagation = new MinecraftMaterialPropagation(level);
            MinecraftCombinedWavePath combinedWave = new MinecraftCombinedWavePath(combinedPropagation, waveResolver);

            Runnable combinedWorldWave = () -> {
                for (Vec3 emitterWorld : paths) {
                    double result = combinedWave.evaluate(emitterWorld, receiverWorld, java.util.List.of(), FREQUENCY, true);

                    if (Double.isFinite(result)) {
                        sink[0] += result;
                    }
                }
            };

            measure(count, "WORLD_WAVE_COMBINED_NO_SHIPS", combinedWorldWave, memory);

            var waveCandidates = combinedPropagation.waveReceiverCandidates(receiverWorld, RANGE);
            int intersectingPaths = 0;

            if (!waveCandidates.isEmpty()) {
                SegmentAabbClip.Interval interval = new SegmentAabbClip.Interval();
                for (Vec3 emitterWorld : paths) {
                    for (var ship : waveCandidates) {
                        var bounds = ship.boundingBox();

                        if (SegmentAabbClip.clip(emitterWorld.x, emitterWorld.y, emitterWorld.z, receiverWorld.x, receiverWorld.y, receiverWorld.z, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ(), interval)) {
                            intersectingPaths++;
                            break;
                        }
                    }
                }
            }

            LOGGER.info("[SPECTRA-PROFILE] COMBINED_WAVE_SHIPS candidates={} intersectingPaths={} totalPaths={}", waveCandidates.size(), intersectingPaths, paths.length);

            if (intersectingPaths > 0) {
                int rejectedPaths = 0;

                for (Vec3 emitterWorld : paths) {
                    double result = combinedWave.evaluate(emitterWorld, receiverWorld, waveCandidates, FREQUENCY, true);

                    if (!Double.isFinite(result)) {
                        rejectedPaths++;
                    }
                }

                LOGGER.info("[SPECTRA-PROFILE] COMBINED_WAVE_SHIPS rejectedPaths={}", rejectedPaths);
                Runnable combinedShipWave = () -> {
                    for (Vec3 emitterWorld : paths) {
                        double result = combinedWave.evaluate(emitterWorld, receiverWorld, waveCandidates, FREQUENCY, true);
                        if (Double.isFinite(result)) {
                            sink[0] += result;
                        }
                    }
                };

                measure(count, "WORLD_SABLE_WAVE_COMBINED", combinedShipWave, memory);
            } else {
                LOGGER.info("[SPECTRA-PROFILE] WORLD_SABLE_WAVE_COMBINED skipped: no intersecting loaded ship");
            }

            LOGGER.info("[SPECTRA-PROFILE] COMBINED_WORLD_CACHE {}", combinedPropagation.worldCacheStats());
            LOGGER.info("[SPECTRA-PROFILE] WAVE_WORLD_CACHE {}", batchedPropagation.worldCacheStats());
            org.slf4j.LoggerFactory.getLogger(SpectraProfileCommand.class).info("[SPECTRA-PROFILE] WORLD_CACHE {}", batchedPropagation.worldCacheStats());
            measure(count, "SABLE_QUERY_ONLY", sableQueryOnly, memory);
            FrequencyMaterialAttenuation.setEnabled(false);
            measure(count, "RECEPTION_ATTENUATION_OFF", reception, memory);
            FrequencyMaterialAttenuation.setEnabled(originalMaterials);
            measure(count, "RECEPTION_RESTORED", reception, memory);

            checksum = sink[0];
            source.sendSuccess(() -> Component.literal("Spectra profiling complete. Results in latest.log."), false);

            return 1;
        } finally {
            FrequencyMaterialAttenuation.setEnabled(originalMaterials);
            engine.shutdown();
        }
    }

    private static int profileThreaded(CommandSourceStack source, int emitterCount, int receiverCount) {
        return profileThreaded(source, emitterCount, receiverCount, false);
    }

    private static int profileThreaded(CommandSourceStack source, int emitterCount, int receiverCount, boolean batched) {
        return profileThreaded(source, emitterCount, receiverCount, batched, true);
    }

    private static int profileThreaded(CommandSourceStack source, int emitterCount, int receiverCount, boolean batched, boolean sampled) {
        return profileThreaded(source, emitterCount, receiverCount, batched, sampled, false);
    }

    private static int profileThreaded(CommandSourceStack source, int emitterCount, int receiverCount, boolean batched, boolean sampled, boolean stageProfiling) {
        return profileThreaded(source, emitterCount, receiverCount, batched, sampled, stageProfiling, false, false);
    }

    private static int profileThreaded(CommandSourceStack source, int emitterCount, int receiverCount, boolean batched, boolean sampled, boolean stageProfiling, boolean compact, boolean receiverMajor) {
        return profileThreaded(source, emitterCount, receiverCount, batched, sampled, stageProfiling, compact, receiverMajor, receiverMajor ? "receiver_major" : "auto");
    }

    private static int profileThreaded(CommandSourceStack source, int emitterCount, int receiverCount, boolean batched, boolean sampled, boolean stageProfiling, boolean compact, boolean receiverMajor, String productionOrder) {
        if (activeThreadedProfile != null) {
            source.sendFailure(Component.literal("A threaded reception profile is already running"));
            return 0;
        }

        ServerLevel level = source.getLevel();
        FrequencyEngine engine = new FrequencyEngine(level);
        engine.enableReceptionCpuProfiling();
        engine.enableReceptionWorkerDiagnostics();

        if (sampled) {
            engine.enableReceptionPathSampling();
        }

        ThreadedProfile profile = new ThreadedProfile(level, engine, emitterCount, receiverCount, stageProfiling);
        if (compact) {
            if (stageProfiling) engine.enableReceptionReflectionStageProfiling();
            profile.streamingValidation = receiverCount > 512;
            if (profile.streamingValidation) profile.receivedReceivers = new boolean[receiverCount];
            else profile.validationBatches = new java.util.ArrayList<>(receiverCount);
            profile.productionOrder = productionOrder;
            if (profile.repeated()) {
                profile.emitterSamples = new Emitter[emitterCount];
                profile.emitterRegistrations = new FrequencyRegistration[emitterCount];
                profile.receiverRegistrations = new FrequencyRegistration[receiverCount];
                engine.useStationaryReflectionCacheForDiagnostic(!productionOrder.endsWith("_uncached"));
                engine.useReflectionGeometryTraceForDiagnostic(!productionOrder.endsWith("_selected_only"));
                engine.useMotionExpiryForDiagnostic(!productionOrder.endsWith("_no_cancel"));
            }
            engine.useReceiverGroupsForDiagnostic(!productionOrder.equals("auto_no_groups"), !productionOrder.equals("auto_flat_groups"));
            engine.useJointReceptionBatchForDiagnostic(!productionOrder.endsWith("_no_joint_batch"), !productionOrder.endsWith("_no_joint_diffraction"));
            if (receiverMajor) engine.useReceiverMajorForDiagnostic();
        }

        try {
            if (stageProfiling) {
                FrequencySableReceptionSnapshot.beginStageProfiling();
            }

            Vec3 origin = source.getPosition();
            FrequencySignal signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, compact ? 299_792_458.0 : 343.0);
            var txRandom = compact ? new java.util.Random(193L) : null;
            var rxRandom = compact ? new java.util.Random(397L) : null;
            if (compact) {
                origin = new Vec3(Math.floor(origin.x) + 0.5, origin.y + 0.5, Math.floor(origin.z) + 0.5);
                LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_FIXTURE dimension={} origin={} emitters={} receivers={} frequencyHz={} refraction={} streamingValidation={}", level.dimension().location(), origin, emitterCount, receiverCount, FREQUENCY, FrequencyMaterialConfig.refractionEnabled(), profile.streamingValidation);
            }

            for (int i = 0; i < emitterCount; i++) {
                Vec3 position = compact ? compactPoint(origin, txRandom) : origin.add(i % 21 - 10, (i / 441) % 21 - 10, (i / 21) % 21 - 10);
                var emitter = new Emitter(position, signal, profile.endpointMotionStress() ? new Vec3(4.0, 0.0, -2.0) : Vec3.ZERO);
                var registration = engine.registerChunkBound(net.minecraft.core.BlockPos.containing(position), emitter);
                if (profile.repeated()) {
                    profile.emitterSamples[i] = emitter;
                    profile.emitterRegistrations[i] = registration;
                }
            }

            Receiver[] receivers = new Receiver[receiverCount];

            for (int i = 0; i < receiverCount; i++) {
                double x = receiverCount > 32 ? i % 32 - 15.5 : (i % 8 - 3.5) * 3.0;
                double z = receiverCount > 32 ? i / 32 - 15.5 : (i / 8 - 1.5) * 3.0;

                receivers[i] = new Receiver(compact ? compactPoint(origin, rxRandom) : origin.add(x, 0.0, z), FREQUENCY, profile.spectralStress() ? 1000.0 : 0.0, profile.endpointMotionStress() ? new Vec3(-3.0, 0.0, 1.0) : Vec3.ZERO);
                var registration = engine.registerReceiver(receivers[i]);
                if (profile.repeated()) profile.receiverRegistrations[i] = registration;
            }

            profile.receiverSamples = receivers;

            submitProfileRound(profile, batched);

            LOGGER.info("[SPECTRA-PROFILE] THREADED_MODE batched={} sampled={} stageProfiling={}", batched, sampled, stageProfiling);
            if (compact) LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_REFLECTIONS order={} maxBounces={} maxPaths={} spread=2.0", productionOrder, FrequencyMaterialConfig.maxReflectionBounces(), FrequencyMaterialConfig.maxPropagationPaths());
            LOGGER.info("[SPECTRA-PROFILE] THREADED_DECISION reason={} materials={} reflection={} workers={}", engine.lastReceptionDecision(), FrequencyMaterialAttenuation.enabled(), FrequencyMaterialConfig.reflectionEnabled(), FrequencyMaterialConfig.workerThreads());

            if (profile.queued == 0) {
                finishThreadedProfile(profile, false);
            } else {
                activeThreadedProfile = profile;
            }

            source.sendSuccess(() -> Component.literal("Threaded reception profiling started. Results in latest.log."), false);

            return 1;
        } catch (RuntimeException | Error exception) {
            if (activeThreadedProfile == profile) {
                activeThreadedProfile = null;
            }

            if (stageProfiling) {
                FrequencySableReceptionSnapshot.endStageProfiling();
            }
            engine.shutdown();
            throw exception;
        }
    }

    private static void submitProfileRound(ThreadedProfile profile, boolean batched) {
        var engine = profile.engine;
        if (profile.repeated()) {
            profile.previousMainMs = engine.receptionMainProcessingMs();
            profile.previousWorkerMs = engine.receptionTimings().workerThreadRunMs();
            profile.previousCpuMs = engine.receptionWorkerCpuMs();
            profile.previousCache = engine.stationaryReflectionCacheStats();
            profile.previousRoundTiming = engine.receptionRoundTiming();
            profile.previousWakeups = engine.receptionWakeupDiagnostics();
            profile.previousMainBreakdown = engine.receptionMainBreakdown();
            engine.beginReceptionRoundTiming();
        }
        profile.callbacks = profile.immediateCallbacks = profile.lastCallbackNanos = profile.completionNanos = 0;
        profile.offThread = false;
        profile.lastCallbackTick = Long.MIN_VALUE;
        if (profile.validationBatches != null) profile.validationBatches.clear();
        profile.fingerprintSum = profile.fingerprintXor = profile.invalidResults = 0L;
        profile.motionArrivals = profile.shiftedArrivals = profile.motionFingerprintSum = profile.motionFingerprintXor = 0L;
        profile.validationNanos = profile.maxValidationNanos = 0L;
        profile.validatedReceivers = profile.duplicateReceivers = profile.incompleteReceivers = 0;
        if (profile.streamingValidation) {
            Arrays.fill(profile.receivedReceivers, false);
            profile.heapStart = profile.heapPeak = usedHeapBytes();
        }
        ThreadMXBean memory = memoryBean();
        long threadId = Thread.currentThread().threadId();
        long beforeSubmit = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId);
        profile.startedNanos = System.nanoTime();
        profile.startedTick = profile.level.getGameTime();
        for (int i = 0; i < profile.receiverSamples.length; i++) {
            int receiverIndex = i;
            Receiver receiver = profile.receiverSamples[i];
            if (batched) {
                engine.receiveInRange(receiver, RANGE, batch -> {
                    if (Thread.currentThread() != profile.serverThread) profile.offThread = true;
                    profile.callbacks += batch.size();
                    if (profile.streamingValidation) {
                        long start = System.nanoTime();
                        if (profile.receivedReceivers[receiverIndex]) profile.duplicateReceivers++;
                        else {
                            profile.receivedReceivers[receiverIndex] = true;
                            profile.validatedReceivers++;
                        }

                        if (batch.size() != profile.emitters) profile.incompleteReceivers++;
                        fingerprintBatch(profile, batch);
                        long elapsed = System.nanoTime() - start;
                        profile.validationNanos += elapsed;
                        profile.maxValidationNanos = Math.max(profile.maxValidationNanos, elapsed);
                    } else if (profile.validationBatches != null) profile.validationBatches.add(batch);
                    profile.lastCallbackNanos = System.nanoTime();
                    if (Thread.currentThread() == profile.serverThread) profile.lastCallbackTick = profile.level.getGameTime();
                });
            } else {
                engine.receiveInRange(receiver, RANGE, (emitter, current, distance, amplitude, travelTime, receivedPhase) -> {
                    if (Thread.currentThread() != profile.serverThread) profile.offThread = true;
                    profile.callbacks++;
                });
            }
        }
        profile.submitNanos = System.nanoTime() - profile.startedNanos;
        profile.submitAllocated = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId) - beforeSubmit;
        profile.immediateCallbacks = profile.callbacks;
        profile.queued = engine.pendingReceptionBatchCount();
    }

    private static Vec3 relocated(Vec3 position) {
        double x = position.x + (Math.floor(position.x) + 0.5 - position.x) * 0.125;
        return new Vec3(x, position.y, position.z);
    }

    private static void prepareRepeatedRound(ThreadedProfile profile) {
        String mode = profile.productionOrder.replace("_uncached", "").replace("_selected_only", "");
        boolean mixed = mode.equals("auto_repeat_mixed");
        boolean moving = mode.equals("auto_repeat_moving") || profile.endpointMotionStress();
        boolean frequency = mode.equals("auto_repeat_frequency");
        if (!mixed && !moving && !frequency) return;
        double carrier = frequency && profile.repeatRound == 2 ? 2_400_000_000.0 : FREQUENCY;
        for (int i = 0; i < profile.emitterSamples.length; i++) {
            if (mixed && (i & 1) == 0) continue;
            var previous = profile.emitterSamples[i];
            var position = frequency ? previous.position() : relocated(previous.position());
            var signal = frequency ? new FrequencySignal(carrier, previous.signal().amplitude(), previous.signal().phaseRadians(), previous.signal().propagationSpeed()) : previous.signal();
            profile.emitterRegistrations[i].close();
            var next = new Emitter(position, signal, previous.additionalWorldVelocityMetersPerSecond());
            profile.emitterSamples[i] = next;
            profile.emitterRegistrations[i] = profile.engine.registerChunkBound(net.minecraft.core.BlockPos.containing(position), next);
        }
        for (int i = 0; i < profile.receiverSamples.length; i++) {
            if (mixed && (i & 1) == 0) continue;
            var previous = profile.receiverSamples[i];
            var next = new Receiver(frequency ? previous.position() : relocated(previous.position()), carrier, previous.toleranceHz(), previous.additionalWorldVelocityMetersPerSecond());
            profile.receiverRegistrations[i].close();
            profile.receiverSamples[i] = next;
            profile.receiverRegistrations[i] = profile.engine.registerReceiver(next);
        }
    }

    private static void finishRepeatedRound(ThreadedProfile profile, boolean timedOut) {
        var engine = profile.engine;
        double wallMs = (profile.lastCallbackNanos == 0L || timedOut ? System.nanoTime() - profile.startedNanos : profile.lastCallbackNanos - profile.startedNanos) * 1.0e-6;
        double workerMs = engine.receptionTimings().workerThreadRunMs() - profile.previousWorkerMs;
        double cpuMs = engine.receptionWorkerCpuMs() - (Double.isNaN(profile.previousCpuMs) ? 0.0 : profile.previousCpuMs);
        double mainMs = profile.submitNanos * 1.0e-6 + engine.receptionMainProcessingMs() - profile.previousMainMs;
        var cache = engine.stationaryReflectionCacheStats().since(profile.previousCache);
        long[] expected = {0};
        if (profile.streamingValidation) expected[0] = (long) profile.emitters * profile.receivers;
        else {
            for (Receiver receiver : profile.receiverSamples)
                engine.forEachMatchingInRange(receiver, RANGE, (emitter, signal, distanceSquared) -> expected[0]++);
        }

        boolean complete = profile.callbacks == expected[0] && (!profile.streamingValidation || profile.validatedReceivers == profile.receivers && profile.duplicateReceivers == 0 && profile.incompleteReceivers == 0 && profile.invalidResults == 0);
        if (!complete) wallMs = (System.nanoTime() - profile.startedNanos) * 1.0e-6;
        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] PRODUCTION_REPEAT order=%s round=%d status=%s expectedCallbacks=%d actualCallbacks=%d offThread=%s wallMs=%.3f workerMs=%.3f cpuMs=%.3f mainMs=%.3f %s", profile.productionOrder, profile.repeatRound, timedOut ? "TIMEOUT" : complete ? "COMPLETE" : "INCOMPLETE", expected[0], profile.callbacks, profile.offThread, wallMs, workerMs, cpuMs, mainMs, cache.summary()));
        LOGGER.info("[SPECTRA-PROFILE] SHIP_GEOMETRY_PREPARATION cumulative=true {}", engine.shipReflectionGeometrySummary());
        LOGGER.info("[SPECTRA-PROFILE] JOINT_PATH_CACHE cumulative=true {}", engine.jointPathCacheSummary());
        LOGGER.info("[SPECTRA-PROFILE] RECEPTION_WORKER_DISTRIBUTION round={} {}", profile.repeatRound, engine.receptionRoundWorkerDistribution());
        var timing = engine.receptionRoundTiming();
        long workerDone = engine.receptionLastWorkerCompletionNanos();
        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] PRODUCTION_REPEAT_TIMING order=%s round=%d submitMs=%.3f firstProcessMs=%.3f firstDispatchMs=%.3f lastDispatchMs=%.3f lastWorkerDoneMs=%.3f workerToCallbackMs=%.3f submissionWakeups=%d completionWakeups=%d ageTicks=%d", profile.productionOrder, profile.repeatRound, profile.submitNanos * 1.0e-6, relativeMs(profile.startedNanos, timing.firstProcessNanos()), relativeMs(profile.startedNanos, timing.firstDispatchNanos()), relativeMs(profile.startedNanos, timing.lastDispatchNanos()), relativeMs(profile.startedNanos, workerDone), workerDone >= profile.startedNanos ? relativeMs(workerDone, profile.lastCallbackNanos) : Double.NaN, timing.submissionWakeups() - profile.previousRoundTiming.submissionWakeups(), timing.completionWakeups() - profile.previousRoundTiming.completionWakeups(), profile.lastCallbackTick == Long.MIN_VALUE ? -1L : profile.lastCallbackTick - profile.startedTick));
        LOGGER.info("[SPECTRA-PROFILE] RECEPTION_WAKEUPS {}", engine.receptionWakeupDiagnostics().since(profile.previousWakeups).summary());
        LOGGER.info("[SPECTRA-PROFILE] RECEPTION_MAIN_BREAKDOWN {}", engine.receptionMainBreakdown().since(profile.previousMainBreakdown).summary());
        LOGGER.info("[SPECTRA-PROFILE] RECEPTION_RETRY_LIMIT exhaustedReflectionRequests={}", engine.exhaustedReflectionRequests());
        LOGGER.info("[SPECTRA-PROFILE] RECEPTION_MOTION_CANCELLATION cumulative=true {}", engine.receptionMotionExpirySummary());
        logProductionFingerprint(profile);
        if (profile.streamingValidation) {
            long heapEnd = usedHeapBytes();
            profile.heapPeak = Math.max(profile.heapPeak, heapEnd);
            LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_SCALE validationMs={} maxReceiverValidationMs={} validatedReceivers={} duplicateReceivers={} incompleteReceivers={} heapStartBytes={} sampledHeapPeakBytes={} heapEndBytes={}", profile.validationNanos * 1.0e-6, profile.maxValidationNanos * 1.0e-6, profile.validatedReceivers, profile.duplicateReceivers, profile.incompleteReceivers, profile.heapStart, profile.heapPeak, heapEnd);
        }

        if (!timedOut && !profile.offThread && (profile.shipMotionStress() || complete) && profile.repeatRound < profile.repeatLimit()) {
            profile.repeatRound++;
            profile.awaitingRound = true;
            activeThreadedProfile = profile;
            return;
        }

        activeThreadedProfile = null;
        if (profile.stageProfiling) {
            LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_REFLECTION_STAGES cumulative=true {}", engine.receptionReflectionStageSummary());
            LOGGER.info("[SPECTRA-PROFILE] WORKER_PATH_STAGES {}", FrequencySableReceptionSnapshot.endStageProfiling());
        }
        engine.shutdown();
    }

    private static double relativeMs(long start, long end) {
        return end >= start && end != 0L ? (end - start) * 1.0e-6 : Double.NaN;
    }

    private static void onThreadedProfileTick(LevelTickEvent.Post event) {
        ThreadedProfile profile = activeThreadedProfile;

        if (profile == null || event.getLevel() != profile.level) {
            return;
        }

        long start = System.nanoTime();

        try {
            if (profile.awaitingRound) {
                profile.awaitingRound = false;
                prepareRepeatedRound(profile);
                submitProfileRound(profile, true);
                start = System.nanoTime();
            }
            profile.engine.processCompletedReceptionBatches();
            profile.completionNanos += System.nanoTime() - start;

            if (profile.streamingValidation) profile.heapPeak = Math.max(profile.heapPeak, usedHeapBytes());
            if (profile.engine.pendingReceptionBatchCount() == 0) {
                finishThreadedProfile(profile, false);
            } else if (profile.streamingValidation ? System.nanoTime() - profile.startedNanos >= LARGE_PRODUCTION_TIMEOUT_NANOS : profile.level.getGameTime() - profile.startedTick >= 600) {
                finishThreadedProfile(profile, true);
            }
        } catch (RuntimeException exception) {
            LOGGER.error("Threaded reception profiling failed", exception);
            activeThreadedProfile = null;
            if (profile.stageProfiling) {
                FrequencySableReceptionSnapshot.endStageProfiling();
            }
            profile.engine.shutdown();
        }
    }

    private static Vec3 compactPoint(Vec3 origin, java.util.Random random) {
        return origin.add((2.0 * random.nextDouble() - 1.0) * 2.0, (2.0 * random.nextDouble() - 1.0) * 0.4, (2.0 * random.nextDouble() - 1.0) * 2.0);
    }

    private static long mixFingerprint(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private static long usedHeapBytes() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static void fingerprintBatch(ThreadedProfile profile, FrequencyReceptionBatch batch) {
        long receiver = mixFingerprint(batch.capturedReceiverPosition().hashCode());
        for (int i = 0; i < batch.size(); i++) {
            double amplitude = batch.receivedAmplitude(i), delay = batch.travelTimeSeconds(i), phase = batch.receivedPhaseRadians(i);
            if (!Double.isFinite(amplitude) || !Double.isFinite(delay) || !Double.isFinite(phase)) profile.invalidResults++;
            long pair = receiver ^ mixFingerprint(batch.emitter(i).position().hashCode());
            long hash = mixFingerprint(pair ^ mixFingerprint(Double.doubleToLongBits(amplitude)) ^ Long.rotateLeft(mixFingerprint(Double.doubleToLongBits(delay)), 17) ^ Long.rotateLeft(mixFingerprint(Double.doubleToLongBits(phase)), 39));
            profile.fingerprintSum += hash;
            profile.fingerprintXor ^= hash;
            if (profile.spectralStress()) {
                var spectral = batch.spectralArrivals(i);
                if (spectral.isEmpty()) continue;
                for (var arrival : spectral.get().arrivals()) {
                    double f = arrival.frequencyHz(), a = arrival.filteredCenterAmplitude(), t = arrival.delaySeconds();
                    if (!(f > 0.0 && Double.isFinite(f) && Double.isFinite(a) && Double.isFinite(t))) profile.invalidResults++;
                    profile.motionArrivals++;
                    if (f != batch.signal(i).frequencyHz()) profile.shiftedArrivals++;
                    long component = mixFingerprint(pair ^ mixFingerprint(Double.doubleToLongBits(f)) ^ Long.rotateLeft(mixFingerprint(Double.doubleToLongBits(a)), 17) ^ Long.rotateLeft(mixFingerprint(Double.doubleToLongBits(t)), 39));
                    profile.motionFingerprintSum += component;
                    profile.motionFingerprintXor ^= component;
                }
            }
        }
    }

    private static void logProductionFingerprint(ThreadedProfile profile) {
        if (profile.validationBatches != null) {
            for (var batch : profile.validationBatches) fingerprintBatch(profile, batch);
        }

        if (profile.repeated()) LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_RESULT order={} round={} callbacks={} invalid={} fingerprintSum={} fingerprintXor={}", profile.productionOrder, profile.repeatRound, profile.callbacks, profile.invalidResults, Long.toUnsignedString(profile.fingerprintSum, 16), Long.toUnsignedString(profile.fingerprintXor, 16));
        else LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_RESULT order={} callbacks={} invalid={} fingerprintSum={} fingerprintXor={}", profile.productionOrder, profile.callbacks, profile.invalidResults, Long.toUnsignedString(profile.fingerprintSum, 16), Long.toUnsignedString(profile.fingerprintXor, 16));
        if (profile.spectralStress()) LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_MOTION_RESULT order={} round={} arrivals={} shiftedArrivals={} fingerprintSum={} fingerprintXor={}", profile.productionOrder, profile.repeatRound, profile.motionArrivals, profile.shiftedArrivals, Long.toUnsignedString(profile.motionFingerprintSum, 16), Long.toUnsignedString(profile.motionFingerprintXor, 16));
    }

    private static int stopThreadedProfile(CommandSourceStack source) {
        ThreadedProfile profile = activeThreadedProfile;
        if (profile == null) {
            source.sendFailure(Component.literal("No threaded reception profile is running"));
            return 0;
        }

        activeThreadedProfile = null;
        if (profile.stageProfiling) FrequencySableReceptionSnapshot.endStageProfiling();
        profile.engine.shutdown();
        LOGGER.info("[SPECTRA-PROFILE] STOPPED order={} round={} callbacks={}", profile.productionOrder, profile.repeatRound, profile.callbacks);
        source.sendSuccess(() -> Component.literal("Threaded reception profile stopped"), false);
        return 1;
    }

    private static void finishThreadedProfile(ThreadedProfile profile, boolean timedOut) {
        if (activeThreadedProfile == profile) {
            activeThreadedProfile = null;
        }

        if (profile.repeated()) {
            finishRepeatedRound(profile, timedOut);
            return;
        }

        try {
            double submitMs = profile.submitNanos / 1_000_000.0;
            double completionMs = profile.engine.receptionMainProcessingMs();
            double tickEventMs = profile.completionNanos / 1_000_000.0;
            double mainMs = submitMs + completionMs;
            double detectionWallMs = (System.nanoTime() - profile.startedNanos) * 1.0e-6;
            double wallMs = !timedOut && profile.lastCallbackNanos != 0L ? (profile.lastCallbackNanos - profile.startedNanos) * 1.0e-6 : detectionWallMs;

            long lastWorkerNanos = profile.engine.receptionLastWorkerCompletionNanos();

            double lastWorkerDoneMs = lastWorkerNanos == 0L ? Double.NaN : (lastWorkerNanos - profile.startedNanos) * 1.0e-6;
            double lastCallbackMs = profile.lastCallbackNanos == 0L ? Double.NaN : (profile.lastCallbackNanos - profile.startedNanos) * 1.0e-6;
            double workerToCallbackMs = lastWorkerNanos == 0L || profile.lastCallbackNanos == 0L ? Double.NaN : (profile.lastCallbackNanos - lastWorkerNanos) * 1.0e-6;

            long[] expectedCallbacks = {0L};

            for (Receiver receiver : profile.receiverSamples) {
                profile.engine.forEachMatchingInRange(receiver, RANGE, (emitter, signal, distanceSquared) -> expectedCallbacks[0]++);
            }

            if (profile.callbacks != expectedCallbacks[0]) wallMs = detectionWallMs;
            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] THREADED_RECEPTION status=%s emitters=%d receivers=%d threads=%d queued=%d immediateCallbacks=%d expectedCallbacks=%d actualCallbacks=%d offThread=%s submitMainMs=%.3f completionMainMs=%.3f totalMainMs=%.3f wallMs=%.3f detectionWallMs=%.3f submitAllocated=%d B", timedOut ? "TIMEOUT" : profile.callbacks == expectedCallbacks[0] ? "COMPLETE" : "INCOMPLETE", profile.emitters, profile.receivers, FrequencyMaterialConfig.workerThreads(), profile.queued, profile.immediateCallbacks, expectedCallbacks[0], profile.callbacks, profile.offThread, submitMs, completionMs, mainMs, wallMs, detectionWallMs, profile.submitAllocated));
            LOGGER.info("[SPECTRA-PROFILE] MAIN_THREAD_ACCOUNTING tickEventMs={} allReceptionProcessingMs={}", String.format(Locale.ROOT, "%.3f", tickEventMs), String.format(Locale.ROOT, "%.3f", completionMs));
            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] FINAL_DELIVERY lastWorkerDoneMs=%.3f lastCallbackMs=%.3f workerToLastCallbackMs=%.3f", lastWorkerDoneMs, lastCallbackMs, workerToCallbackMs));
            LOGGER.info("[SPECTRA-PROFILE] SHARED_RECEPTION submittedBatches={} inFlightBatches={} peakInFlightBatches={} outstandingRequests={}", profile.engine.submittedReceptionBatchCount(), profile.engine.inFlightReceptionBatchCount(), profile.engine.peakInFlightReceptionBatchCount(), profile.engine.pendingReceptionBatchCount());

            var stages = profile.engine.receptionTimings();
            int workers = Math.max(1, FrequencyMaterialConfig.workerThreads());
            double occupancy = wallMs > 0.0 ? 100.0 * stages.workerThreadRunMs() / (workers * wallMs) : 0.0;

            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] WORKER_UTILIZATION estimatedTaskOccupancyPct=%.2f workerThreadRunMs=%.3f workerCapacityMs=%.3f", occupancy, stages.workerThreadRunMs(), workers * wallMs));
            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] WORKER_CPU measuredCpuMs=%.3f taskElapsedMs=%.3f", profile.engine.receptionWorkerCpuMs(), stages.workerThreadRunMs()));
            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] RECEPTION_STAGES prepareMs=%.3f snapshotMs=%.3f validationMs=%.3f deliveryMs=%.3f synchronousMs=%.3f workerThreadRunMs=%.3f p95ActiveTickMs=%.3f maxActiveTickMs=%.3f activeTicks=%d adaptiveSyncRequests=%d materialValidationMs=%.3f emitterValidationMs=%.3f", stages.prepareMs(), stages.snapshotMs(), stages.validationMs(), stages.deliveryMs(), stages.synchronousMs(), stages.workerThreadRunMs(), stages.p95ActiveTickMs(), stages.maxActiveTickMs(), stages.activeTicks(), stages.adaptiveSyncRequests(), stages.materialValidationMs(), stages.emitterValidationMs()));
            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] SNAPSHOT_CAPTURE pathsMs=%.3f worldMs=%.3f otherMs=%.3f", stages.snapshotPathsMs(), stages.snapshotWorldMs(), Math.max(0.0, stages.snapshotMs() - stages.snapshotPathsMs() - stages.snapshotWorldMs())));

            var dense = profile.engine.denseReceptionDiagnostics();
            LOGGER.info("[SPECTRA-PROFILE] DENSE_SNAPSHOT eligibleBatches={} blockedLive={} blockedPartial={} shipChecksRequired={} blockedRevision={} fastReceivers={} fastPaths={} boundsMs={} inputsMs={}", dense.eligibleBatches(), dense.blockedLive(), dense.blockedPartial(), dense.blockedShips(), dense.blockedRevision(), dense.fastReceivers(), dense.fastPaths(), String.format(Locale.ROOT, "%.3f", dense.boundsMs()), String.format(Locale.ROOT, "%.3f", dense.inputsMs()));
            LOGGER.info("[SPECTRA-PROFILE] SHARED_EMITTER_FRAME {}", profile.engine.sharedEmitterFrameSummary());
            LOGGER.info("[SPECTRA-PROFILE] SNAPSHOT_PATH_SAMPLES {}", profile.engine.receptionPathSamplesSummary());
            LOGGER.info("[SPECTRA-PROFILE] WORKER_SAMPLES {}", profile.engine.receptionWorkerSamplesSummary());
            LOGGER.info("[SPECTRA-PROFILE] WORKER_PIPELINE {}", profile.engine.receptionWorkerPipelineSummary());
            LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_REFLECTION_ORDER {}", profile.engine.receptionOrderSummary());
            LOGGER.info("[SPECTRA-PROFILE] RECEPTION_INVALIDATIONS {}", profile.engine.receptionInvalidationSummary());
            LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_REFLECTION_CACHE {}", profile.engine.receptionReflectionCacheSummary());
            LOGGER.info("[SPECTRA-PROFILE] STATIONARY_REFLECTION_CACHE {}", profile.engine.stationaryReflectionCacheStats().summary());
            LOGGER.info("[SPECTRA-PROFILE] SHIP_GEOMETRY_PREPARATION cumulative=true {}", profile.engine.shipReflectionGeometrySummary());
            if (profile.validationBatches != null && profile.stageProfiling) LOGGER.info("[SPECTRA-PROFILE] PRODUCTION_REFLECTION_STAGES {}", profile.engine.receptionReflectionStageSummary());
            if (profile.validationBatches != null) logProductionFingerprint(profile);
            LOGGER.info("[SPECTRA-PROFILE] WORKER_QUEUE_DIAGNOSTICS {}", profile.engine.receptionWorkerDiagnostics());
            if (profile.stageProfiling) {
                LOGGER.info("[SPECTRA-PROFILE] WORKER_PATH_STAGES {}", FrequencySableReceptionSnapshot.endStageProfiling());
            }

            LOGGER.info("[SPECTRA-PROFILE] RECEPTION_WAKEUPS {}", profile.engine.receptionWakeupDiagnostics().summary());
            var scheduler = profile.engine.receptionSchedulerDiagnostics();
            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] RECEPTION_SCHEDULER headBlockedTicks=%d readyBehindHeadTicks=%d peakReadyBehindHead=%d overBudgetTicks=%d worstTickPrepareMs=%.3f worstTickSnapshotMs=%.3f worstTickValidationMs=%.3f worstTickDeliveryMs=%.3f worstTickSyncMs=%.3f worstTickOtherMs=%.3f maxSingleValidationMs=%.3f maxSingleDeliveryMs=%.3f maxSingleSyncMs=%.3f", scheduler.headBlockedTicks(), scheduler.readyBehindHeadTicks(), scheduler.peakReadyBehindHead(), scheduler.overBudgetTicks(), scheduler.worstTickPrepareMs(), scheduler.worstTickSnapshotMs(), scheduler.worstTickValidationMs(), scheduler.worstTickDeliveryMs(), scheduler.worstTickSyncMs(), scheduler.worstTickOtherMs(), scheduler.maxSingleValidationMs(), scheduler.maxSingleDeliveryMs(), scheduler.maxSingleSyncMs()));

            LOGGER.info("[SPECTRA-PROFILE] RECEPTION_RETRY_LIMIT exhaustedReflectionRequests={}", profile.engine.exhaustedReflectionRequests());
            LOGGER.info("[SPECTRA-PROFILE] RECEPTION_MOTION_CANCELLATION cumulative=true {}", profile.engine.receptionMotionExpirySummary());
            var freshness = profile.engine.receptionFreshnessDiagnostics();
            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] RECEPTION_FRESHNESS deliveredQueries=%d avgCaptureToDeliveryMs=%.3f maxCaptureToDeliveryMs=%.3f avgAgeTicks=%.3f maxAgeTicks=%d supersededRequests=%d staleRetries=%d", freshness.deliveredQueries(), freshness.averageCaptureToDeliveryMs(), freshness.maxCaptureToDeliveryMs(), freshness.averageAgeTicks(), freshness.maxAgeTicks(), freshness.supersededRequests(), freshness.staleRetries()));

            if (timedOut || profile.callbacks != expectedCallbacks[0] || profile.offThread) {
                LOGGER.warn("[SPECTRA-PROFILE] Threaded reception did not match the expected callback count or thread requirements");
            }
        } finally {
            if (profile.stageProfiling) {
                FrequencySableReceptionSnapshot.endStageProfiling();
            }
            profile.engine.shutdown();
        }
    }

    private static void onThreadedProfileLevelUnload(LevelEvent.Unload event) {
        ThreadedProfile profile = activeThreadedProfile;

        if (profile != null && event.getLevel() == profile.level) {
            activeThreadedProfile = null;
            if (profile.stageProfiling) {
                FrequencySableReceptionSnapshot.endStageProfiling();
            }
            profile.engine.shutdown();
        }
    }

    private static void onThreadedProfileServerStopped(ServerStoppedEvent event) {
        ThreadedProfile profile = activeThreadedProfile;

        if (profile != null && profile.level.getServer() == event.getServer()) {
            activeThreadedProfile = null;
            if (profile.stageProfiling) {
                FrequencySableReceptionSnapshot.endStageProfiling();
            }
            profile.engine.shutdown();
        }
    }

    private static int profileReceivers(CommandSourceStack source, int emitterCount, int receiverCount) {
        ServerLevel level = source.getLevel();
        FrequencyEngine engine = new FrequencyEngine(level);
        double[] sink = {0.0};

        try {
            Vec3 origin = source.getPosition();
            FrequencySignal signal = new FrequencySignal(FREQUENCY, 1.0, 0.0, 343.0);

            Vec3[] emitterPositions = new Vec3[emitterCount];
            for (int i = 0; i < emitterCount; i++) {
                Vec3 position = origin.add(i % 21 - 10, (i / 441) % 21 - 10, (i / 21) % 21 - 10);
                engine.registerChunkBound(net.minecraft.core.BlockPos.containing(position), new Emitter(position, signal));
                emitterPositions[i] = position;
            }

            int samples = receiverCount > 32 ? 3 : 5;
            Receiver[] stationary = new Receiver[receiverCount];
            Receiver[][] stationaryFrames = new Receiver[samples][];
            Receiver[][] movingFrames = new Receiver[samples][receiverCount];

            for (int i = 0; i < receiverCount; i++) {
                double x = receiverCount > 32 ? i % 32 - 15.5 : (i % 8 - 3.5) * 3.0;
                double z = receiverCount > 32 ? i / 32 - 15.5 : (i / 8 - 1.5) * 3.0;

                stationary[i] = new Receiver(origin.add(x, 0.0, z), FREQUENCY, 0.0);
                for (int frame = 0; frame < movingFrames.length; frame++) {
                    movingFrames[frame][i] = new Receiver(origin.add(x + (frame + 1) * 0.25, 0.0, z + (frame + 1) * 0.125), FREQUENCY, 0.0);
                }
            }

            Arrays.fill(stationaryFrames, stationary);
            FrequencyMatchConsumer matching = (emitter, current, distanceSquared) -> sink[0] += distanceSquared;
            FrequencyReceptionConsumer reception = (emitter, current, distanceSquared, amplitude, travelTime, receivedPhase) -> sink[0] += amplitude + travelTime;
            ThreadMXBean memory = memoryBean();

            LOGGER.info("[SPECTRA-PROFILE] MULTI_RECEIVER_SETUP emitters={} receivers={} pairsPerSweep={} range={}", emitterCount, receiverCount, (long) emitterCount * receiverCount, RANGE);
            measureReceiverSweeps("MULTI_RECEIVER_SPATIAL", engine, stationaryFrames, matching, null, memory);

            for (int warmup = 0; warmup < 2; warmup++) {
                for (Receiver receiver : stationary) {
                    engine.forEachReceivedInRange(receiver, RANGE, reception);
                }
            }

            measureReceiverSweeps("MULTI_RECEIVER_STATIC", engine, stationaryFrames, null, reception, memory);
            measureReceiverSweeps("MULTI_RECEIVER_MOVING", engine, movingFrames, null, reception, memory);

            int diagnosticReceivers = Math.min(receiverCount, 128);
            FrequencyMaterialAttenuation.MaterialSegmentConsumer discard = (material, from, to, axes) -> {};
            MinecraftCombinedWavePath diagnosticWave = new MinecraftCombinedWavePath(new MinecraftMaterialPropagation(level), new MinecraftWaveMediumResolver(new WaveMedium(343.0, 1.0, 0.0), java.util.Map.of(FrequencyMaterialClassifier.STONE, new WaveMedium(3000.0, 3.0, 0.0), FrequencyMaterialClassifier.METAL, new WaveMedium(3000.0, 6.0, 0.0)), java.util.List.of()));

            Runnable rawWorld = () -> {
                for (int i = 0; i < diagnosticReceivers; i++) {
                    Vec3 end = stationary[i].position();

                    for (Vec3 start : emitterPositions) {
                        double result = FrequencyMaterialAttenuation.factorWithMaterials(level, start, end, discard);
                        if (Double.isFinite(result)) {
                            sink[0] += result;
                        }
                    }
                }
            };

            MinecraftMaterialPropagation diagnosticBatch = new MinecraftMaterialPropagation(level);
            Runnable rawWorldBatched = () -> {
                for (int i = 0; i < diagnosticReceivers; i++) {
                    Vec3 end = stationary[i].position();

                    diagnosticBatch.beginReceptionChunkBatch();
                    try {
                        for (Vec3 start : emitterPositions) {
                            double result = FrequencyMaterialAttenuation.factorWithMaterials(level, start, end, discard);
                            if (Double.isFinite(result)) {
                                sink[0] += result;
                            }
                        }
                    } finally {
                        diagnosticBatch.endReceptionChunkBatch();
                    }
                }
            };

            Runnable rawFactorOnly = () -> {
                for (int i = 0; i < diagnosticReceivers; i++) {
                    Vec3 end = stationary[i].position();

                    for (Vec3 start : emitterPositions) {
                        double result = FrequencyMaterialAttenuation.factor(level, start, end);
                        if (Double.isFinite(result)) {
                            sink[0] += result;
                        }
                    }
                }
            };

            var chunkSource = level.getChunkSource();

            Runnable chunkLookupOnly = () -> {
                for (int i = 0; i < diagnosticReceivers; i++) {
                    for (Vec3 start : emitterPositions) {
                        int chunkX = ((int) Math.floor(start.x)) >> 4;
                        int chunkZ = ((int) Math.floor(start.z)) >> 4;

                        var chunk = chunkSource.getChunkNow(chunkX, chunkZ);
                        if (chunk != null) {
                            sink[0] += chunk.getPos().x;
                        }
                    }
                }
            };

            Runnable cachedWorld = () -> {
                for (int i = 0; i < diagnosticReceivers; i++) {
                    Vec3 end = stationary[i].position();

                    for (Vec3 start : emitterPositions) {
                        double result = diagnosticWave.evaluate(start, end, java.util.List.of(), FREQUENCY, true);
                        if (Double.isFinite(result)) {
                            sink[0] += result;
                        }
                    }
                }
            };

            Runnable fullReception = () -> {
                for (int i = 0; i < diagnosticReceivers; i++) {
                    engine.forEachReceivedInRange(stationary[i], RANGE, reception);
                }
            };

            measurePathDiagnostic("RAW_WORLD_PATH", rawWorld, diagnosticReceivers, emitterCount, memory);
            measurePathDiagnostic("RAW_WORLD_BATCHED", rawWorldBatched, diagnosticReceivers, emitterCount, memory);
            measurePathDiagnostic("CHUNK_LOOKUP_ONLY", chunkLookupOnly, diagnosticReceivers, emitterCount, memory);
            measurePathDiagnostic("RAW_FACTOR_ONLY", rawFactorOnly, diagnosticReceivers, emitterCount, memory);
            measurePathDiagnostic("CACHED_WORLD_WAVE", cachedWorld, diagnosticReceivers, emitterCount, memory);
            measurePathDiagnostic("FULL_RECEPTION_SAMPLE", fullReception, diagnosticReceivers, emitterCount, memory);

            profileTraversal("RAW_FACTOR_ONLY", rawFactorOnly);
            profileTraversal("RAW_WORLD_BATCHED", rawWorldBatched);
            profileTraversal("FULL_RECEPTION_SAMPLE", fullReception);

            checksum = sink[0];
            source.sendSuccess(() -> Component.literal("Multi-receiver profiling complete. Results in latest.log."), false);

            return 1;
        } finally {
            engine.shutdown();
        }
    }

    private static void measureReceiverSweeps(String stage, FrequencyEngine engine, Receiver[][] frames, FrequencyMatchConsumer matching, FrequencyReceptionConsumer reception, ThreadMXBean memory) {
        double[] times = new double[frames.length];
        double[] allocations = new double[frames.length];
        long threadId = Thread.currentThread().threadId();
        var cacheBefore = engine.materialCacheStats();

        for (int sample = 0; sample < frames.length; sample++) {
            long beforeBytes = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId);
            long start = System.nanoTime();

            for (Receiver receiver : frames[sample]) {
                if (reception != null) {
                    engine.forEachReceivedInRange(receiver, RANGE, reception);
                } else {
                    engine.forEachMatchingInRange(receiver, RANGE, matching);
                }
            }

            times[sample] = (System.nanoTime() - start) / 1_000_000.0;
            allocations[sample] = memory == null ? -1.0 : memory.getThreadAllocatedBytes(threadId) - beforeBytes;
        }

        Arrays.sort(times);
        Arrays.sort(allocations);

        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] stage=%s receivers=%d median=%.3f ms/sweep allocated=%.1f B/sweep", stage, frames[0].length, times[times.length / 2], allocations[allocations.length / 2]));
        var cacheAfter = engine.materialCacheStats();
        LOGGER.info("[SPECTRA-PROFILE] stage={} cacheHits={} coldMisses={} traceBuilds={} evictions={} entries={}", stage, cacheAfter.cacheHits() - cacheBefore.cacheHits(), cacheAfter.coldMisses() - cacheBefore.coldMisses(), cacheAfter.traceBuilds() - cacheBefore.traceBuilds(), cacheAfter.evictions() - cacheBefore.evictions(), cacheAfter.entries());
    }

    private static void profileTraversal(String stage, Runnable task) {
        FrequencyMaterialAttenuation.TraversalStats stats = FrequencyMaterialAttenuation.beginTraversalStats();

        try {
            task.run();
        } finally {
            FrequencyMaterialAttenuation.endTraversalStats();
        }

        LOGGER.info("[SPECTRA-PROFILE] stage={} traversal={}", stage, stats);
    }

    private static void measurePathDiagnostic(String stage, Runnable task, int receivers, int emitters, ThreadMXBean memory) {
        double[] times = new double[3];
        double[] allocations = new double[3];
        long threadId = Thread.currentThread().threadId();

        task.run();

        for (int i = 0; i < times.length; i++) {
            long before = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId);
            long start = System.nanoTime();

            task.run();

            times[i] = (System.nanoTime() - start) / 1_000_000.0;
            allocations[i] = memory == null ? -1.0 : memory.getThreadAllocatedBytes(threadId) - before;
        }

        Arrays.sort(times);
        Arrays.sort(allocations);

        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] stage=%s paths=%d median=%.3f ms allocated=%.1f B", stage, (long) receivers * emitters, times[1], allocations[1]));
    }

    private static int profileMaterialLookups(CommandSourceStack source) {
        ServerLevel level = source.getLevel();
        Vec3 origin = source.getPosition();

        BlockState[] states = new BlockState[256];
        int centerX = (int) Math.floor(origin.x);
        int centerY = (int) Math.floor(origin.y);
        int centerZ = (int) Math.floor(origin.z);
        int minY = level.getMinBuildHeight();
        int maxY = level.getMaxBuildHeight();

        int loaded = 0;

        for (int i = 0; i < states.length; i++) {
            int x = centerX + ((i & 15) << 1) - 15;
            int z = centerZ + ((i >> 4) << 1) - 15;
            int y = Math.max(minY, Math.min(maxY - 1, centerY + ((i * 7) & 15) - 8));

            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            BlockState state = Blocks.AIR.defaultBlockState();

            if (chunk != null) {
                LevelChunkSection[] sections = chunk.getSections();
                int index = (y >> 4) - (minY >> 4);

                if (index >= 0 && index < sections.length && sections[index] != null) {
                    state = sections[index].getBlockState(x & 15, y & 15, z & 15);
                    loaded++;
                }
            }

            states[i] = state;
        }

        int capacity = Block.BLOCK_STATE_REGISTRY.size();
        double[] losses = new double[capacity];
        ResourceLocation[] materials = new ResourceLocation[capacity];

        java.util.Set<BlockState> distinct = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (BlockState state : states) {
            int id = Block.BLOCK_STATE_REGISTRY.getId(state);

            if (id < 0 || id >= capacity) {
                throw new IllegalStateException("Unregistered block state");
            }

            losses[id] = FrequencyMaterialRules.decibelsPerMeter(state);
            materials[id] = FrequencyMaterialClassifier.classify(state);
            distinct.add(state);
        }

        final int iterations = 1_000_000;

        Runnable[] tasks = {
                () -> {
                    double sum = 0.0;
                    for (int i = 0; i < iterations; i++) {
                        sum += FrequencyMaterialRules.decibelsPerMeter(states[i & 255]);
                    }
                    checksum = sum;
                },
                () -> {
                    double sum = 0.0;
                    for (int i = 0; i < iterations; i++) {
                        int id = Block.BLOCK_STATE_REGISTRY.getId(states[i & 255]);
                        sum += losses[id];
                    }
                    checksum = sum;
                },
                () -> {
                    int count = 0;
                    for (int i = 0; i < iterations; i++) {
                        if (FrequencyMaterialClassifier.classify(states[i & 255]) == FrequencyMaterialClassifier.AIR) {
                            count++;
                        }
                    }
                    checksum = count;
                },
                () -> {
                    int count = 0;
                    for (int i = 0; i < iterations; i++) {
                        int id = Block.BLOCK_STATE_REGISTRY.getId(states[i & 255]);
                        if (materials[id] == FrequencyMaterialClassifier.AIR) {
                            count++;
                        }
                    }
                    checksum = count;
                }
        };

        String[] names = {"MATERIAL_HASH_LOSS", "MATERIAL_ARRAY_LOSS", "MATERIAL_HASH_CLASSIFY", "MATERIAL_ARRAY_CLASSIFY"};
        for (int i = 0; i < 32; i++) {
            tasks[i & 3].run();
        }

        double[][] times = new double[tasks.length][7];

        for (int sample = 0; sample < 7; sample++) {
            for (int turn = 0; turn < tasks.length; turn++) {
                int mode = (sample + turn) & 3;
                long start = System.nanoTime();
                tasks[mode].run();
                times[mode][sample] = (System.nanoTime() - start) / (double) iterations;
            }
        }

        LOGGER.info("[SPECTRA-PROFILE] MATERIAL_LOOKUP samples={} loaded={} distinctStates={}", states.length, loaded, distinct.size());

        for (int mode = 0; mode < tasks.length; mode++) {
            Arrays.sort(times[mode]);
            LOGGER.info("[SPECTRA-PROFILE] stage={} median={} ns/lookup", names[mode], String.format(Locale.ROOT, "%.3f", times[mode][3]));
        }

        source.sendSuccess(() -> Component.literal("Material lookup profiling complete. Results in latest.log."), false);

        return 1;
    }

    private static ThreadMXBean memoryBean() {
        if (!(ManagementFactory.getThreadMXBean() instanceof ThreadMXBean bean) || !bean.isThreadAllocatedMemorySupported()) {
            return null;
        }

        if (!bean.isThreadAllocatedMemoryEnabled()) {
            bean.setThreadAllocatedMemoryEnabled(true);
        }

        return bean;
    }

    private static void compareSpatialStrategies(int count, Runnable spatial, Runnable indexedSpatial, ThreadMXBean memory) {
        Runnable[] tasks = {spatial, indexedSpatial};
        String[] names = {"SPATIAL_PAIRED", "SPATIAL_INDEX_SNAPSHOT_PAIRED"};

        int samples = 9;
        int repetitions = 32;
        double[][] times = new double[2][samples];
        double[][] allocations = new double[2][samples];
        long threadId = Thread.currentThread().threadId();

        for (int i = 0; i < 160; i++) {
            tasks[i & 1].run();
        }

        for (int sample = 0; sample < samples; sample++) {
            for (int turn = 0; turn < 2; turn++) {
                int mode = (sample + turn) & 1;
                Runnable task = tasks[mode];

                long before = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId);
                long start = System.nanoTime();

                for (int i = 0; i < repetitions; i++) {
                    task.run();
                }

                long elapsed = System.nanoTime() - start;
                long after = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId);

                times[mode][sample] = elapsed / (repetitions * 1000.0);
                allocations[mode][sample] = memory == null ? -1.0 : (after - before) / (double) repetitions;
            }
        }

        for (int mode = 0; mode < tasks.length; mode++) {
            Arrays.sort(times[mode]);
            Arrays.sort(allocations[mode]);

            LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] emitters=%d stage=%s median=%.3f us/query allocated=%.1f bytes/query", count, names[mode], times[mode][samples / 2], allocations[mode][samples / 2]));
        }
    }

    private static void measure(int count, String stage, Runnable task, ThreadMXBean memory) {
        for (int i = 0; i < 20; i++) {
            task.run();
        }

        double[] samples = new double[9];
        double allocated = 0.0;
        long threadId = Thread.currentThread().threadId();

        for (int i = 0; i < samples.length; i++) {
            long beforeBytes = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId);

            long start = System.nanoTime();
            task.run();
            long elapsed = System.nanoTime() - start;

            long afterBytes = memory == null ? -1L : memory.getThreadAllocatedBytes(threadId);

            samples[i] = elapsed / 1000.0;

            if (memory != null) {
                allocated += afterBytes - beforeBytes;
            }
        }

        Arrays.sort(samples);

        double bytesPerQuery = memory == null ? -1.0 : allocated / samples.length;
        LOGGER.info(String.format(Locale.ROOT, "[SPECTRA-PROFILE] emitters=%d stage=%s median=%.3f us/query allocated=%.1f bytes/query", count, stage, samples[samples.length / 2], bytesPerQuery));
    }
}