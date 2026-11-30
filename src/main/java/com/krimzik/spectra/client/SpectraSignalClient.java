package com.krimzik.spectra.client;

import com.krimzik.spectra.dev.FrequencySignalVisualization.Status;
import dev.ryanhcode.sable.companion.ClientSubLevelAccess;
import dev.ryanhcode.sable.companion.SableCompanion;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import com.krimzik.spectra.api.material.FrequencySignalPathDetail.Span;
import com.krimzik.spectra.api.material.FrequencySignalStrengthCurve;
import com.krimzik.spectra.dev.FrequencyDevReceiver;
import com.krimzik.spectra.dev.FrequencyDevTransmitter;
import com.krimzik.spectra.dev.FrequencySignalVisualization;
import com.krimzik.spectra.dev.FrequencySignalVisualization.Reply;
import com.krimzik.spectra.dev.FrequencySignalVisualization.RangeReply;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.krimzik.spectra.dev.FrequencySignalVisualization.Trace;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;

import java.util.List;
import java.util.Locale;

public final class SpectraSignalClient {
    private static boolean enabled;
    private static boolean rangeMode;
    private static BlockPos rangeTransmitter;
    private static RangeReply rangeSnapshot;
    private static double minimumRangeAmplitude = FrequencySignalVisualization.RANGE_DEFAULT_MIN_AMPLITUDE;
    private static ClientLevel selectedLevel;
    private static BlockPos receiver;
    private static Reply snapshot;
    private static int refreshTicks;
    private static int responseAge;
    private static int lastStatusHash = Integer.MIN_VALUE;
    private static final int MAX_PATH_LINES = 128;

    private SpectraSignalClient() {}

    public static void registerCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("spectra_signals")
                .executes(ctx -> toggle())
                .then(Commands.literal("on").executes(ctx -> start()))
                .then(Commands.literal("off").executes(ctx -> stop()))
                .then(Commands.literal("info").executes(ctx -> info()))
                .then(Commands.literal("detail").executes(ctx -> detail()))
                .then(Commands.literal("range")
                        .executes(ctx -> startRange(FrequencySignalVisualization.RANGE_DEFAULT_MIN_AMPLITUDE))
                        .then(Commands.argument("minimumAmplitude", DoubleArgumentType.doubleArg(1.0e-12))
                                .executes(ctx -> startRange(DoubleArgumentType.getDouble(ctx, "minimumAmplitude"))))));
    }

    private static int toggle() {
        return enabled ? stop() : start();
    }

    private static int start() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || !(mc.hitResult instanceof BlockHitResult hit)
                || mc.hitResult.getType() != HitResult.Type.BLOCK
                || !FrequencyDevReceiver.isDevReceiver(mc.level.getBlockEntity(hit.getBlockPos()))) {
            message("Look at a Spectra receiver block and use /spectra_signals on.");
            return 0;
        }

        rangeMode = false;
        rangeSnapshot = null;
        rangeTransmitter = null;
        receiver = hit.getBlockPos().immutable();
        selectedLevel = mc.level;
        enabled = true;
        snapshot = null;
        refreshTicks = 0;
        responseAge = 0;
        lastStatusHash = Integer.MIN_VALUE;
        message("Signal view enabled for receiver at " + receiver.toShortString() + ".");
        return 1;
    }

    private static int startRange(double minimumAmplitude) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || !(mc.hitResult instanceof BlockHitResult hit)
                || mc.hitResult.getType() != HitResult.Type.BLOCK
                || !FrequencyDevTransmitter.isDevTransmitter(mc.level.getBlockEntity(hit.getBlockPos()))) {
            message("Look at a Spectra transmitter block and use /spectra_signals range [minimumAmplitude].");
            return 0;
        }
        selectedLevel = mc.level;
        receiver = null;
        snapshot = null;
        rangeMode = true;
        enabled = true;
        rangeTransmitter = hit.getBlockPos().immutable();
        rangeSnapshot = null;
        minimumRangeAmplitude = minimumAmplitude;
        refreshTicks = 0;
        responseAge = 0;
        message(String.format(Locale.ROOT, "Range boundary for transmitter %s at minimum received amplitude %.5g (horizontal, max %d m).",
                rangeTransmitter.toShortString(), minimumAmplitude, FrequencySignalVisualization.RANGE));
        return 1;
    }

    private static int stop() {
        enabled = false;
        selectedLevel = null;
        receiver = null;
        snapshot = null;
        rangeMode = false;
        rangeTransmitter = null;
        rangeSnapshot = null;
        message("Signal view disabled.");
        return 1;
    }

    private static int info() {
        if (!enabled || snapshot == null || snapshot.error() != FrequencySignalVisualization.OK) {
            message("No signal readings yet. Look at a receiver and use /spectra_signals on.");
            return 0;
        }

        message("Receiver " + snapshot.receiverPos().toShortString() + ", matching signals " + snapshot.matchingSignals()
                + ", visible transmitters " + snapshot.traces().size() + ".");
        for (Trace trace : snapshot.traces()) {
            message(String.format(Locale.ROOT,
                    "TX %s: %s | %.1f m | %.3f MHz / %.0f Hz band | in-band %.1f%% | received %.5g | SINR %.2f dB | material loss %.2f dB | transmission %.4f%s",
                    trace.transmitter().toShortString(), trace.status(), trace.distanceMeters(),
                    trace.centerFrequencyHz() * 1.0e-6, trace.bandwidthHz(), trace.inBandPowerFraction() * 100.0,
                    trace.amplitude(), trace.sinrDb(), trace.attenuationDb(), trace.transmissionFactor(),
                    trace.complete() ? "" : trace.limited() ? " | detail limit reached" : " | detail unavailable"));
        }
        if (snapshot.traces().size() == 1) {
            detail();
        }
        return 1;
    }

    private static int detail() {
        if (!enabled || snapshot == null || snapshot.traces().isEmpty()) {
            message("No signal details available.");
            return 0;
        }
        Trace trace = snapshot.traces().getFirst();
        if (trace.spans().isEmpty()) {
            message("No material path details available for this signal.");
            return 0;
        }
        message("Material path from " + trace.transmitter().toShortString() + " (first 16 segments, "
                + trace.materialChanges() + " material changes):");
        List<Span> spans = trace.spans();
        for (int i = 0; i < Math.min(16, spans.size()); i++) {
            Span span = spans.get(i);
            double fromDistance = trace.distanceMeters() * span.start();
            double toDistance = trace.distanceMeters() * span.end();
            double fromAmplitude = sample(trace, span, span.start());
            double toAmplitude = sample(trace, span, span.end());
            message(String.format(Locale.ROOT,
                    "%.2f–%.2f m: %s | %.3f dB/m | strength %.4g -> %.4g",
                    fromDistance, toDistance, span.material().toString(), span.lossDbPerMeter(),
                    fromAmplitude, toAmplitude));
        }
        if (spans.size() > 16) {
            message("Additional segments: " + (spans.size() - 16) + ".");
        }
        if (!trace.complete()) {
            message("This path's detail is incomplete or differs from the current reception snapshot.");
        }
        return 1;
    }

    private static void message(String value) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendSystemMessage(Component.literal("[Spectra] " + value));
        }
    }

    public static void onTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (!enabled) {
            return;
        }
        if (mc.player == null || mc.level == null || mc.level != selectedLevel) {
            enabled = false;
            snapshot = null;
            selectedLevel = null;
            receiver = null;
            rangeTransmitter = null;
            rangeSnapshot = null;
            rangeMode = false;
            return;
        }
        if (rangeMode) {
            tickRange(mc);
            return;
        }
        if (receiver == null || !mc.level.getChunkSource().hasChunk(receiver.getX() >> 4, receiver.getZ() >> 4) || !FrequencyDevReceiver.isDevReceiver(mc.level.getBlockEntity(receiver))) {
            stop();
            return;
        }
        if (!FrequencySignalVisualization.withinViewerRange(mc.level, mc.player.position(), receiver)) {
            stop();
            return;
        }

        if (responseAge < 1000) {
            responseAge++;
        }
        if (responseAge > 60) {
            snapshot = null;
        }
        if (refreshTicks > 0) {
            refreshTicks--;
            return;
        }
        refreshTicks = FrequencySignalVisualization.refreshInterval(snapshot == null ? 1 : snapshot.traces().size()) - 1;
        PacketDistributor.sendToServer(new FrequencySignalVisualization.Query(receiver));
    }

    private static void tickRange(Minecraft mc) {
        if (rangeTransmitter == null
                || !mc.level.getChunkSource().hasChunk(rangeTransmitter.getX() >> 4, rangeTransmitter.getZ() >> 4)
                || !FrequencyDevTransmitter.isDevTransmitter(mc.level.getBlockEntity(rangeTransmitter))
                || !FrequencySignalVisualization.withinViewerRange(mc.level, mc.player.position(), rangeTransmitter)) {
            stop();
            return;
        }
        if (responseAge < 1000) responseAge++;
        if (responseAge > FrequencySignalVisualization.RANGE_REFRESH_TICKS * 4) rangeSnapshot = null;
        if (refreshTicks > 0) {
            refreshTicks--;
            return;
        }
        refreshTicks = FrequencySignalVisualization.RANGE_REFRESH_TICKS - 1;
        PacketDistributor.sendToServer(new FrequencySignalVisualization.RangeQuery(rangeTransmitter, minimumRangeAmplitude));
    }

    public static void receiveRange(RangeReply reply) {
        if (!enabled || !rangeMode || rangeTransmitter == null || !rangeTransmitter.equals(reply.transmitterPos())
                || Minecraft.getInstance().level != selectedLevel) {
            return;
        }
        responseAge = 0;
        if (reply.error() != FrequencySignalVisualization.OK) {
            stop();
            return;
        }
        rangeSnapshot = reply;
    }

    public static void receive(Reply reply) {
        if (!enabled || receiver == null || !receiver.equals(reply.receiverPos()) || Minecraft.getInstance().level != selectedLevel) {
            return;
        }
        responseAge = 0;
        if (reply.error() != FrequencySignalVisualization.OK) {
            snapshot = null;
            if (reply.error() == FrequencySignalVisualization.LIMIT_EXCEEDED) {
                message("Signal visualizer packet safety limit exceeded.");
            } else if (reply.error() == FrequencySignalVisualization.NOT_ALLOWED) {
                message("Only server operators can use the signal visualizer.");
            } else if (reply.error() == FrequencySignalVisualization.TOO_FAR) {
                message("Move closer to the receiver.");
            } else {
                message("Receiver is no longer available.");
            }
            enabled = false;
            selectedLevel = null;
            receiver = null;
            return;
        }

        snapshot = reply;
        int hash = reply.traces().size();
        for (Trace trace : reply.traces()) {
            hash = 31 * hash + trace.status().ordinal();
            hash = 31 * hash + trace.transmitter().hashCode();
        }
        if (hash != lastStatusHash) {
            lastStatusHash = hash;
            long clear = reply.traces().stream().filter(t -> t.status() == Status.RECEIVABLE).count();
            long interfered = reply.traces().stream().filter(t -> t.status() == Status.INTERFERED).count();
            message("Signals: " + reply.traces().size() + " | clear: " + clear + " | interfered: " + interfered
                    + ". Use /spectra_signals info for readings.");
        }
    }

    public static void render(RenderLevelStageEvent event) {
        if (!enabled || (snapshot == null && !rangeMode) || event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.level != selectedLevel || mc.player == null) {
            return;
        }
        if (rangeMode) {
            renderRange(event, mc);
            return;
        }
        PoseStack pose = event.getPoseStack();
        if (pose == null) {
            return;
        }

        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        Endpoint receiverEndpoint = endpoint(mc.level, snapshot.receiverPos(), partialTick);
        if (receiverEndpoint == null) {
            return;
        }

        Vec3 camera = event.getCamera().getPosition();
        var buffers = mc.renderBuffers().bufferSource();
        VertexConsumer consumer = buffers.getBuffer(RenderType.lines());
        pose.pushPose();
        pose.translate(-camera.x, -camera.y, -camera.z);
        Vec3 end = receiverEndpoint.world();
        float time = (mc.level.getGameTime() + partialTick) / 20.0f;

        renderMarker(pose, consumer, receiverEndpoint, new float[]{0.2f, 0.7f, 1.0f});

        for (Trace trace : snapshot.traces()) {
            Endpoint transmitterEndpoint = endpoint(mc.level, trace.transmitter(), partialTick);
            if (transmitterEndpoint == null) {
                continue;
            }
            Vec3 start = transmitterEndpoint.world();
            float[] color = color(trace.status());
            renderMarker(pose, consumer, transmitterEndpoint, color);

            if (!trace.complete() || trace.spans().isEmpty()) {
                line(pose, consumer, start, end, color, 0.15f, 0.15f);
                continue;
            }

            int boundaryMarkers = 0;
            int extraLines = Math.max(0, MAX_PATH_LINES - trace.spans().size());
            Span previous = null;
            for (Span span : trace.spans()) {
                int wanted = Math.min(16, Math.max(1, (int) Math.ceil((span.end() - span.start()) * trace.distanceMeters() * 0.25)));
                int steps = 1 + Math.min(extraLines, wanted - 1);
                extraLines -= steps - 1;
                for (int step = 0; step < steps; step++) {
                    double a = span.start() + (span.end() - span.start()) * step / steps;
                    double b = span.start() + (span.end() - span.start()) * (step + 1) / steps;
                    float fadeA = brightness(sample(trace, span, a), trace.sourceAmplitude());
                    float fadeB = brightness(sample(trace, span, b), trace.sourceAmplitude());
                    line(pose, consumer, start.lerp(end, a), start.lerp(end, b), color, fadeA, fadeB);
                }

                if (previous != null && !previous.material().equals(span.material()) && boundaryMarkers++ < 24) {
                    Vec3 point = start.lerp(end, span.start());
                    double side = 0.075;
                    LevelRenderer.renderLineBox(pose, consumer,
                            new AABB(point.x - side, point.y - side, point.z - side,
                                    point.x + side, point.y + side, point.z + side),
                            0.4f, 0.9f, 1.0f, 1.0f);
                }
                previous = span;
            }

            for (int pulse = 0; pulse < 3; pulse++) {
                double fraction = (time * 0.55 + pulse / 3.0) % 1.0;
                Span span = findSpan(trace.spans(), fraction);
                if (span == null) {
                    continue;
                }
                float fade = brightness(sample(trace, span, fraction), trace.sourceAmplitude());
                if (fade < 0.025f) {
                    continue;
                }
                Vec3 center = start.lerp(end, fraction);
                double size = 0.06 + fade * 0.065;
                LevelRenderer.renderLineBox(pose, consumer,
                        new AABB(center.x - size, center.y - size, center.z - size,
                                center.x + size, center.y + size, center.z + size),
                        color[0] * fade, color[1] * fade, color[2] * fade, 1.0f);
            }
        }

        pose.popPose();
        buffers.endBatch(RenderType.lines());
    }

    private static void renderRange(RenderLevelStageEvent event, Minecraft mc) {
        if (rangeSnapshot == null || rangeTransmitter == null || rangeSnapshot.distances().length != FrequencySignalVisualization.RANGE_SEGMENTS) {
            return;
        }
        PoseStack pose = event.getPoseStack();
        if (pose == null) return;
        Endpoint source = endpoint(mc.level, rangeTransmitter, event.getPartialTick().getGameTimeDeltaPartialTick(false));
        if (source == null) return;
        float[] color = new float[]{0.2f, 0.7f, 1.0f};
        var buffers = mc.renderBuffers().bufferSource();
        VertexConsumer consumer = buffers.getBuffer(RenderType.lines());
        Vec3 camera = event.getCamera().getPosition();
        pose.pushPose();
        pose.translate(-camera.x, -camera.y, -camera.z);
        renderMarker(pose, consumer, source, color);
        float[] distances = rangeSnapshot.distances();
        int count = distances.length;
        Vec3 center = source.world();
        for (int i = 0; i < count; i++) {
            int next = (i + 1) % count;
            if (distances[i] < 0.0f || distances[next] < 0.0f) continue;
            double a = (Math.PI * 2.0 * i) / count;
            double b = (Math.PI * 2.0 * next) / count;
            Vec3 from = center.add(Math.cos(a) * distances[i], 0.0, Math.sin(a) * distances[i]);
            Vec3 to = center.add(Math.cos(b) * distances[next], 0.0, Math.sin(b) * distances[next]);
            line(pose, consumer, from, to, color, 0.75f, 0.75f);
        }
        pose.popPose();
        buffers.endBatch(RenderType.lines());
    }

    private record Endpoint(BlockPos block, Vec3 world, Pose3dc pose) {}

    private static Endpoint endpoint(ClientLevel level, BlockPos pos, float partialTick) {
        var sublevel = SableCompanion.INSTANCE.getContaining(level, pos);
        Pose3dc pose = sublevel instanceof ClientSubLevelAccess ship ? ship.renderPose(partialTick)
                : sublevel == null ? null : sublevel.logicalPose();
        if (pose == null && SableCompanion.INSTANCE.isInPlotGrid(level, pos)) {
            return null;
        }
        Vec3 local = Vec3.atCenterOf(pos);
        return new Endpoint(pos, pose == null ? local : pose.transformPosition(local), pose);
    }

    private static void renderMarker(PoseStack stack, VertexConsumer consumer, Endpoint endpoint, float[] color) {
        Pose3dc pose = endpoint.pose();
        if (pose == null) {
            Vec3 world = endpoint.world();
            LevelRenderer.renderLineBox(stack, consumer, new AABB(world.x - 0.54, world.y - 0.54, world.z - 0.54,
                    world.x + 0.54, world.y + 0.54, world.z + 0.54), color[0], color[1], color[2], 1.0f);
            return;
        }

        BlockPos block = endpoint.block();
        Vec3[] corners = new Vec3[8];
        for (int i = 0; i < corners.length; i++) {
            double x = block.getX() + ((i & 1) == 0 ? -0.04 : 1.04);
            double y = block.getY() + ((i & 2) == 0 ? -0.04 : 1.04);
            double z = block.getZ() + ((i & 4) == 0 ? -0.04 : 1.04);
            corners[i] = pose.transformPosition(new Vec3(x, y, z));
        }
        for (int i = 0; i < 8; i++) {
            if ((i & 1) == 0) line(stack, consumer, corners[i], corners[i | 1], color, 1.0f, 1.0f);
            if ((i & 2) == 0) line(stack, consumer, corners[i], corners[i | 2], color, 1.0f, 1.0f);
            if ((i & 4) == 0) line(stack, consumer, corners[i], corners[i | 4], color, 1.0f, 1.0f);
        }
    }

    private static Span findSpan(List<Span> spans, double fraction) {
        for (Span span : spans) {
            if (fraction >= span.start() && fraction <= span.end()) {
                return span;
            }
        }
        return null;
    }

    private static double sample(Trace trace, Span span, double fraction) {
        return FrequencySignalStrengthCurve.amplitudeAt(trace.sourceAmplitude(), trace.distanceMeters(),
                fraction, span.start(), span.startLossDb(), span.lossDbPerMeter(), span.transmission());
    }

    private static float brightness(double amplitude, double sourceAmplitude) {
        if (!(sourceAmplitude > 0.0) || !(amplitude > 0.0) || !Double.isFinite(amplitude)) {
            return 0.0f;
        }
        return (float) Math.pow(Math.min(1.0, amplitude / sourceAmplitude), 0.45);
    }

    private static float[] color(Status status) {
        return switch (status) {
            case RECEIVABLE -> new float[]{0.2f, 1.0f, 0.3f};
            case INTERFERED -> new float[]{1.0f, 0.6f, 0.1f};
            case INTERFERENCE_ONLY -> new float[]{1.0f, 0.3f, 0.12f};
            case NO_SIGNAL -> new float[]{0.55f, 0.55f, 0.55f};
            case UNKNOWN -> new float[]{1.0f, 0.15f, 0.2f};
            case DISABLED -> new float[]{0.6f, 0.4f, 1.0f};
        };
    }

    private static void line(PoseStack pose, VertexConsumer consumer, Vec3 from, Vec3 to,
                             float[] color, float brightnessFrom, float brightnessTo) {
        Vec3 difference = to.subtract(from);
        double length = difference.length();
        if (!(length > 0.0)) {
            return;
        }
        Vec3 direction = difference.scale(1.0 / length);
        Matrix4f matrix = pose.last().pose();
        consumer.addVertex(matrix, (float) from.x, (float) from.y, (float) from.z)
                .setColor(color[0] * brightnessFrom, color[1] * brightnessFrom, color[2] * brightnessFrom, 1.0f)
                .setNormal(pose.last(), (float) direction.x, (float) direction.y, (float) direction.z);
        consumer.addVertex(matrix, (float) to.x, (float) to.y, (float) to.z)
                .setColor(color[0] * brightnessTo, color[1] * brightnessTo, color[2] * brightnessTo, 1.0f)
                .setNormal(pose.last(), (float) direction.x, (float) direction.y, (float) direction.z);
    }
}
