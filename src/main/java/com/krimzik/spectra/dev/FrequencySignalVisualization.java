package com.krimzik.spectra.dev;

import com.krimzik.spectra.spectra;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.FrequencyEngine;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.material.FrequencySignalStrengthCurve;
import com.krimzik.spectra.api.FrequencyReceptionQuality;
import com.krimzik.spectra.api.FrequencyReceptionBatch;
import com.krimzik.spectra.api.FrequencySpace;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.FrequencySignalPathDetail;
import com.krimzik.spectra.api.material.FrequencySignalPathDetail.Span;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

public final class FrequencySignalVisualization {
    public static final int MAX_PACKET_TRACES = 16384;
    public static final int RANGE = 256;
    public static final int MAX_PLAYER_DISTANCE = 256;
    public static final int FAST_REFRESH_TICKS = 4;
    public static final int CROWDED_REFRESH_TICKS = 10;
    public static final int RANGE_SEGMENTS = 48;
    public static final int RANGE_REFRESH_TICKS = 40;
    private static final int RANGE_RAYS_PER_TICK = 4;
    public static final int RANGE_SAMPLE_SPACING = 8;
    public static final int RANGE_SAMPLES = RANGE / RANGE_SAMPLE_SPACING + 1;
    public static final byte SAMPLE_PENDING = 0, SAMPLE_BELOW = 1, SAMPLE_ABOVE = 2, SAMPLE_UNKNOWN = 3;
    private static final int RANGE_SAMPLES_PER_TICK = 16;
    private static final long RANGE_BUDGET_NANOS = 2_000_000L;
    public static final double RANGE_DEFAULT_MIN_AMPLITUDE = 0.01;

    public static final byte OK = 0;
    public static final byte INVALID_RECEIVER = 1;
    public static final byte LIMIT_EXCEEDED = 2;
    public static final byte TOO_FAR = 3;
    public static final byte NOT_ALLOWED = 4;

    private static final Map<UUID, Long> LAST_REQUEST = new HashMap<>();
    private static final Map<UUID, RangeScan> RANGE_SCANS = new HashMap<>();
    private static Consumer<Reply> clientReceiver = unused -> {};
    private static Consumer<RangeReply> rangeReceiver = unused -> {};

    private FrequencySignalVisualization() {}

    public static void register(IEventBus modBus) {
        modBus.addListener(FrequencySignalVisualization::registerPayloads);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::onLogout);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::tickRangeScans);
        NeoForge.EVENT_BUS.addListener(FrequencySignalVisualization::onLevelUnload);
    }

    public static void setClientReceiver(Consumer<Reply> receiver) {
        clientReceiver = receiver;
    }

    public static void setRangeReceiver(Consumer<RangeReply> receiver) {
        rangeReceiver = receiver;
    }

    public static boolean exceedsLimit(int count) {
        return count > MAX_PACKET_TRACES;
    }

    public static int refreshInterval(int signals) {
        return signals <= 4 ? FAST_REFRESH_TICKS : CROWDED_REFRESH_TICKS;
    }

    public static BlockPos emitterPlotPos(Vec3 position) {
        return BlockPos.containing(position);
    }

    public static boolean withinViewerRange(Level level, Vec3 viewer, BlockPos receiverPos) {
        return FrequencySpace.distanceSquaredMeters(level, viewer, Vec3.atCenterOf(receiverPos)) <= (double) MAX_PLAYER_DISTANCE * MAX_PLAYER_DISTANCE;
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("3");
        registrar.playToServer(Query.TYPE, Query.CODEC, (query, context) -> context.enqueueWork(() -> handleQuery(query, context)));
        registrar.playToServer(RangeQuery.TYPE, RangeQuery.CODEC, (query, context) -> context.enqueueWork(() -> handleRangeQuery(query, context)));
        registrar.playToClient(RangeReply.TYPE, RangeReply.CODEC, (reply, context) -> context.enqueueWork(() -> rangeReceiver.accept(reply)));
        registrar.playToClient(Reply.TYPE, Reply.CODEC, (reply, context) -> context.enqueueWork(() -> clientReceiver.accept(reply)));
    }

    private static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        LAST_REQUEST.remove(event.getEntity().getUUID());
        RANGE_SCANS.remove(event.getEntity().getUUID());
    }

    private static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) {
            RANGE_SCANS.values().removeIf(scan -> scan.player.serverLevel() == level);
        }
    }

    private static void handleQuery(Query query, net.neoforged.neoforge.network.handling.IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }

        ServerLevel level = player.serverLevel();
        long tick = level.getGameTime();
        Long previous = LAST_REQUEST.get(player.getUUID());
        if (previous != null && tick >= previous && tick - previous < FAST_REFRESH_TICKS) {
            return;
        }
        LAST_REQUEST.put(player.getUUID(), tick);

        BlockPos pos = query.receiverPos();
        if (!player.hasPermissions(2)) {
            sendError(player, pos, NOT_ALLOWED, 0);
            return;
        }
        if (!withinViewerRange(level, player.position(), pos)) {
            sendError(player, pos, TOO_FAR, 0);
            return;
        }

        FrequencyReceiver receiver = loaded(level, pos) ? FrequencyDevReceiver.receiverAt(level, pos) : null;
        if (receiver == null) {
            sendError(player, pos, INVALID_RECEIVER, 0);
            return;
        }

        FrequencyEngine engine = FrequencyApi.get(level);
        engine.receiveInRange(receiver, RANGE, batch -> {
            if (player.isRemoved() || player.serverLevel() != level || !loaded(level, pos) || FrequencyDevReceiver.receiverAt(level, pos) != receiver || !withinViewerRange(level, player.position(), pos)) {
                return;
            }

            Vec3 receiverPosition = FrequencySpace.worldPosition(level, receiver.position());
            FrequencySignalPathDetail detail = null;
            List<Trace> traces = new ArrayList<>(batch.size());

            for (int i = 0; i < batch.size(); i++) {
                if (!FrequencyDevTransmitter.isDevEmitter(batch.emitter(i))) {
                    continue;
                }

                Vec3 transmitter = FrequencySpace.worldPosition(level, batch.emitter(i).position());
                FrequencyReceptionQuality.Result quality = batch.receptionQuality(i);
                double sourceAmplitude = batch.signal(i).amplitude();
                double powerFraction = batch.powerFraction(i);
                double inBandSourceAmplitude = sourceAmplitude * Math.sqrt(powerFraction);
                double received = batch.receivedAmplitude(i);
                double distance = Math.sqrt(batch.distanceSquaredMeters(i));
                FrequencyEngine.VisualReception visual = null;
                if (batch.signal(i).bandwidthHz() == 0.0 && FrequencyMaterialConfig.reflectionEnabled() && FrequencyMaterialConfig.maxPropagationPaths() > 1) {
                    try {
                        visual = engine.inspectVisualReception(batch.signal(i), batch.emitter(i).motionSnapshot(level), receiver.motionSnapshot(level), receiver, RANGE);
                        transmitter = visual.transmitter();
                        powerFraction = visual.directPowerFraction();
                        inBandSourceAmplitude = sourceAmplitude * Math.sqrt(powerFraction);
                        distance = transmitter.distanceTo(visual.receiver());
                    } catch (RuntimeException ignored) {
                        visual = null;
                    }
                }

                FrequencySignalPathDetail.Result path = null;
                if (Double.isFinite(received) && inBandSourceAmplitude > 0.0) {
                    try {
                        if (detail == null) {
                            detail = new FrequencySignalPathDetail(level, receiverPosition, RANGE);
                        }
                        path = detail.describe(transmitter, visual == null ? receiverPosition : visual.receiver(), inBandSourceAmplitude, batch.signal(i).frequencyHz());
                    } catch (RuntimeException exception) {
                        path = null;
                    }
                }

                boolean complete = path != null && path.complete() && !path.limited();

                if (traces.size() >= MAX_PACKET_TRACES) {
                    break;
                }
                traces.add(new Trace(emitterPlotPos(batch.emitter(i).position()), inBandSourceAmplitude,
                        batch.signal(i).frequencyHz(), batch.signal(i).bandwidthHz(), powerFraction, received, distance,
                        quality.sinrDb(), status(batch, i, quality),
                        path == null ? Double.NaN : path.totalLossDb(),
                        path == null ? Double.NaN : path.transmission(),
                        path == null ? Double.NaN : path.predictedAmplitude(),
                        path == null ? 0 : path.materialChanges(),
                        complete, path != null && path.limited(),
                        path != null && path.complete() ? path.spans() : List.of(),
                        visual == null ? null : new PathView(visual.transmitter(), visual.receiver(), visual.directAmplitude(), visual.combinedAmplitude(), visual.completeWithinSearch(), visual.reflections())));
            }

            PacketDistributor.sendToPlayer(player, new Reply(pos, OK, batch.size(), traces));
        });
    }

    private static void handleRangeQuery(RangeQuery query, net.neoforged.neoforge.network.handling.IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) {
            return;
        }
        ServerLevel level = player.serverLevel();
        BlockPos pos = query.transmitterPos();
        if (!player.hasPermissions(2) || !withinViewerRange(level, player.position(), pos)) {
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, NOT_ALLOWED, new float[0], Vec3.ZERO, 0.0, new byte[0], true));
            return;
        }
        if (!Double.isFinite(query.minimumAmplitude()) || query.minimumAmplitude() <= 0.0) {
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, INVALID_RECEIVER, new float[0], Vec3.ZERO, 0.0, new byte[0], true));
            return;
        }
        FrequencySignal signal = loaded(level, pos) ? FrequencyDevTransmitter.signalAt(level, pos) : null;
        if (signal == null) {
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, INVALID_RECEIVER, new float[0], Vec3.ZERO, 0.0, new byte[0], true));
            return;
        }
        RangeScan existing = RANGE_SCANS.get(player.getUUID());
        if (existing != null && existing.pos.equals(pos) && existing.minimumAmplitude == query.minimumAmplitude() && existing.signal.equals(signal)) return;
        Vec3 origin = FrequencySpace.worldPosition(level, Vec3.atCenterOf(pos));
        boolean multipath = FrequencyMaterialConfig.reflectionEnabled() && FrequencyMaterialConfig.maxPropagationPaths() > 1 && signal.bandwidthHz() == 0.0 && signal.amplitude() > 0.0;
        RANGE_SCANS.put(player.getUUID(), new RangeScan(player, pos, signal, query.minimumAmplitude(), origin, multipath ? null : new FrequencySignalPathDetail(level, origin, RANGE), multipath));
    }

    private static boolean loaded(ServerLevel level, BlockPos pos) {
        return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
    }

    private static void tickRangeScans(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level) || RANGE_SCANS.isEmpty()) return;
        long started = System.nanoTime();
        var iterator = RANGE_SCANS.entrySet().iterator();
        while (iterator.hasNext()) {
            RangeScan scan = iterator.next().getValue();
            if (scan.player.serverLevel() != level) continue;
            if (scan.player.isRemoved() || !withinViewerRange(level, scan.player.position(), scan.pos) || !scan.player.hasPermissions(2) || !loaded(level, scan.pos) || !scan.signal.equals(FrequencyDevTransmitter.signalAt(level, scan.pos))) {
                iterator.remove();
                continue;
            }
            Vec3 origin = FrequencySpace.worldPosition(level, Vec3.atCenterOf(scan.pos));
            if (!origin.equals(scan.origin)) {
                scan.origin = origin;
                if (!scan.multipath) scan.detail = new FrequencySignalPathDetail(level, origin, RANGE);
            }

            int work = scan.multipath ? RANGE_SAMPLES_PER_TICK : RANGE_RAYS_PER_TICK;
            for (int j = 0; j < work && scan.nextIndex < scan.count(); j++) {
                if (j > 0 && System.nanoTime() - started >= RANGE_BUDGET_NANOS) break;
                int index = scan.nextIndex++;
                int i = scan.multipath ? index % RANGE_SEGMENTS : index;
                double angle = i * (Math.PI * 2.0 / RANGE_SEGMENTS);
                double distance = scan.multipath ? rangeSampleDistance(index / RANGE_SEGMENTS) : RANGE;
                Vec3 target = scan.origin.add(Math.cos(angle) * distance, 0.0, Math.sin(angle) * distance);
                try {
                    if (scan.multipath) {
                        var result = FrequencyApi.get(level).inspectVisualReception(scan.signal, stationary(scan.origin), stationary(target), null, distance);
                        byte sample = classifySample(result.completeWithinSearch(), result.combinedAmplitude(), scan.minimumAmplitude);
                        scan.samples[index] = sample;
                        if (sample == SAMPLE_ABOVE) scan.distances[i] = (float) distance;
                    } else {
                        var path = scan.detail.describe(scan.origin, target, scan.signal.amplitude(), scan.signal.frequencyHz());
                        scan.distances[i] = boundaryDistance(path, scan.signal.amplitude(), scan.minimumAmplitude);
                    }
                } catch (RuntimeException ignored) {
                    if (scan.multipath) scan.samples[index] = SAMPLE_UNKNOWN;
                    else scan.distances[i] = -1.0f;
                }
            }
            boolean finished = scan.nextIndex == scan.count();
            if (finished || level.getGameTime() - scan.lastReply >= 8) {
                PacketDistributor.sendToPlayer(scan.player, new RangeReply(scan.pos, OK, scan.distances, scan.origin, scan.minimumAmplitude, scan.samples, finished));
                scan.lastReply = level.getGameTime();
            }

            if (finished) iterator.remove();
        }
    }

    public static double rangeSampleDistance(int sampleIndex) {
        return sampleIndex == 0 ? 1.0 : sampleIndex * RANGE_SAMPLE_SPACING;
    }

    static byte classifySample(boolean complete, double amplitude, double minimumAmplitude) {
        if (!complete || !Double.isFinite(amplitude)) return SAMPLE_UNKNOWN;
        return amplitude >= minimumAmplitude ? SAMPLE_ABOVE : SAMPLE_BELOW;
    }

    private static FrequencyMotionSnapshot stationary(Vec3 position) {
        return new FrequencyMotionSnapshot(position.x, position.y, position.z, 0.0, 0.0, 0.0);
    }

    private static final class RangeScan {
        final ServerPlayer player;
        final BlockPos pos;
        final FrequencySignal signal;
        final double minimumAmplitude;
        Vec3 origin;
        FrequencySignalPathDetail detail;
        final boolean multipath;
        final float[] distances = new float[RANGE_SEGMENTS];
        final byte[] samples;
        int nextIndex;
        long lastReply = Long.MIN_VALUE / 2;

        RangeScan(ServerPlayer player, BlockPos pos, FrequencySignal signal, double minimumAmplitude, Vec3 origin, FrequencySignalPathDetail detail, boolean multipath) {
            this.player = player;
            this.pos = pos;
            this.signal = signal;
            this.minimumAmplitude = minimumAmplitude;
            this.origin = origin;
            this.detail = detail;
            this.multipath = multipath;
            this.samples = new byte[multipath ? RANGE_SEGMENTS * RANGE_SAMPLES : 0];
            java.util.Arrays.fill(distances, -1.0f);
        }

        int count() { return multipath ? samples.length : RANGE_SEGMENTS; }
    }

    private static float boundaryDistance(FrequencySignalPathDetail.Result path, double sourceAmplitude, double minimumAmplitude) {
        if (!path.complete() || path.limited() || path.spans().isEmpty()) {
            return -1.0f;
        }
        for (Span span : path.spans()) {
            double atEnd = FrequencySignalStrengthCurve.amplitudeAt(sourceAmplitude, RANGE, span.end(),
                    span.start(), span.startLossDb(), span.lossDbPerMeter(), span.transmission());
            if (atEnd >= minimumAmplitude) {
                continue;
            }
            double low = span.start();
            double high = span.end();
            for (int j = 0; j < 12; j++) {
                double middle = (low + high) * 0.5;
                double amplitude = FrequencySignalStrengthCurve.amplitudeAt(sourceAmplitude, RANGE, middle,
                        span.start(), span.startLossDb(), span.lossDbPerMeter(), span.transmission());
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

    public record RangeQuery(BlockPos transmitterPos, double minimumAmplitude) implements CustomPacketPayload {
        public static final Type<RangeQuery> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_range_query"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RangeQuery> CODEC = StreamCodec.of(
                (buffer, query) -> {
                    buffer.writeBlockPos(query.transmitterPos());
                    buffer.writeDouble(query.minimumAmplitude());
                },
                buffer -> new RangeQuery(buffer.readBlockPos(), buffer.readDouble()));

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

    public record RangeReply(BlockPos transmitterPos, byte error, float[] distances, Vec3 origin, double minimumAmplitude, byte[] samples, boolean finished) implements CustomPacketPayload {
        public static final Type<RangeReply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_range_reply"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RangeReply> CODEC = StreamCodec.of(
                (buffer, reply) -> {
                    buffer.writeBlockPos(reply.transmitterPos());
                    buffer.writeByte(reply.error());
                    buffer.writeVarInt(reply.distances().length);
                    for (float distance : reply.distances()) buffer.writeFloat(distance);
                    writePoint(buffer, reply.origin());
                    buffer.writeDouble(reply.minimumAmplitude());
                    buffer.writeVarInt(reply.samples().length);
                    for (byte sample : reply.samples()) buffer.writeByte(sample);
                    buffer.writeBoolean(reply.finished());
                },
                buffer -> {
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
                    return new RangeReply(pos, error, distances, origin, minimum, samples, buffer.readBoolean());
                });

        public RangeReply {
            if (distances.length != 0 && distances.length != RANGE_SEGMENTS) throw new IllegalArgumentException("Invalid range sample count");
            if (samples.length != 0 && samples.length != RANGE_SEGMENTS * RANGE_SAMPLES) throw new IllegalArgumentException("Invalid multipath sample count");
            for (byte sample : samples) if (sample < SAMPLE_PENDING || sample > SAMPLE_UNKNOWN) throw new IllegalArgumentException("Invalid range sample");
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
        PacketDistributor.sendToPlayer(player, new Reply(pos, error, matching, List.of()));
    }

    public record Query(BlockPos receiverPos) implements CustomPacketPayload {
        public static final Type<Query> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_view_query"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Query> CODEC = StreamCodec.of((buffer, query) -> buffer.writeBlockPos(query.receiverPos), buffer -> new Query(buffer.readBlockPos()));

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

    public record PathView(Vec3 transmitter, Vec3 receiver, double directAmplitude, double combinedAmplitude, boolean completeWithinSearch, List<FrequencyEngine.VisualReflection> reflections) {
        public PathView {
            if (reflections.size() > 7) throw new IllegalArgumentException("Too many reflected arrivals");
            reflections = List.copyOf(reflections);
        }
    }

    public record Trace(BlockPos transmitter, double sourceAmplitude, double centerFrequencyHz, double bandwidthHz, double inBandPowerFraction, double amplitude, double distanceMeters, double sinrDb, Status status, double attenuationDb, double transmissionFactor, double predictedAmplitude, int materialChanges, boolean complete, boolean limited, List<Span> spans, PathView pathView) {
        public Trace {
            if (spans.size() > FrequencySignalPathDetail.MAX_SPANS) {
                throw new IllegalArgumentException("Too many material spans");
            }
            spans = List.copyOf(spans);
        }
    }

    public record Reply(BlockPos receiverPos, byte error, int matchingSignals, List<Trace> traces) implements CustomPacketPayload {
        public static final Type<Reply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_view_reply"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Reply> CODEC = StreamCodec.of(
                (buffer, reply) -> {
                    buffer.writeBlockPos(reply.receiverPos);
                    buffer.writeByte(reply.error);
                    buffer.writeVarInt(reply.matchingSignals);
                    buffer.writeVarInt(reply.traces.size());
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
                        buffer.writeDouble(trace.attenuationDb);
                        buffer.writeDouble(trace.transmissionFactor);
                        buffer.writeDouble(trace.predictedAmplitude);
                        buffer.writeVarInt(trace.materialChanges);
                        buffer.writeBoolean(trace.complete);
                        buffer.writeBoolean(trace.limited);
                        buffer.writeVarInt(trace.spans.size());
                        for (Span span : trace.spans) {
                            buffer.writeDouble(span.start());
                            buffer.writeDouble(span.end());
                            buffer.writeResourceLocation(span.material());
                            buffer.writeDouble(span.startLossDb());
                            buffer.writeDouble(span.lossDbPerMeter());
                            buffer.writeDouble(span.transmission());
                        }
                        buffer.writeBoolean(trace.pathView() != null);
                        if (trace.pathView() != null) {
                            PathView view = trace.pathView();
                            writePoint(buffer, view.transmitter());
                            writePoint(buffer, view.receiver());
                            buffer.writeDouble(view.directAmplitude());
                            buffer.writeDouble(view.combinedAmplitude());
                            buffer.writeBoolean(view.completeWithinSearch());
                            buffer.writeVarInt(view.reflections().size());
                            for (var reflected : view.reflections()) {
                                writePoint(buffer, reflected.bounce());
                                buffer.writeDouble(reflected.amplitude());
                                buffer.writeDouble(reflected.frequencyHz());
                                buffer.writeDouble(reflected.delaySeconds());
                                buffer.writeDouble(reflected.phaseRadians());
                            }
                        }
                    }
                },
                buffer -> {
                    BlockPos pos = buffer.readBlockPos();
                    byte error = buffer.readByte();
                    int total = buffer.readVarInt();
                    int size = buffer.readVarInt();
                    if (size < 0 || size > MAX_PACKET_TRACES) {
                        throw new IllegalArgumentException("Invalid signal visualization size: " + size);
                    }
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
                        double attenuationDb = buffer.readDouble();
                        double transmissionFactor = buffer.readDouble();
                        double predictedAmplitude = buffer.readDouble();
                        int changes = buffer.readVarInt();
                        boolean complete = buffer.readBoolean();
                        boolean limited = buffer.readBoolean();
                        int segmentCount = buffer.readVarInt();
                        if (segmentCount < 0 || segmentCount > FrequencySignalPathDetail.MAX_SPANS) {
                            throw new IllegalArgumentException("Invalid material span count: " + segmentCount);
                        }
                        List<Span> spans = new ArrayList<>(segmentCount);
                        for (int s = 0; s < segmentCount; s++) {
                            double from = buffer.readDouble();
                            double to = buffer.readDouble();
                            ResourceLocation material = buffer.readResourceLocation();
                            double startDb = buffer.readDouble();
                            double dbPerMeter = buffer.readDouble();
                            double transmission = buffer.readDouble();
                            spans.add(new Span(from, to, material, startDb, dbPerMeter, transmission));
                        }
                        PathView view = null;
                        if (buffer.readBoolean()) {
                            Vec3 from = readPoint(buffer), to = readPoint(buffer);
                            double direct = buffer.readDouble(), combined = buffer.readDouble();
                            boolean available = buffer.readBoolean();
                            int paths = buffer.readVarInt();
                            if (paths < 0 || paths > 7) throw new IllegalArgumentException("Invalid reflected path count");
                            var reflected = new ArrayList<FrequencyEngine.VisualReflection>(paths);
                            for (int j = 0; j < paths; j++) {
                                reflected.add(new FrequencyEngine.VisualReflection(readPoint(buffer), buffer.readDouble(), buffer.readDouble(), buffer.readDouble(), buffer.readDouble()));
                            }
                            view = new PathView(from, to, direct, combined, available, reflected);
                        }
                        traces.add(new Trace(source, sourceAmplitude, centerFrequencyHz, bandwidthHz, inBandPowerFraction, amplitude, distance, sinr, statuses[state], attenuationDb, transmissionFactor, predictedAmplitude, changes, complete, limited, spans, view));
                    }
                    return new Reply(pos, error, total, traces);
                }
        );

        public Reply {
            if (traces.size() > MAX_PACKET_TRACES) {
                throw new IllegalArgumentException("Too many visualized signals");
            }
            traces = List.copyOf(traces);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}