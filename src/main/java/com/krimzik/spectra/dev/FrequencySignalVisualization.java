package com.krimzik.spectra.dev;

import com.krimzik.spectra.spectra;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.FrequencyEngine;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.material.FrequencySignalStrengthCurve;
import com.krimzik.spectra.api.FrequencyReceptionQuality;
import com.krimzik.spectra.api.FrequencySpace;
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
        var registrar = event.registrar("2");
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

        FrequencyReceiver receiver = FrequencyDevReceiver.receiverAt(level, pos);
        if (receiver == null) {
            sendError(player, pos, INVALID_RECEIVER, 0);
            return;
        }

        FrequencyEngine engine = FrequencyApi.get(level);
        engine.receiveInRange(receiver, RANGE, batch -> {
            if (player.isRemoved() || player.serverLevel() != level || FrequencyDevReceiver.receiverAt(level, pos) != receiver
                    || !withinViewerRange(level, player.position(), pos)) {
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

                FrequencySignalPathDetail.Result path = null;
                if (Double.isFinite(received) && inBandSourceAmplitude > 0.0) {
                    try {
                        if (detail == null) {
                            detail = new FrequencySignalPathDetail(level, receiverPosition, RANGE);
                        }
                        path = detail.describe(transmitter, receiverPosition, inBandSourceAmplitude, batch.signal(i).frequencyHz());
                    } catch (RuntimeException exception) {
                        path = null;
                    }
                }

                boolean complete = path != null && path.complete() && !path.limited() && Math.abs(path.predictedAmplitude() - received) <= 1.0e-7 * Math.max(1.0e-10, Math.abs(received));

                if (traces.size() >= MAX_PACKET_TRACES) {
                    break;
                }
                traces.add(new Trace(emitterPlotPos(batch.emitter(i).position()), inBandSourceAmplitude,
                        batch.signal(i).frequencyHz(), batch.signal(i).bandwidthHz(), powerFraction, received, distance,
                        quality.sinrDb(), status(quality),
                        path == null ? Double.NaN : path.totalLossDb(),
                        path == null ? Double.NaN : path.transmission(),
                        path == null ? Double.NaN : path.predictedAmplitude(),
                        path == null ? 0 : path.materialChanges(),
                        complete, path != null && path.limited(),
                        path != null && path.complete() ? path.spans() : List.of()));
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
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, NOT_ALLOWED, new float[0]));
            return;
        }
        if (!Double.isFinite(query.minimumAmplitude()) || query.minimumAmplitude() <= 0.0) {
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, INVALID_RECEIVER, new float[0]));
            return;
        }
        FrequencySignal signal = FrequencyDevTransmitter.signalAt(level, pos);
        if (signal == null) {
            PacketDistributor.sendToPlayer(player, new RangeReply(pos, INVALID_RECEIVER, new float[0]));
            return;
        }
        if (RANGE_SCANS.containsKey(player.getUUID())) {
            return;
        }
        Vec3 origin = FrequencySpace.worldPosition(level, Vec3.atCenterOf(pos));
        RANGE_SCANS.put(player.getUUID(), new RangeScan(player, pos, signal, query.minimumAmplitude(), origin,
                new FrequencySignalPathDetail(level, origin, RANGE), new float[RANGE_SEGMENTS]));
    }

    private static void tickRangeScans(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level) || RANGE_SCANS.isEmpty()) {
            return;
        }
        var iterator = RANGE_SCANS.entrySet().iterator();
        while (iterator.hasNext()) {
            RangeScan scan = iterator.next().getValue();
            if (scan.player.serverLevel() != level) continue;
            if (scan.player.isRemoved() || !withinViewerRange(level, scan.player.position(), scan.pos)
                    || !scan.player.hasPermissions(2) || FrequencyDevTransmitter.signalAt(level, scan.pos) == null) {
                iterator.remove();
                continue;
            }
            for (int j = 0; j < RANGE_RAYS_PER_TICK && scan.nextIndex < RANGE_SEGMENTS; j++, scan.nextIndex++) {
                int i = scan.nextIndex;
                double angle = i * (Math.PI * 2.0 / RANGE_SEGMENTS);
                Vec3 target = scan.origin.add(Math.cos(angle) * RANGE, 0.0, Math.sin(angle) * RANGE);
                try {
                    FrequencySignalPathDetail.Result path = scan.detail.describe(scan.origin, target,
                            scan.signal.amplitude(), scan.signal.frequencyHz());
                    scan.distances[i] = boundaryDistance(path, scan.signal.amplitude(), scan.minimumAmplitude);
                } catch (RuntimeException ignored) {
                    scan.distances[i] = -1.0f;
                }
            }
            if (scan.nextIndex == RANGE_SEGMENTS) {
                PacketDistributor.sendToPlayer(scan.player, new RangeReply(scan.pos, OK, scan.distances));
                iterator.remove();
            }
        }
    }

    private static final class RangeScan {
        final ServerPlayer player;
        final BlockPos pos;
        final FrequencySignal signal;
        final double minimumAmplitude;
        final Vec3 origin;
        final FrequencySignalPathDetail detail;
        final float[] distances;
        int nextIndex;

        RangeScan(ServerPlayer player, BlockPos pos, FrequencySignal signal, double minimumAmplitude, Vec3 origin,
                  FrequencySignalPathDetail detail, float[] distances) {
            this.player = player;
            this.pos = pos;
            this.signal = signal;
            this.minimumAmplitude = minimumAmplitude;
            this.origin = origin;
            this.detail = detail;
            this.distances = distances;
        }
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

    public record RangeReply(BlockPos transmitterPos, byte error, float[] distances) implements CustomPacketPayload {
        public static final Type<RangeReply> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(spectra.MODID, "signal_range_reply"));
        public static final StreamCodec<RegistryFriendlyByteBuf, RangeReply> CODEC = StreamCodec.of(
                (buffer, reply) -> {
                    buffer.writeBlockPos(reply.transmitterPos());
                    buffer.writeByte(reply.error());
                    buffer.writeVarInt(reply.distances().length);
                    for (float distance : reply.distances()) buffer.writeFloat(distance);
                },
                buffer -> {
                    BlockPos pos = buffer.readBlockPos();
                    byte error = buffer.readByte();
                    int size = buffer.readVarInt();
                    if (size < 0 || size > RANGE_SEGMENTS) throw new IllegalArgumentException("Invalid range sample count");
                    float[] distances = new float[size];
                    for (int i = 0; i < size; i++) distances[i] = buffer.readFloat();
                    return new RangeReply(pos, error, distances);
                });

        public RangeReply {
            if (distances.length != 0 && distances.length != RANGE_SEGMENTS) {
                throw new IllegalArgumentException("Invalid range sample count");
            }
            distances = distances.clone();
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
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

    private static Status status(FrequencyReceptionQuality.Result result) {
        if (result.unknownPaths() != 0 || Double.isNaN(result.sinrDb())) {
            return Status.UNKNOWN;
        }
        if (result.desiredPower() <= 0.0) {
            return result.interferencePower() > 0.0 ? Status.INTERFERENCE_ONLY : Status.NO_SIGNAL;
        }
        return result.meetsSinr(0.0) ? Status.RECEIVABLE : Status.INTERFERED;
    }

    public record Trace(BlockPos transmitter, double sourceAmplitude, double centerFrequencyHz, double bandwidthHz, double inBandPowerFraction, double amplitude, double distanceMeters, double sinrDb, Status status, double attenuationDb, double transmissionFactor, double predictedAmplitude, int materialChanges, boolean complete, boolean limited, List<Span> spans) {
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
                        traces.add(new Trace(source, sourceAmplitude, centerFrequencyHz, bandwidthHz, inBandPowerFraction, amplitude, distance, sinr, statuses[state], attenuationDb, transmissionFactor, predictedAmplitude, changes, complete, limited, spans));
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
