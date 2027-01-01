package com.krimzik.spectra.dev;

import com.krimzik.spectra.spectra;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.FrequencyEngine;
import com.krimzik.spectra.api.consumers.FrequencyReceptionBatchConsumer;
import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyEndpoint;
import com.krimzik.spectra.api.TRx.MountedFrequencyEndpoint;
import com.krimzik.spectra.api.FrequencySpectralReception;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.material.FrequencySignalStrengthCurve;
import com.krimzik.spectra.api.FrequencyReceptionQuality;
import com.krimzik.spectra.api.FrequencyReceptionBatch;
import com.krimzik.spectra.api.RawWaveTrace;
import com.krimzik.spectra.api.FrequencySpace;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import com.krimzik.spectra.api.material.FrequencyMaterialAttenuation;
import com.krimzik.spectra.api.material.FrequencyMaterialRules;
import com.krimzik.spectra.api.material.FrequencyMaterialClassifier;
import com.mojang.logging.LogUtils;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.FrequencySignalPathDetail;
import com.krimzik.spectra.api.material.FrequencySignalPathDetail.Span;
import com.krimzik.spectra.compat.sable.SableStructureAccess;
import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.SubLevelAccess;
import dev.ryanhcode.sable.companion.math.BoundingBox3d;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

public final class FrequencySignalVisualization {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int MAX_PACKET_TRACES = 16384;
    private static final int TRACES_PER_REPLY = 16;
    public static final int RANGE = 256;
    public static final int MAX_PLAYER_DISTANCE = 256;
    public static final int FAST_REFRESH_TICKS = 1;
    public static final int CROWDED_REFRESH_TICKS = 1;
    public static final int RANGE_SEGMENTS = 48;
    public static final int RANGE_REFRESH_TICKS = 20;
    private static final int RANGE_RAYS_PER_TICK = 4;
    private static final int RANGE_REPLY_TICKS = 2;
    private static final int VIEW_TIMEOUT_TICKS = 100;
    private static final int ENDPOINT_TRANSITION_TICKS = 60;
    private static final double VIEW_CHANGE_RADIUS = RANGE + 32.0;
    private static final double RANGE_POSE_TOLERANCE = 0.001;
    public static final int RANGE_SAMPLE_SPACING = 8;
    public static final int RANGE_SAMPLES = RANGE / RANGE_SAMPLE_SPACING + 1;
    public static final byte SAMPLE_PENDING = 0, SAMPLE_BELOW = 1, SAMPLE_ABOVE = 2, SAMPLE_UNKNOWN = 3;
    public static final int SAMPLE_REFRESHING = 4;
    private static final int RANGE_IN_FLIGHT = 16;
    private static final double RANGE_DEPENDENCY_PADDING = VIEW_CHANGE_RADIUS - RANGE;
    private static final long RANGE_BUDGET_NANOS = 2_000_000L;
    public static final double RANGE_DEFAULT_MIN_AMPLITUDE = 0.01;

    public static final byte OK = 0;
    public static final byte INVALID_RECEIVER = 1;
    public static final byte TOO_FAR = 3;
    public static final byte NOT_ALLOWED = 4;
    public static final byte INVALIDATED = 5;
    public static final byte ENDPOINT_TRANSITION = 6;
    public static final byte REFRESHING = 7;

    private static final Map<UUID, ViewWatch> VIEWS = new HashMap<>();
    private static final Map<UUID, RangeScan> RANGE_SCANS = new HashMap<>();
    private static Consumer<Reply> clientReceiver = unused -> {};
    private static Consumer<RangeReply> rangeReceiver = unused -> {};

    private FrequencySignalVisualization() {}

    public static void register(IEventBus modBus) {
        modBus.addListener(FrequencySignalVisualization::registerPayloads);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::onLogout);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::onCommands);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::tickRangeScans);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::onLevelUnload);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::onChunkUnload);
    }

    public static void setClientReceiver(Consumer<Reply> receiver) {
        clientReceiver = receiver;
    }

    public static void setRangeReceiver(Consumer<RangeReply> receiver) {
        rangeReceiver = receiver;
    }

    public static float relativeStrength(double amplitude, double strongest) {
        if (!(strongest > 0.0) || !Double.isFinite(strongest) || !(amplitude > 0.0) || !Double.isFinite(amplitude)) return 0.0f;
        return (float) Math.pow(Math.min(1.0, amplitude / strongest), 0.45);
    }

    public static int refreshInterval(int signals) {
        return FAST_REFRESH_TICKS;
    }

    public static BlockPos emitterPlotPos(Vec3 position) {
        return BlockPos.containing(position);
    }

    public static boolean withinViewerRange(Level level, Vec3 viewer, BlockPos receiverPos) {
        return FrequencySpace.distanceSquaredMeters(level, viewer, Vec3.atCenterOf(receiverPos)) <= (double) MAX_PLAYER_DISTANCE * MAX_PLAYER_DISTANCE;
    }

    static double mountedTargetDistance(Vec3 eye, Vec3 look, Vec3 position) {
        var delta = position.subtract(eye);
        double along = delta.dot(look);
        if (along < 0.0 || along > 8.0) return Double.POSITIVE_INFINITY;
        double offset = Math.max(0.0, delta.lengthSqr() - along * along);
        return offset <= 0.875 * 0.875 ? along : Double.POSITIVE_INFINITY;
    }

    private static FrequencyEndpoint selectMounted(ServerPlayer player, ServerLevel level, boolean receiver) {
        var eyeLocal = player.getEyePosition();
        var eye = FrequencySpace.worldPosition(level, eyeLocal);
        var direction = player.getLookAngle();
        var containing = SableCompanion.INSTANCE.getContaining(level, eyeLocal);
        var look = containing == null ? direction.normalize() : containing.logicalPose().transformPosition(eyeLocal.add(direction)).subtract(eye).normalize();
        FrequencyEndpoint[] selected = {null};
        double[] nearest = {Double.POSITIVE_INFINITY};
        FrequencyApi.get(level).forEachVisualEndpoint(receiver, endpoint -> {
            if (!(endpoint instanceof MountedFrequencyEndpoint)) return;
            if (receiver ? !(endpoint instanceof FrequencyReceiver rx && FrequencyDevReceiver.isDevEndpoint(rx)) : !(endpoint instanceof FrequencyEmitter tx && FrequencyDevTransmitter.isDevEmitter(tx) && tx.isEmitting())) return;
            var motion = endpoint.motionSnapshot(level);
            double distance = mountedTargetDistance(eye, look, new Vec3(motion.x(), motion.y(), motion.z()));
            if (distance < nearest[0]) {
                selected[0] = endpoint;
                nearest[0] = distance;
            }
        });
        return selected[0];
    }

    private static FrequencyEndpoint findEndpoint(ServerLevel level, boolean receiver, UUID id, Vec3 previous) {
        FrequencyEndpoint[] selected = {null};
        double[] nearest = {Double.POSITIVE_INFINITY};
        FrequencyApi.get(level).forEachVisualEndpoint(receiver, endpoint -> {
            if (!id.equals(FrequencyDevIdentity.id(endpoint))) return;
            double distance = previous == null ? 0.0 : endpointWorld(level, endpoint).distanceToSqr(previous);
            if (distance < nearest[0]) {
                selected[0] = endpoint;
                nearest[0] = distance;
            }
        });
        return selected[0];
    }

    private static Vec3 endpointWorld(ServerLevel level, FrequencyEndpoint endpoint) {
        var motion = endpoint.motionSnapshot(level);
        return new Vec3(motion.x(), motion.y(), motion.z());
    }

    private static EndpointAnchor anchor(ServerLevel level, FrequencyEndpoint endpoint) {
        var world = endpointWorld(level, endpoint);
        if (endpoint instanceof MountedFrequencyEndpoint mounted) {
            var state = mounted.mountedState();
            var local = state.localPosition();
            return new EndpointAnchor(emitterPlotPos(endpoint.position()), world, state.owner().getId(), state.owner().getUUID(), new Vec3(local.x(), local.y(), local.z()));
        }
        return new EndpointAnchor(emitterPlotPos(endpoint.position()), world, -1, null, null);
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("10");
        registrar.playToServer(StopQuery.TYPE, StopQuery.CODEC, (query, context) -> context.enqueueWork(() -> {
            if (context.player() instanceof ServerPlayer player) removeView(player.getUUID());
        }));
        registrar.playToServer(Query.TYPE, Query.CODEC, (query, context) -> context.enqueueWork(() -> handleQuery(query, context)));
        registrar.playToServer(RangeQuery.TYPE, RangeQuery.CODEC, (query, context) -> context.enqueueWork(() -> handleRangeQuery(query, context)));
        registrar.playToClient(RangeReply.TYPE, RangeReply.CODEC, (reply, context) -> context.enqueueWork(() -> rangeReceiver.accept(reply)));
        registrar.playToClient(Reply.TYPE, Reply.CODEC, (reply, context) -> context.enqueueWork(() -> clientReceiver.accept(reply)));
    }

    private static void onCommands(RegisterCommandsEvent event) {
        FrequencyCreateValidation.commands(event, VIEWS);
    }

    private static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        FrequencyCreateValidation.logout(event.getEntity().getUUID());
        removeView(event.getEntity().getUUID());
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            FrequencyCreateValidation.unload(level);
            VIEWS.values().removeIf(view -> {
                if (view.level != level) return false;
                view.retirePaths();
                return true;
            });
            RANGE_SCANS.values().removeIf(scan -> {
                if (scan.level != level) return false;
                scan.retire();
                return true;
            });
        }
    }

    private static void handleQuery(Query query, net.neoforged.neoforge.network.handling.IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }

        ServerLevel level = player.serverLevel();
        long tick = level.getGameTime();

        BlockPos pos = query.receiverPos();
        if (!player.hasPermissions(2)) {
            sendError(player, pos, NOT_ALLOWED, 0);
            return;
        }
        ViewWatch view = watch(player, level, pos, false, 0.0, query.mounted());
        view.resolve();
        FrequencyReceiver receiver = view.receiver();
        if (receiver == null) {
            if (view.waiting()) return;
            sendError(player, pos, INVALID_RECEIVER, 0);
            removeView(player.getUUID());
            return;
        }
        if (!view.withinRange()) {
            sendError(player, pos, TOO_FAR, 0);
            removeView(player.getUUID());
            return;
        }

        if (view.pathRequestPending && tick - view.lastQuery >= VIEW_TIMEOUT_TICKS) {
            boolean pending = view.pathConsumer != null && FrequencyApi.get(level).isReceptionPending(receiver, view.pathConsumer);
            view.checkPathWatchdog(tick, pending);
            return;
        }
        if (view.dirty || view.pathRequestPending || tick >= view.lastQuery && tick - view.lastQuery < FAST_REFRESH_TICKS) return;
        view.lastQuery = tick;
        long revision = view.revision;
        FrequencyEngine engine = FrequencyApi.get(level);
        var consumer = new FrequencyReceptionBatchConsumer.Raw() {
            private boolean active() {
                return VIEWS.get(player.getUUID()) == view && view.accepts(revision) && view.pathConsumer == this && view.rulesRevision == FrequencyMaterialRules.revision();
            }

            @Override
            public void accept(FrequencyReceptionBatch batch) {
                if (!active()) return;
                view.finishPaths();
                if (player.isRemoved() || player.serverLevel() != level || view.receiver() != receiver || !view.withinRange()) return;

                var traces = new ArrayList<WatchedTrace>();
                for (int i = 0; i < batch.size() && traces.size() < MAX_PACKET_TRACES; i++) {
                    var emitter = batch.emitter(i);
                    if (!FrequencyDevTransmitter.isDevEmitter(emitter) || !engine.isVisualEndpointRegistered(emitter)) continue;
                    var signal = batch.signal(i);
                    var quality = batch.receptionQuality(i);
                    var source = batch.capturedEmitterPosition(i);
                    var path = source == null ? null : new PathView(source, batch.capturedReceiverPosition(), batch.receivedAmplitude(i), Double.isFinite(batch.receivedAmplitude(i)), batch.rawPaths(i), batch.rawEnginePathCount(i), batch.rawCaptureInfo(i));
                    var trace = new Trace(emitterPlotPos(emitter.position()), signal.amplitude(), signal.frequencyHz(), signal.bandwidthHz(), batch.powerFraction(i), batch.receivedAmplitude(i), Math.sqrt(batch.distanceSquaredMeters(i)), quality.sinrDb(), status(batch, i, quality), path, emitter instanceof MountedFrequencyEndpoint, anchor(level, emitter));
                    traces.add(new WatchedTrace(trace, emitter, signal, batch.rawGeometryDependency(i)));
                }
                view.publishPaths(traces, batch.size(), anchor(level, receiver), batch.capturedReceiverPosition());
                FrequencyCreateValidation.event(view, "publish", batch.capturedTick());
            }

            @Override
            public void unavailable(boolean retrying) {
                if (active()) view.receptionUnavailable(retrying);
            }
        };
        view.beginPaths(consumer);
        try {
            engine.receiveInRange(receiver, RANGE, consumer);
        } catch (RuntimeException exception) {
            if (view.pathConsumer == consumer) view.receptionUnavailable(false);
        }
    }

    private static void handleRangeQuery(RangeQuery query, net.neoforged.neoforge.network.handling.IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        ServerLevel level = player.serverLevel();
        BlockPos pos = query.transmitterPos();
        if (!player.hasPermissions(2)) {
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, NOT_ALLOWED, new float[0], Vec3.ZERO, 0.0, new byte[0], true));
            return;
        }
        if (!Double.isFinite(query.minimumAmplitude()) || query.minimumAmplitude() <= 0.0) {
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, INVALID_RECEIVER, new float[0], Vec3.ZERO, 0.0, new byte[0], true));
            return;
        }

        ViewWatch view = watch(player, level, pos, true, query.minimumAmplitude(), query.mounted());
        view.resolve();
        FrequencySignal signal = view.rangeSignal();
        if (signal == null || !view.withinRange()) {
            if (signal == null && view.waiting()) return;
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, signal == null ? INVALID_RECEIVER : TOO_FAR, new float[0], Vec3.ZERO, 0.0, new byte[0], true));
            removeView(player.getUUID());
            return;
        }

        if (view.dirty) return;
        if (view.signal != null && !view.signal.equals(signal)) {
            view.signal = signal;
            view.invalidate("signal-change");
            return;
        }

        view.signal = signal;
        RangeScan existing = RANGE_SCANS.get(player.getUUID());
        Vec3 origin = view.center();
        RangeScene scene = captureRangeScene(level, origin);
        if (existing != null) {
            String change = existing.scene.changeReason(scene, rangePoseTolerance(signal));
            if (change == null) {
                if (view.completedRange != null && !existing.regionPending) PacketDistributor.sendToPlayer(player, view.completedRange);
                return;
            }
            if (existing.multipath && rollingRangeChange(change)) {
                int changed = existing.refreshScene(scene, rangePoseTolerance(signal), change);
                if (changed != 0) rangeChanged(view, existing, change, changed);
                else if (view.completedRange != null) {
                    view.completedScene = existing.scene;
                    if (!existing.regionPending) PacketDistributor.sendToPlayer(player, view.completedRange);
                }
                return;
            }
            removeScan(player.getUUID());
            view.completedRange = null;
            view.completedScene = null;
            view.rebuildReason = change;
        }

        RangeReply cached = view.reusableRange(scene);
        if (cached != null) {
            PacketDistributor.sendToPlayer(player, cached);
            return;
        }

        String reason = view.completedScene == null ? view.rebuildReason : view.completedScene.changeReason(scene, rangePoseTolerance(signal));
        view.origin = origin;
        view.rangeGeneration++;
        LOGGER.info("[SPECTRA-RANGE] START generation={} pos={} reason={} ships={}", view.rangeGeneration, pos.toShortString(), reason, scene.ships().size());
        boolean multipath = view.endpoint instanceof MountedFrequencyEndpoint || scene.registeredRevision() != 0L || scene.refraction() || scene.reflection() && scene.paths() > 1 || signal.bandwidthHz() > 0.0 && scene.materials() && FrequencyMaterialRules.hasFrequencyProfiles();
        RANGE_SCANS.put(player.getUUID(), new RangeScan(player, level, pos, signal, query.minimumAmplitude(), origin, multipath ? null : new FrequencySignalPathDetail(level, origin, RANGE), multipath, scene));
    }

    private static ViewWatch watch(ServerPlayer player, ServerLevel level, BlockPos pos, boolean range, double minimumAmplitude, boolean mounted) {
        UUID id = player.getUUID();
        ViewWatch view = VIEWS.get(id);
        if (view == null || view.player != player || view.level != level || !view.pos.equals(pos) || view.range != range || view.minimumAmplitude != minimumAmplitude || view.mounted != mounted) {
            removeScan(id);
            if (view != null) view.retirePaths();
            view = new ViewWatch(player, level, pos, range, minimumAmplitude);
            view.mounted = mounted;
            VIEWS.put(id, view);
        }
        view.lastSeen = level.getGameTime();
        return view;
    }

    private static void removeView(UUID id) {
        var view = VIEWS.remove(id);
        if (view != null) view.retirePaths();
        removeScan(id);
    }

    private static RangeScan removeScan(UUID id) {
        RangeScan scan = RANGE_SCANS.remove(id);
        if (scan != null) scan.retire();
        return scan;
    }

    static boolean rollingRangeChange(String change) {
        return "ship-motion".equals(change) || "ship-set-change".equals(change) || "transmitter-motion".equals(change) || "registered-structure-change".equals(change);
    }

    private static void rangeChanged(ViewWatch view, RangeScan scan, String reason, int changed) {
        view.completedRange = null;
        view.completedScene = null;
        if (reason.equals("ship-motion") || reason.equals("transmitter-motion") || reason.equals("registered-structure-change")) {
            scan.motionInvalidations += changed;
        } else {
            scan.lastReply = Long.MIN_VALUE / 2;
            scan.rebuildReason = reason;
            scan.invalidatedSamples += changed;
        }
    }

    private static void invalidateRegion(ViewWatch view, String reason, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (!view.range) {
            view.geometryDirty = true;
            return;
        }
        RangeScan scan = RANGE_SCANS.get(view.player.getUUID());
        if (scan == null || !scan.multipath) {
            view.invalidate(reason);
            return;
        }
        scan.queueRegion(reason, minX, minY, minZ, maxX, maxY, maxZ);
    }

    public static void blockChanged(ServerLevel level, BlockPos pos, BlockState previous, BlockState state) {
        if (!level.getServer().isSameThread() || VIEWS.isEmpty()) return;
        var ship = SableCompanion.INSTANCE.getContaining(level, pos);
        var bounds = ship == null ? null : ship.boundingBox();
        boolean plot = ship == null && SableCompanion.INSTANCE.isInPlotGrid(level, pos);
        Vec3 changed = ship == null ? Vec3.atCenterOf(pos) : FrequencySpace.worldPosition(level, Vec3.atCenterOf(pos));
        boolean materialChanged = !samePropagationMaterial(previous, state);
        if (materialChanged) FrequencyCreateValidation.blockChanged(level, pos, changed);
        for (ViewWatch view : VIEWS.values()) {
            if (view.level != level || view.dirty || !materialChanged && !view.pos.equals(pos)) continue;
            Vec3 center = view.center();
            if (!view.range && ship != null) {
                if (bounds == null || affectsView(center, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ()) || view.origin != null && affectsView(view.origin, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) view.structureChanged(bounds);
                else view.geometryDirty = true;
                continue;
            }
            if (plot) {
                if (!view.range) view.structureChanged(null);
                else invalidatePlot(level, view, center, "ship-block-change", pos.getX(), pos.getZ(), pos.getX(), pos.getZ());
                continue;
            }
            if (affectsView(center, changed.x, changed.y, changed.z, changed.x, changed.y, changed.z) || bounds != null && affectsView(center, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) {
                invalidateBlockRegion(view, changed, bounds);
                continue;
            }

            Vec3 origin = view.origin;
            if (origin != null && (affectsView(origin, changed.x, changed.y, changed.z, changed.x, changed.y, changed.z) || bounds != null && affectsView(origin, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ()))) invalidateBlockRegion(view, changed, bounds);
        }
    }

    private static void invalidateBlockRegion(ViewWatch view, Vec3 changed, BoundingBox3dc bounds) {
        if (bounds == null) invalidateRegion(view, "block-change", changed.x - 0.5, changed.y - 0.5, changed.z - 0.5, changed.x + 0.5, changed.y + 0.5, changed.z + 0.5);
        else invalidateRegion(view, "block-change", Math.min(changed.x, bounds.minX()), Math.min(changed.y, bounds.minY()), Math.min(changed.z, bounds.minZ()), Math.max(changed.x, bounds.maxX()), Math.max(changed.y, bounds.maxY()), Math.max(changed.z, bounds.maxZ()));
    }

    static boolean samePropagationMaterial(BlockState previous, BlockState state) {
        return previous.isAir() == state.isAir() && FrequencyMaterialClassifier.classify(previous).equals(FrequencyMaterialClassifier.classify(state)) && FrequencyMaterialRules.decibelsPerMeter(previous) == FrequencyMaterialRules.decibelsPerMeter(state);
    }

    private static void invalidatePlot(ServerLevel level, ViewWatch view, Vec3 center, String reason, int minX, int minZ, int maxX, int maxZ) {
        var sublevels = SableStructureAccess.loadedSublevelsOrNull(level);
        if (sublevels == null) return;
        for (SubLevelAccess ship : sublevels) {
            var local = SableStructureAccess.plotBoundsOrNull(ship);
            if (local == null) continue;
            if (!plotIntersects(local.minX(), local.minZ(), local.maxX(), local.maxZ(), minX, minZ, maxX, maxZ)) continue;
            var bounds = ship.boundingBox();
            if (affectsView(center, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ()) || view.origin != null && affectsView(view.origin, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) invalidateRegion(view, reason, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
        }
    }

    static boolean plotIntersects(int plotMinX, int plotMinZ, int plotMaxX, int plotMaxZ, int minX, int minZ, int maxX, int maxZ) {
        return (long) plotMaxX + 1 >= minX && (long) plotMinX - 1 <= maxX && (long) plotMaxZ + 1 >= minZ && (long) plotMinZ - 1 <= maxZ;
    }

    private static void onChunkLoad(ChunkEvent.Load event) {
        chunkChanged(event);
    }

    private static void onChunkUnload(ChunkEvent.Unload event) {
        chunkChanged(event);
    }

    private static void chunkChanged(ChunkEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        var chunk = event.getChunk().getPos();
        Runnable invalidate = () -> {
            if (VIEWS.isEmpty()) return;
            int x = chunk.x << 4;
            int z = chunk.z << 4;
            boolean plot = SableCompanion.INSTANCE.isInPlotGrid(level, new BlockPos(x + 8, level.getMinBuildHeight(), z + 8));
            for (ViewWatch view : VIEWS.values()) {
                if (view.level != level || view.dirty) continue;
                if (!view.range && plot) {
                    view.structureChanged(null);
                    continue;
                }
                Vec3 center = view.center();
                String reason = event instanceof ChunkEvent.Load ? "chunk-load" : "chunk-unload";
                if (plot) {
                    invalidatePlot(level, view, center, "plot-" + reason, x, z, x + 15, z + 15);
                    continue;
                }
                if (affectsView(center, x, level.getMinBuildHeight(), z, x + 16.0, level.getMaxBuildHeight(), z + 16.0) || view.origin != null && affectsView(view.origin, x, level.getMinBuildHeight(), z, x + 16.0, level.getMaxBuildHeight(), z + 16.0)) invalidateRegion(view, reason, x, level.getMinBuildHeight(), z, x + 16.0, level.getMaxBuildHeight(), z + 16.0);
            }
        };
        if (level.getServer().isSameThread()) invalidate.run();
        else level.getServer().execute(invalidate);
    }

    private static RangeScene captureRangeScene(ServerLevel level, Vec3 origin) {
        List<ShipPose> ships = new ArrayList<>();
        var sublevels = SableStructureAccess.loadedSublevelsOrNull(level);
        if (sublevels != null) {
            for (SubLevelAccess ship : sublevels) {
                if (!SableStructureAccess.isLiveNativeSublevel(ship)) continue;
                var bounds = ship.boundingBox();
                if (!affectsView(origin, bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) continue;
                var local = SableStructureAccess.plotBoundsOrNull(ship);
                if (local == null) continue;
                var pose = new Pose3d(ship.logicalPose());
                ships.add(new ShipPose(ship, new BoundingBox3d(bounds), plotCorners(pose, local.minX(), local.minY(), local.minZ(), local.maxX(), local.maxY(), local.maxZ())));
            }
        }

        var providers = FrequencyApi.get(level).structureProviders();
        long registered = providers.hasStructuresNear(origin, VIEW_CHANGE_RADIUS) ? providers.captureRevision() : 0L;
        return new RangeScene(origin, FrequencyMaterialAttenuation.enabled(), FrequencyMaterialConfig.reflectionEnabled(), FrequencyMaterialConfig.refractionEnabled(), FrequencyMaterialConfig.maxReflectionBounces(), FrequencyMaterialConfig.maxPropagationPaths(), List.copyOf(ships), registered, FrequencyMaterialConfig.diffractionEnabled(), FrequencyMaterialConfig.maxDiffractionEdges());
    }

    static List<Vec3> plotCorners(Pose3d pose, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        List<Vec3> corners = new ArrayList<>(8);
        for (int i = 0; i < 8; i++) {
            corners.add(pose.transformPosition(new Vec3((i & 1) == 0 ? minX : (double) maxX + 1.0, (i & 2) == 0 ? minY : (double) maxY + 1.0, (i & 4) == 0 ? minZ : (double) maxZ + 1.0)));
        }
        return List.copyOf(corners);
    }

    static double rangePoseTolerance(FrequencySignal signal) {
        return signal != null && signal.bandwidthHz() == 0.0 ? Math.min(RANGE_POSE_TOLERANCE, signal.wavelength() / 1024.0) : RANGE_POSE_TOLERANCE;
    }

    record ShipPose(SubLevelAccess ship, BoundingBox3d bounds, List<Vec3> corners) {
        boolean matches(ShipPose other, double tolerance) {
            if (ship != other.ship || corners.size() != other.corners.size()) return false;
            double toleranceSquared = tolerance * tolerance;
            for (int i = 0; i < corners.size(); i++) {
                if (!(corners.get(i).distanceToSqr(other.corners.get(i)) <= toleranceSquared)) return false;
            }
            return Math.abs(bounds.minX() - other.bounds.minX()) <= tolerance && Math.abs(bounds.minY() - other.bounds.minY()) <= tolerance && Math.abs(bounds.minZ() - other.bounds.minZ()) <= tolerance && Math.abs(bounds.maxX() - other.bounds.maxX()) <= tolerance && Math.abs(bounds.maxY() - other.bounds.maxY()) <= tolerance && Math.abs(bounds.maxZ() - other.bounds.maxZ()) <= tolerance;
        }
    }

    record RangeScene(Vec3 origin, boolean materials, boolean reflection, boolean refraction, int bounces, int paths, List<ShipPose> ships, long registeredRevision, boolean diffraction, int diffractionEdges) {
        RangeScene(Vec3 origin, boolean materials, boolean reflection, boolean refraction, int bounces, int paths, List<ShipPose> ships) {
            this(origin, materials, reflection, refraction, bounces, paths, ships, 0L, false, 1);
        }

        String changeReason(RangeScene other, double tolerance) {
            if (materials != other.materials || reflection != other.reflection || refraction != other.refraction || bounces != other.bounces || paths != other.paths || diffraction != other.diffraction || diffractionEdges != other.diffractionEdges) return "propagation-settings";
            if (registeredRevision != other.registeredRevision) return "registered-structure-change";
            if (!(origin.distanceToSqr(other.origin) <= tolerance * tolerance)) return "transmitter-motion";
            if (ships.size() != other.ships.size()) return "ship-set-change";
            for (ShipPose ship : ships) {
                ShipPose match = null;
                for (ShipPose candidate : other.ships) {
                    if (ship.ship() == candidate.ship()) {
                        match = candidate;
                        break;
                    }
                }
                if (match == null) return "ship-set-change";
                if (!ship.matches(match, tolerance)) return "ship-motion";
            }
            return null;
        }
    }

    static boolean affectsView(Vec3 center, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return !(maxX < center.x - VIEW_CHANGE_RADIUS || minX > center.x + VIEW_CHANGE_RADIUS || maxY < center.y - VIEW_CHANGE_RADIUS || minY > center.y + VIEW_CHANGE_RADIUS || maxZ < center.z - VIEW_CHANGE_RADIUS || minZ > center.z + VIEW_CHANGE_RADIUS);
    }

    private static void tickViews(ServerLevel level) {
        long tick = level.getGameTime();
        var iterator = VIEWS.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            ViewWatch view = entry.getValue();
            if (view.level != level) continue;
            if (view.player.isRemoved() || view.player.serverLevel() != level || tick - view.lastSeen > VIEW_TIMEOUT_TICKS || !view.player.hasPermissions(2)) {
                removeScan(entry.getKey());
                view.retirePaths();
                iterator.remove();
                continue;
            }

            boolean live = view.resolve();
            if (!live && !view.waiting()) {
                if (view.range) PacketDistributor.sendToPlayer(view.player, new RangeReply(view.pos, INVALID_RECEIVER, new float[0], Vec3.ZERO, view.minimumAmplitude, new byte[0], true));
                else sendError(view.player, view.pos, INVALID_RECEIVER, 0);
                removeScan(entry.getKey());
                view.retirePaths();
                iterator.remove();
                continue;
            }

            long rulesRevision = FrequencyMaterialRules.revision();
            if (view.rulesRevision != rulesRevision) {
                view.rulesRevision = rulesRevision;
                view.invalidate("material-rules");
            }
            if (live && view.range && view.signal != null) {
                FrequencySignal signal = view.rangeSignal();
                if (!view.signal.equals(signal)) {
                    view.signal = signal;
                    view.invalidate("signal-change");
                }
            }
            if (!view.dirty) {
                if (!view.range && view.geometryDirty) view.refreshPaths();
                continue;
            }
            RangeScan cancelled = removeScan(entry.getKey());
            if (cancelled != null) LOGGER.info("[SPECTRA-RANGE] CANCEL generation={} pos={} reason={} progress={}/{}", view.rangeGeneration, view.pos.toShortString(), view.rebuildReason, cancelled.completed(), cancelled.count());
            view.dirty = false;
            view.lastQuery = Long.MIN_VALUE / 2;
            byte reason = !live || "endpoint-transition".equals(view.rebuildReason) ? ENDPOINT_TRANSITION : INVALIDATED;
            if (view.range) {
                PacketDistributor.sendToPlayer(view.player, new RangeReply(view.pos, reason, new float[0], Vec3.ZERO, view.minimumAmplitude, new byte[0], false));
            } else {
                sendError(view.player, view.pos, reason, 0);
            }
        }
    }

    record StructureChange(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        StructureChange include(StructureChange other) {
            return new StructureChange(Math.min(minX, other.minX), Math.min(minY, other.minY), Math.min(minZ, other.minZ), Math.max(maxX, other.maxX), Math.max(maxY, other.maxY), Math.max(maxZ, other.maxZ));
        }

        boolean affects(RawWaveTrace.Dependency dependency) {
            return dependency == null || dependency.mayUseStructure(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    record WatchedTrace(Trace trace, FrequencyEmitter emitter, FrequencySignal signal, RawWaveTrace.Dependency dependency) {
        boolean motionChanged(Vec3 receiverPosition, Vec3 sourcePosition) {
            var path = trace.pathView();
            if (path == null) return false;
            if (receiverPosition != null && !path.receiver().equals(receiverPosition) || sourcePosition != null && !path.transmitter().equals(sourcePosition)) return true;
            return dependency != null && (dependency.reflection() != null ? dependency.reflection().hasMovingReflectors() : dependency.direct().hasMaterialShipDependencies());
        }

        WatchedTrace refreshing() {
            if (trace.pathView() == null || trace.pathView().refreshing()) return this;
            Trace previous = trace;
            return new WatchedTrace(new Trace(previous.transmitter(), previous.sourceAmplitude(), previous.centerFrequencyHz(), previous.bandwidthHz(), previous.inBandPowerFraction(), previous.amplitude(), previous.distanceMeters(), previous.sinrDb(), previous.status(), previous.pathView().asRefreshing(), previous.mounted(), previous.anchor()), emitter, signal, null);
        }
    }

    static final class ViewWatch {
        final ServerPlayer player;
        final ServerLevel level;
        final BlockPos pos;
        final boolean range;
        final double minimumAmplitude;
        long lastSeen;
        long lastQuery = Long.MIN_VALUE / 2;
        long rulesRevision = FrequencyMaterialRules.revision();
        long revision;
        boolean dirty;
        boolean mounted;
        FrequencyEndpoint endpoint;
        UUID endpointId;
        Vec3 lastPosition;
        long missingSince = -1L, lastResolve = Long.MIN_VALUE;
        FrequencySignal signal;
        Vec3 origin;
        RangeReply completedRange;
        RangeScene completedScene;
        String rebuildReason = "initial";
        long rangeGeneration;
        long pathGeneration;
        boolean pathRequestPending;
        FrequencyReceptionBatchConsumer.Raw pathConsumer;
        boolean geometryDirty;
        boolean motionDirty;
        boolean unknownStructureChange;
        StructureChange structureChange;
        boolean pathRefreshPending;
        List<WatchedTrace> completedPaths = List.of();
        int matchingPaths;
        EndpointAnchor pathReceiverAnchor;

        void beginPaths(FrequencyReceptionBatchConsumer.Raw consumer) {
            pathConsumer = consumer;
            pathRequestPending = true;
            FrequencyCreateValidation.event(this, "submit");
        }

        void finishPaths() {
            pathConsumer = null;
            pathRequestPending = false;
        }

        void receptionUnavailable(boolean retrying) {
            FrequencyCreateValidation.event(this, retrying ? "unavailable-retry" : "unavailable-terminal");
            if (!retrying) {
                long submitted = lastQuery;
                restartPaths();
                lastQuery = submitted;
                return;
            }
            geometryDirty = true;
            motionDirty = true;
        }

        void checkPathWatchdog(long tick, boolean pending) {
            FrequencyCreateValidation.event(this, pending ? "watchdog-pending" : "watchdog-restart");
            if (!pending) {
                restartPaths();
                return;
            }
            lastQuery = tick;
            receptionUnavailable(true);
            pathRefreshPending = true;
        }

        void retirePaths() {
            finishPaths();
            geometryDirty = false;
            motionDirty = false;
            unknownStructureChange = false;
            structureChange = null;
            pathRefreshPending = false;
            completedPaths = List.of();
            pathReceiverAnchor = null;
            if (!range) origin = null;
        }

        void restartPaths() {
            finishPaths();
            lastQuery = Long.MIN_VALUE / 2;
            revision++;
            geometryDirty = true;
            motionDirty = true;
            pathRefreshPending = true;
        }

        void publishPaths(List<WatchedTrace> traces, int matching, EndpointAnchor receiverAnchor, Vec3 capturedPosition) {
            completedPaths = List.copyOf(traces);
            matchingPaths = matching;
            pathReceiverAnchor = receiverAnchor;
            origin = capturedPosition;
            geometryDirty = false;
            motionDirty = false;
            unknownStructureChange = false;
            structureChange = null;
            pathRefreshPending = false;
            sendPaths(OK);
        }

        void structureChanged(BoundingBox3dc bounds) {
            geometryDirty = true;
            if (bounds == null) {
                unknownStructureChange = true;
                return;
            }
            var change = new StructureChange(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ());
            structureChange = structureChange == null ? change : structureChange.include(change);
        }

        void refreshPaths() {
            geometryDirty = false;
            boolean motion = motionDirty;
            motionDirty = false;
            boolean unknown = unknownStructureChange;
            var structure = structureChange;
            unknownStructureChange = false;
            structureChange = null;
            if (pathReceiverAnchor == null) return;
            var checked = new IdentityHashMap<Object, Boolean>();
            var engine = FrequencyApi.get(level);
            var remaining = new ArrayList<WatchedTrace>(completedPaths.size());
            boolean changed = false;
            for (var watched : completedPaths) {
                if (!engine.isVisualEndpointRegistered(watched.emitter()) || !watched.emitter().isEmitting()) {
                    changed = true;
                    continue;
                }
                var trace = watched.trace();
                if (trace.pathView() != null && !trace.pathView().refreshing() && (!watched.signal().equals(watched.emitter().signal()) || unknown || structure != null && structure.affects(watched.dependency()) || motion && watched.motionChanged(lastPosition, endpointWorld(level, watched.emitter())) || !currentGeometry(watched.dependency(), checked))) {
                    watched = watched.refreshing();
                    changed = true;
                }
                remaining.add(watched);
            }
            if (!changed && !pathRefreshPending) return;
            completedPaths = List.copyOf(remaining);
            pathRefreshPending = false;
            sendPaths(REFRESHING);
            FrequencyCreateValidation.event(this, "refresh");
        }

        void sendPaths(byte state) {
            long generation = ++pathGeneration;
            if (completedPaths.isEmpty()) PacketDistributor.sendToPlayer(player, new Reply(pos, state, matchingPaths, generation, 0, 0, List.of(), pathReceiverAnchor));
            for (int offset = 0; offset < completedPaths.size(); offset += TRACES_PER_REPLY) {
                int end = Math.min(completedPaths.size(), offset + TRACES_PER_REPLY);
                var traces = completedPaths.subList(offset, end).stream().map(WatchedTrace::trace).toList();
                PacketDistributor.sendToPlayer(player, new Reply(pos, state, matchingPaths, generation, offset, completedPaths.size(), traces, pathReceiverAnchor));
            }
        }

        private static boolean currentGeometry(RawWaveTrace.Dependency dependency, Map<Object, Boolean> checked) {
            if (dependency == null) return false;
            try {
                return dependency.current(checked);
            } catch (RuntimeException exception) {
                return false;
            }
        }

        ViewWatch(ServerPlayer player, ServerLevel level, BlockPos pos, boolean range, double minimumAmplitude) {
            this.player = player;
            this.level = level;
            this.pos = pos;
            this.range = range;
            this.minimumAmplitude = minimumAmplitude;
        }

        boolean liveEndpoint() {
            return endpoint != null && FrequencyApi.get(level).isVisualEndpointRegistered(endpoint);
        }

        boolean waiting() {
            return endpointId != null && missingSince >= 0L && level.getGameTime() - missingSince <= ENDPOINT_TRANSITION_TICKS;
        }

        boolean resolve() {
            if (liveEndpoint()) {
                lastPosition = endpointWorld(level, endpoint);
                return true;
            }
            long tick = level.getGameTime();
            if (endpointId != null && missingSince < 0L) {
                missingSince = tick;
                endpoint = null;
                invalidate("endpoint-transition");
            }
            if (lastResolve == tick || endpointId != null && !waiting()) return false;
            lastResolve = tick;
            FrequencyEndpoint next = endpointId != null ? findEndpoint(level, !range, endpointId, lastPosition) : mounted ? selectMounted(player, level, !range) : range ? FrequencyDevTransmitter.emitterAt(level, pos) : FrequencyDevReceiver.receiverAt(level, pos);
            if (next == null || !FrequencyApi.get(level).isVisualEndpointRegistered(next)) return false;
            var id = FrequencyDevIdentity.id(next);
            if (id == null) return false;
            endpoint = next;
            endpointId = id;
            lastPosition = endpointWorld(level, next);
            if (missingSince >= 0L) invalidate("endpoint-transition");
            missingSince = -1L;
            return true;
        }

        FrequencyReceiver receiver() {
            return liveEndpoint() && endpoint instanceof FrequencyReceiver rx ? rx : null;
        }

        FrequencySignal rangeSignal() {
            return liveEndpoint() && endpoint instanceof FrequencyEmitter tx && tx.isEmitting() ? tx.signal() : null;
        }

        com.krimzik.spectra.api.motion.FrequencyMotionSnapshot rangeMotion() {
            return liveEndpoint() ? endpoint.motionSnapshot(level) : null;
        }

        Vec3 center() {
            if (liveEndpoint()) return endpointWorld(level, endpoint);
            return lastPosition == null ? FrequencySpace.worldPosition(level, player.position()) : lastPosition;
        }

        boolean withinRange() {
            return liveEndpoint() && FrequencySpace.worldPosition(level, player.position()).distanceToSqr(center()) <= (double) MAX_PLAYER_DISTANCE * MAX_PLAYER_DISTANCE;
        }

        RangeReply reusableRange(RangeScene scene) {
            return !dirty && completedRange != null && completedScene != null && completedScene.changeReason(scene, rangePoseTolerance(signal)) == null ? completedRange : null;
        }

        void invalidate(String reason) {
            completedRange = null;
            completedScene = null;
            retirePaths();
            if (dirty) return;
            rebuildReason = reason;
            revision++;
            dirty = true;
            FrequencyCreateValidation.event(this, "invalidate:" + reason);
        }

        boolean accepts(long capturedRevision) {
            return !dirty && revision == capturedRevision;
        }
    }

    private static boolean loaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    private static void tickRangeScans(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        tickViews(level);
        FrequencyCreateValidation.tick(level, VIEWS);
        long started = System.nanoTime();
        if (RANGE_SCANS.isEmpty()) return;
        var iterator = RANGE_SCANS.entrySet().iterator();
        while (iterator.hasNext()) {
            RangeScan scan = iterator.next().getValue();
            if (scan.level != level) continue;
            ViewWatch view = VIEWS.get(scan.player.getUUID());
            if (view == null || scan.player.serverLevel() != level || scan.player.isRemoved() || !view.withinRange() || !scan.player.hasPermissions(2) || !scan.signal.equals(view.rangeSignal())) {
                scan.retire();
                iterator.remove();
                continue;
            }

            if (view.dirty) continue;
            if (scan.regionPending) {
                int changed = scan.flushRegion();
                if (changed != 0) rangeChanged(view, scan, scan.regionReason, changed);
            }
            if (scan.multipath) {
                Vec3 origin = view.center();
                RangeScene current = captureRangeScene(level, origin);
                String change = scan.scene.changeReason(current, rangePoseTolerance(scan.signal));
                if (change != null) {
                    if (rollingRangeChange(change)) {
                        int changed = scan.refreshScene(current, rangePoseTolerance(scan.signal), change);
                        if (changed != 0) rangeChanged(view, scan, change, changed);
                    } else {
                        LOGGER.info("[SPECTRA-RANGE] CANCEL generation={} pos={} reason={} progress={}/{}", view.rangeGeneration, scan.pos.toShortString(), change, scan.completed(), scan.count());
                        view.invalidate(change);
                        scan.retire();
                        iterator.remove();
                        continue;
                    }
                }

                if (scan.finished() && view.completedRange != null && scan.motionInvalidations == 0) continue;

                int limit = Math.max(1, Math.min(RANGE_IN_FLIGHT, FrequencyMaterialConfig.workerThreads() * 2));
                while (scan.queue.inFlight() < limit && System.nanoTime() - started < RANGE_BUDGET_NANOS) {
                    var ticket = scan.queue.claim();
                    if (ticket == null) break;
                    int index = ticket.index;
                    try {
                        var motion = FrequencySpectralReception.at(scan.origin, view.rangeMotion());
                        boolean accepted = FrequencyApi.get(level).scheduleVisualRangeSample(scan.signal, motion, scan.targets[index], RANGE, () -> ticket.obsolete, amplitude -> {
                            if (scan.queue.finish(ticket)) scan.acceptSample(index, classifySample(Double.isFinite(amplitude), amplitude, scan.minimumAmplitude));
                        });
                        if (!accepted) {
                            scan.queue.retry(ticket);
                            break;
                        }
                    } catch (RuntimeException ignored) {
                        if (scan.queue.finish(ticket)) scan.acceptSample(index, SAMPLE_UNKNOWN);
                    }
                }
            } else {
                for (int j = 0; j < RANGE_RAYS_PER_TICK && scan.nextIndex < scan.count(); j++) {
                    if (j > 0 && System.nanoTime() - started >= RANGE_BUDGET_NANOS) break;
                    int index = scan.nextIndex++;
                    try {
                        var path = scan.detail.describe(scan.origin, scan.targets[index], scan.signal.amplitude(), scan.signal.frequencyHz());
                        scan.distances[index] = boundaryDistance(path, scan.signal.amplitude(), scan.minimumAmplitude);
                    } catch (RuntimeException ignored) {
                        scan.distances[index] = -1.0f;
                    }
                }
            }

            boolean finished = scan.finished();
            if (scan.motionInvalidations != 0 && (finished || level.getGameTime() - scan.lastMotionLog >= 20)) {
                LOGGER.info("[SPECTRA-RANGE] MOTION generation={} pos={} refreshes={} sampled={}/{} current={}/{}", view.rangeGeneration, scan.pos.toShortString(), scan.motionInvalidations, scan.populated(), scan.count(), scan.completed(), scan.count());
                scan.motionInvalidations = 0;
                scan.lastMotionLog = level.getGameTime();
            }
            if (scan.invalidatedSamples != 0) {
                LOGGER.info("[SPECTRA-RANGE] REFRESH generation={} pos={} reason={} invalidated={} progress={}/{}", view.rangeGeneration, scan.pos.toShortString(), scan.rebuildReason, scan.invalidatedSamples, scan.completed(), scan.count());
                scan.invalidatedSamples = 0;
            }
            if (finished || level.getGameTime() - scan.lastReply >= RANGE_REPLY_TICKS) {
                RangeReply reply = new RangeReply(scan.pos, OK, scan.distances, scan.origin, scan.minimumAmplitude, scan.displaySamples(), finished, anchor(level, view.endpoint));
                if (finished) {
                    if (!view.dirty) {
                        view.completedRange = reply;
                        view.completedScene = scan.scene;
                        LOGGER.info("[SPECTRA-RANGE] COMPLETE generation={} pos={} ticks={} samples={}", view.rangeGeneration, scan.pos.toShortString(), level.getGameTime() - scan.startedTick, scan.count());
                    }
                }
                PacketDistributor.sendToPlayer(scan.player, reply);
                scan.lastReply = level.getGameTime();
            }

            if (finished && !scan.multipath) iterator.remove();
        }
    }

    public static double rangeSampleDistance(int sampleIndex) {
        return sampleIndex == 0 ? 1.0 : sampleIndex * RANGE_SAMPLE_SPACING;
    }

    static byte classifySample(boolean complete, double amplitude, double minimumAmplitude) {
        if (!complete || !Double.isFinite(amplitude)) return SAMPLE_UNKNOWN;
        return amplitude >= minimumAmplitude ? SAMPLE_ABOVE : SAMPLE_BELOW;
    }

    static final class RangeScan {
        final ServerPlayer player;
        final ServerLevel level;
        final BlockPos pos;
        final FrequencySignal signal;
        final double minimumAmplitude;
        Vec3 origin;
        final FrequencySignalPathDetail detail;
        final boolean multipath;
        RangeScene scene;
        final long startedTick;
        final float[] distances = new float[RANGE_SEGMENTS];
        final byte[] samples;
        final Vec3[] targets;
        final RangeSampleQueue queue;
        int nextIndex;
        int invalidatedSamples;
        long motionInvalidations;
        long lastMotionLog = Long.MIN_VALUE / 2;
        String rebuildReason;
        boolean regionPending;
        String regionReason;
        double minX, minY, minZ, maxX, maxY, maxZ;
        long lastReply = Long.MIN_VALUE / 2;

        RangeScan(ServerPlayer player, ServerLevel level, BlockPos pos, FrequencySignal signal, double minimumAmplitude, Vec3 origin, FrequencySignalPathDetail detail, boolean multipath, RangeScene scene) {
            this.player = player;
            this.level = level;
            this.pos = pos;
            this.signal = signal;
            this.minimumAmplitude = minimumAmplitude;
            this.origin = origin;
            this.detail = detail;
            this.multipath = multipath;
            this.scene = scene;
            this.startedTick = level.getGameTime();
            this.samples = new byte[multipath ? RANGE_SEGMENTS * RANGE_SAMPLES : 0];
            this.queue = multipath ? new RangeSampleQueue(samples.length) : null;
            this.targets = new Vec3[count()];
            updateTargets();
            java.util.Arrays.fill(distances, -1.0f);
        }

        private void updateTargets() {
            for (int index = 0; index < targets.length; index++) {
                double angle = (index % RANGE_SEGMENTS) * (Math.PI * 2.0 / RANGE_SEGMENTS);
                double distance = multipath ? rangeSampleDistance(index / RANGE_SEGMENTS) : RANGE;
                targets[index] = origin.add(Math.cos(angle) * distance, 0.0, Math.sin(angle) * distance);
            }
        }

        int count() { return multipath ? samples.length : RANGE_SEGMENTS; }
        int completed() { return multipath ? queue.completed() : nextIndex; }
        boolean finished() { return multipath ? queue.finished() : nextIndex == count(); }

        int populated() {
            int count = 0;
            for (byte sample : samples) if (sample != SAMPLE_PENDING) count++;
            return count;
        }

        byte[] displaySamples() {
            if (!multipath || queue.finished()) return samples;
            byte[] display = samples.clone();
            for (int i = 0; i < display.length; i++) {
                if (display[i] != SAMPLE_PENDING && queue.refreshing(i)) display[i] |= SAMPLE_REFRESHING;
            }
            return display;
        }

        void retire() {
            if (multipath) queue.retire();
        }

        void acceptSample(int index, byte sample) {
            samples[index] = sample;
            refreshEnvelope(index % RANGE_SEGMENTS);
        }

        private void refreshEnvelope(int direction) {
            distances[direction] = -1.0f;
            for (int index = samples.length - RANGE_SEGMENTS + direction; index >= 0; index -= RANGE_SEGMENTS) {
                if (samples[index] != SAMPLE_ABOVE) continue;
                distances[direction] = (float) rangeSampleDistance(index / RANGE_SEGMENTS);
                break;
            }
        }

        void queueRegion(String reason, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            regionReason = reason;
            if (!regionPending) {
                this.minX = minX;
                this.minY = minY;
                this.minZ = minZ;
                this.maxX = maxX;
                this.maxY = maxY;
                this.maxZ = maxZ;
                regionPending = true;
                return;
            }

            this.minX = Math.min(this.minX, minX);
            this.minY = Math.min(this.minY, minY);
            this.minZ = Math.min(this.minZ, minZ);
            this.maxX = Math.max(this.maxX, maxX);
            this.maxY = Math.max(this.maxY, maxY);
            this.maxZ = Math.max(this.maxZ, maxZ);
        }

        int flushRegion() {
            regionPending = false;
            return invalidateRegion(minX, minY, minZ, maxX, maxY, maxZ);
        }

        int invalidateRegion(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return refreshRegion(minX, minY, minZ, maxX, maxY, maxZ, false);
        }

        private int refreshRegion(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, boolean motion) {
            int changed = 0;
            for (int index = 0; index < targets.length; index++) {
                Vec3 target = targets[index];
                if (!RangeSampleQueue.intersects(origin.x, origin.y, origin.z, target.x, target.y, target.z, RANGE_DEPENDENCY_PADDING, minX, minY, minZ, maxX, maxY, maxZ)) continue;
                if (motion) {
                    if (queue.refresh(index)) changed++;
                } else {
                    boolean invalidated = queue.invalidate(index);
                    if (invalidated || samples[index] != SAMPLE_PENDING) changed++;
                    samples[index] = SAMPLE_PENDING;
                }
            }
            if (!motion && changed != 0) for (int direction = 0; direction < RANGE_SEGMENTS; direction++) refreshEnvelope(direction);
            return changed;
        }

        private int refreshShip(ShipPose ship, boolean motion) {
            var bounds = ship.bounds();
            return refreshRegion(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ(), motion);
        }

        int refreshScene(RangeScene updated, double tolerance, String reason) {
            if (!reason.equals("registered-structure-change") && !reason.equals("transmitter-motion")) return refreshShips(updated, tolerance);
            boolean moved = origin.distanceToSqr(updated.origin()) > tolerance * tolerance;
            if (moved) {
                origin = updated.origin();
                updateTargets();
            }
            int changed = 0;
            for (int i = 0; i < targets.length; i++) if (queue.refresh(i)) changed++;
            scene = new RangeScene(origin, updated.materials(), updated.reflection(), updated.refraction(), updated.bounces(), updated.paths(), updated.ships(), updated.registeredRevision(), updated.diffraction(), updated.diffractionEdges());
            return changed;
        }

        private int refreshShips(RangeScene updated, double tolerance) {
            int changed = 0;
            for (ShipPose old : scene.ships()) {
                ShipPose match = null;
                for (ShipPose current : updated.ships()) {
                    if (current.ship() == old.ship()) {
                        match = current;
                        break;
                    }
                }
                if (match != null && old.matches(match, tolerance)) continue;
                changed += refreshShip(old, match != null);
                if (match != null) changed += refreshShip(match, true);
            }
            for (ShipPose current : updated.ships()) {
                boolean found = false;
                for (ShipPose old : scene.ships()) {
                    if (old.ship() == current.ship()) {
                        found = true;
                        break;
                    }
                }
                if (!found) changed += refreshShip(current, false);
            }
            scene = new RangeScene(origin, updated.materials(), updated.reflection(), updated.refraction(), updated.bounces(), updated.paths(), updated.ships(), updated.registeredRevision(), updated.diffraction(), updated.diffractionEdges());
            return changed;
        }
    }

    private static float boundaryDistance(FrequencySignalPathDetail.Result path, double sourceAmplitude, double minimumAmplitude) {
        if (!path.complete() || path.limited() || path.spans().isEmpty()) {
            return -1.0f;
        }
        for (Span span : path.spans()) {
            double atEnd = FrequencySignalStrengthCurve.amplitudeAt(sourceAmplitude, RANGE, span.end(), span.start(), span.startLossDb(), span.lossDbPerMeter(), span.transmission());
            if (atEnd >= minimumAmplitude) {
                continue;
            }

            double low = span.start();
            double high = span.end();
            for (int j = 0; j < 12; j++) {
                double middle = (low + high) * 0.5;
                double amplitude = FrequencySignalStrengthCurve.amplitudeAt(sourceAmplitude, RANGE, middle, span.start(), span.startLossDb(), span.lossDbPerMeter(), span.transmission());
                if (amplitude >= minimumAmplitude) {
                    low = middle;
                } else {
                    high = middle;
                }
            }
            return (float) (RANGE * (low + high) * 0.5);
        }
        return RANGE;
    }

    public record StopQuery() implements CustomPacketPayload {
        public static final Type<StopQuery> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_view_stop"));
        public static final StreamCodec<RegistryFriendlyByteBuf, StopQuery> CODEC = StreamCodec.of((buffer, query) -> {}, buffer -> new StopQuery());

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record RangeQuery(BlockPos transmitterPos, double minimumAmplitude, boolean mounted) implements CustomPacketPayload {
        public RangeQuery(BlockPos transmitterPos, double minimumAmplitude) { this(transmitterPos, minimumAmplitude, false); }
        public static final Type<RangeQuery> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_range_query"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RangeQuery> CODEC = StreamCodec.of((buffer, query) -> {
            buffer.writeBlockPos(query.transmitterPos());
            buffer.writeDouble(query.minimumAmplitude());
            buffer.writeBoolean(query.mounted());
        }, buffer -> new RangeQuery(buffer.readBlockPos(), buffer.readDouble(), buffer.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static void writePoint(RegistryFriendlyByteBuf buffer, Vec3 point) {
        buffer.writeDouble(point.x);
        buffer.writeDouble(point.y);
        buffer.writeDouble(point.z);
    }

    private static Vec3 readPoint(RegistryFriendlyByteBuf buffer) {
        return new Vec3(buffer.readDouble(), buffer.readDouble(), buffer.readDouble());
    }

    public record EndpointAnchor(BlockPos block, Vec3 world, int entityId, UUID entityUuid, Vec3 local) {
        public EndpointAnchor {
            if (block == null || world == null || (entityUuid == null) != (local == null) || (entityUuid == null) != (entityId < 0)) throw new IllegalArgumentException("Invalid visual endpoint anchor");
        }

        public boolean mounted() { return entityUuid != null; }

        EndpointAnchor atWorld(Vec3 position) { return new EndpointAnchor(block, position, entityId, entityUuid, local); }
    }

    private static void writeAnchor(RegistryFriendlyByteBuf buffer, EndpointAnchor anchor) {
        buffer.writeBoolean(anchor != null);
        if (anchor == null) return;
        buffer.writeBlockPos(anchor.block());
        writePoint(buffer, anchor.world());
        buffer.writeBoolean(anchor.mounted());
        if (anchor.mounted()) {
            buffer.writeVarInt(anchor.entityId());
            buffer.writeUUID(anchor.entityUuid());
            writePoint(buffer, anchor.local());
        }
    }

    private static EndpointAnchor readAnchor(RegistryFriendlyByteBuf buffer) {
        if (!buffer.readBoolean()) return null;
        BlockPos block = buffer.readBlockPos();
        Vec3 world = readPoint(buffer);
        return buffer.readBoolean() ? new EndpointAnchor(block, world, buffer.readVarInt(), buffer.readUUID(), readPoint(buffer)) : new EndpointAnchor(block, world, -1, null, null);
    }

    public record RangeReply(BlockPos transmitterPos, byte error, float[] distances, Vec3 origin, double minimumAmplitude, byte[] samples, boolean finished, EndpointAnchor anchor) implements CustomPacketPayload {
        public RangeReply(BlockPos transmitterPos, byte error, float[] distances, Vec3 origin, double minimumAmplitude, byte[] samples, boolean finished) {
            this(transmitterPos, error, distances, origin, minimumAmplitude, samples, finished, null);
        }

        public static final Type<RangeReply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_range_reply"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RangeReply> CODEC = StreamCodec.of((buffer, reply) -> {
            buffer.writeBlockPos(reply.transmitterPos());
            buffer.writeByte(reply.error());
            buffer.writeVarInt(reply.distances().length);
            for (float distance : reply.distances()) buffer.writeFloat(distance);
            writePoint(buffer, reply.origin());
            buffer.writeDouble(reply.minimumAmplitude());
            buffer.writeVarInt(reply.samples().length);
            for (byte sample : reply.samples()) buffer.writeByte(sample);
            buffer.writeBoolean(reply.finished());
            writeAnchor(buffer, reply.anchor());
        }, buffer -> {
            BlockPos pos = buffer.readBlockPos();
            byte error = buffer.readByte();
            int size = buffer.readVarInt();
            if (size != 0 && size != RANGE_SEGMENTS) throw new IllegalArgumentException("Invalid range sample count");
            float[] distances = new float[size];
            for (int i = 0; i < size; i++) distances[i] = buffer.readFloat();
            Vec3 origin = readPoint(buffer);
            double minimum = buffer.readDouble();
            int count = buffer.readVarInt();
            if (count != 0 && count != RANGE_SEGMENTS * RANGE_SAMPLES) throw new IllegalArgumentException("Invalid multipath sample count");
            byte[] samples = new byte[count];
            for (int i = 0; i < count; i++) samples[i] = buffer.readByte();
            return new RangeReply(pos, error, distances, origin, minimum, samples, buffer.readBoolean(), readAnchor(buffer));
        });

        public RangeReply {
            if (distances.length != 0 && distances.length != RANGE_SEGMENTS) throw new IllegalArgumentException("Invalid range sample count");
            if (samples.length != 0 && samples.length != RANGE_SEGMENTS * RANGE_SAMPLES) throw new IllegalArgumentException("Invalid multipath sample count");
            for (byte sample : samples) if (sample < SAMPLE_PENDING || sample > (SAMPLE_UNKNOWN | SAMPLE_REFRESHING) || sample == SAMPLE_REFRESHING || finished && (sample & SAMPLE_REFRESHING) != 0) throw new IllegalArgumentException("Invalid range sample");
            distances = distances.clone();
            samples = samples.clone();
        }

        public boolean hasEnvelopePoint(int direction) {
            return direction >= 0 && direction < distances.length && Float.isFinite(distances[direction]) && distances[direction] > 0.0f;
        }

        public int envelopeDirections() {
            int count = 0;
            for (int i = 0; i < distances.length; i++) if (hasEnvelopePoint(i)) count++;
            return count;
        }

        @Override
        public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    private static void sendError(ServerPlayer player, BlockPos pos, byte error, int matching) {
        PacketDistributor.sendToPlayer(player, new Reply(pos, error, matching, 0L, 0, 0, List.of()));
    }

    public record Query(BlockPos receiverPos, boolean mounted) implements CustomPacketPayload {
        public Query(BlockPos receiverPos) { this(receiverPos, false); }
        public static final Type<Query> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_view_query"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Query> CODEC = StreamCodec.of((buffer, query) -> {
            buffer.writeBlockPos(query.receiverPos);
            buffer.writeBoolean(query.mounted);
        }, buffer -> new Query(buffer.readBlockPos(), buffer.readBoolean()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public enum Status {
        RECEIVABLE,
        INTERFERED,
        INTERFERENCE_ONLY,
        NO_SIGNAL,
        UNKNOWN,
        DISABLED
    }

    private static Status status(FrequencyReceptionBatch batch, int index, FrequencyReceptionQuality.Result result) {
        if (result.unknownPaths() != 0 || Double.isNaN(result.sinrDb())) {
            return Status.UNKNOWN;
        }
        if (result.desiredPower() <= 0.0) {
            return result.interferencePower() > 0.0 ? Status.INTERFERENCE_ONLY : Status.NO_SIGNAL;
        }
        if (!batch.isDetectable(index)) return Status.NO_SIGNAL;
        return batch.isReceivable(index) ? Status.RECEIVABLE : Status.INTERFERED;
    }

    public record PathView(Vec3 transmitter, Vec3 receiver, double combinedAmplitude, boolean completeWithinSearch, List<FrequencyEngine.VisualPath> paths, int enginePaths, String capture, boolean refreshing) {
        public PathView(Vec3 transmitter, Vec3 receiver, double combinedAmplitude, boolean completeWithinSearch, List<FrequencyEngine.VisualPath> paths, int enginePaths, String capture) {
            this(transmitter, receiver, combinedAmplitude, completeWithinSearch, paths, enginePaths, capture, false);
        }

        public PathView(Vec3 transmitter, Vec3 receiver, double combinedAmplitude, boolean completeWithinSearch, List<FrequencyEngine.VisualPath> paths) {
            this(transmitter, receiver, combinedAmplitude, completeWithinSearch, paths, -1, "not observed");
        }

        PathView asRefreshing() {
            return refreshing ? this : new PathView(transmitter, receiver, combinedAmplitude, completeWithinSearch, paths, enginePaths, capture, true);
        }

        public PathView {
            if (paths.size() > 8 || enginePaths < -1 || enginePaths > 8) throw new IllegalArgumentException("Invalid propagation arrival count");
            if (capture == null || capture.length() > 512) throw new IllegalArgumentException("Invalid propagation capture information");
            paths = List.copyOf(paths);
        }
    }

    public record Trace(BlockPos transmitter, double sourceAmplitude, double centerFrequencyHz, double bandwidthHz, double inBandPowerFraction, double amplitude, double distanceMeters, double sinrDb, Status status, PathView pathView, boolean mounted, EndpointAnchor anchor) {
        public Trace(BlockPos transmitter, double sourceAmplitude, double centerFrequencyHz, double bandwidthHz, double inBandPowerFraction, double amplitude, double distanceMeters, double sinrDb, Status status, PathView pathView) {
            this(transmitter, sourceAmplitude, centerFrequencyHz, bandwidthHz, inBandPowerFraction, amplitude, distanceMeters, sinrDb, status, pathView, false, null);
        }

        public Trace(BlockPos transmitter, double sourceAmplitude, double centerFrequencyHz, double bandwidthHz, double inBandPowerFraction, double amplitude, double distanceMeters, double sinrDb, Status status, PathView pathView, boolean mounted) {
            this(transmitter, sourceAmplitude, centerFrequencyHz, bandwidthHz, inBandPowerFraction, amplitude, distanceMeters, sinrDb, status, pathView, mounted, null);
        }
    }

    public record Reply(BlockPos receiverPos, byte error, int matchingSignals, long generation, int offset, int totalTraces, List<Trace> traces, EndpointAnchor receiverAnchor) implements CustomPacketPayload {
        public Reply(BlockPos receiverPos, byte error, int matchingSignals, long generation, int offset, int totalTraces, List<Trace> traces) {
            this(receiverPos, error, matchingSignals, generation, offset, totalTraces, traces, null);
        }
        public static final Type<Reply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_view_reply"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC = StreamCodec.of((buffer, reply) -> {
            if (reply.traces.size() > TRACES_PER_REPLY) throw new IllegalArgumentException("Too many traces in one packet");
            buffer.writeBlockPos(reply.receiverPos);
            buffer.writeByte(reply.error);
            buffer.writeVarInt(reply.matchingSignals);
            buffer.writeLong(reply.generation);
            buffer.writeVarInt(reply.offset);
            buffer.writeVarInt(reply.totalTraces);
            buffer.writeVarInt(reply.traces.size());
            writeAnchor(buffer, reply.receiverAnchor);
            for (Trace trace : reply.traces) {
                buffer.writeBlockPos(trace.transmitter);
                buffer.writeDouble(trace.sourceAmplitude);
                buffer.writeDouble(trace.centerFrequencyHz);
                buffer.writeDouble(trace.bandwidthHz);
                buffer.writeDouble(trace.inBandPowerFraction);
                buffer.writeDouble(trace.amplitude);
                buffer.writeDouble(trace.distanceMeters);
                buffer.writeDouble(trace.sinrDb);
                buffer.writeByte(trace.status.ordinal());
                buffer.writeBoolean(trace.mounted());
                writeAnchor(buffer, trace.anchor());
                buffer.writeBoolean(trace.pathView() != null);
                if (trace.pathView() != null) {
                    PathView view = trace.pathView();
                    writePoint(buffer, view.transmitter());
                    writePoint(buffer, view.receiver());
                    buffer.writeDouble(view.combinedAmplitude());
                    buffer.writeBoolean(view.completeWithinSearch());
                    buffer.writeBoolean(view.refreshing());
                    buffer.writeVarInt(view.enginePaths() + 1);
                    buffer.writeUtf(view.capture(), 512);
                    buffer.writeVarInt(view.paths().size());
                    for (var arrival : view.paths()) {
                        buffer.writeVarInt(arrival.points().size());
                        for (Vec3 point : arrival.points()) writePoint(buffer, point);
                        buffer.writeDouble(arrival.amplitude());
                        buffer.writeDouble(arrival.frequencyHz());
                        buffer.writeDouble(arrival.delaySeconds());
                        buffer.writeDouble(arrival.phaseRadians());
                        buffer.writeByte(arrival.interactions());
                    }
                }
            }
        }, buffer -> {
            BlockPos pos = buffer.readBlockPos();
            byte error = buffer.readByte();
            int total = buffer.readVarInt();
            long generation = buffer.readLong();
            int offset = buffer.readVarInt(), totalTraces = buffer.readVarInt();
            int size = buffer.readVarInt();
            if (size < 0 || size > TRACES_PER_REPLY || totalTraces < 0 || totalTraces > MAX_PACKET_TRACES || offset < 0 || offset > totalTraces || size > totalTraces - offset) {
                throw new IllegalArgumentException("Invalid signal visualization size: " + size);
            }

            EndpointAnchor receiverAnchor = readAnchor(buffer);
            List<Trace> traces = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                BlockPos source = buffer.readBlockPos();
                double sourceAmplitude = buffer.readDouble();
                double centerFrequencyHz = buffer.readDouble();
                double bandwidthHz = buffer.readDouble();
                double inBandPowerFraction = buffer.readDouble();
                double amplitude = buffer.readDouble();
                double distance = buffer.readDouble();
                double sinr = buffer.readDouble();
                int state = buffer.readUnsignedByte();
                var statuses = Status.values();
                if (state >= statuses.length) {
                    throw new IllegalArgumentException("Invalid reception status: " + state);
                }

                boolean mounted = buffer.readBoolean();
                EndpointAnchor anchor = readAnchor(buffer);
                PathView view = null;
                if (buffer.readBoolean()) {
                    Vec3 from = readPoint(buffer), to = readPoint(buffer);
                    double combined = buffer.readDouble();
                    boolean available = buffer.readBoolean();
                    boolean refreshing = buffer.readBoolean();
                    int enginePaths = buffer.readVarInt() - 1;
                    String capture = buffer.readUtf(512);
                    int paths = buffer.readVarInt();
                    if (paths < 0 || paths > 8) throw new IllegalArgumentException("Invalid propagation path count");
                    var arrivals = new ArrayList<FrequencyEngine.VisualPath>(paths);
                    for (int j = 0; j < paths; j++) {
                        int count = buffer.readVarInt();
                        if (count < 0 || count > FrequencyEngine.VisualPath.MAX_POINTS) throw new IllegalArgumentException("Invalid propagation point count");
                        var points = new ArrayList<Vec3>(count);
                        for (int k = 0; k < count; k++) points.add(readPoint(buffer));
                        arrivals.add(new FrequencyEngine.VisualPath(points, buffer.readDouble(), buffer.readDouble(), buffer.readDouble(), buffer.readDouble(), buffer.readUnsignedByte()));
                    }
                    view = new PathView(from, to, combined, available, arrivals, enginePaths, capture, refreshing);
                }

                traces.add(new Trace(source, sourceAmplitude, centerFrequencyHz, bandwidthHz, inBandPowerFraction, amplitude, distance, sinr, statuses[state], view, mounted, anchor));
            }
            return new Reply(pos, error, total, generation, offset, totalTraces, traces, receiverAnchor);
        });

        public Reply {
            if (totalTraces < 0 || totalTraces > MAX_PACKET_TRACES || offset < 0 || offset > totalTraces || traces.size() > totalTraces - offset) throw new IllegalArgumentException("Invalid visualized signal range");
            traces = List.copyOf(traces);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}