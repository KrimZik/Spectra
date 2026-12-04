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
    private static RangeReply completedRangeSnapshot;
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
        if (mc.level == null || mc.player == null || !(mc.hitResult instanceof BlockHitResult hit) || mc.hitResult.getType() != HitResult.Type.BLOCK || !FrequencyDevReceiver.isDevReceiver(mc.level.getBlockEntity(hit.getBlockPos()))) {
            message("Look at a Spectra receiver block and use /spectra_signals on.");
            return 0;
        }

        rangeMode = false;
        rangeSnapshot = null;
        completedRangeSnapshot = null;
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
        if (mc.level == null || mc.player == null || !(mc.hitResult instanceof BlockHitResult hit) || mc.hitResult.getType() != HitResult.Type.BLOCK || !FrequencyDevTransmitter.isDevTransmitter(mc.level.getBlockEntity(hit.getBlockPos()))) {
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
        completedRangeSnapshot = null;
        minimumRangeAmplitude = minimumAmplitude;
        refreshTicks = 0;
        responseAge = 0;
        message(String.format(Locale.ROOT, "Range view for transmitter %s at minimum received amplitude %.5g (horizontal, max %d m; multipath samples every 8 m).", rangeTransmitter.toShortString(), minimumAmplitude, FrequencySignalVisualization.RANGE));
        message("Multipath coverage samples: green = received, red = below threshold, gray = unknown. Blue = outer sampled envelope; dimmed samples = older readings being refreshed.");
        return 1;
    }

    private static int stop() {
        if (enabled && Minecraft.getInstance().getConnection() != null) PacketDistributor.sendToServer(new FrequencySignalVisualization.StopQuery());
        enabled = false;
        selectedLevel = null;
        receiver = null;
        snapshot = null;
        rangeMode = false;
        rangeTransmitter = null;
        rangeSnapshot = null;
        completedRangeSnapshot = null;
        message("Signal view disabled.");
        return 1;
    }

    private static int info() {
        if (enabled && rangeMode) {
            if (rangeSnapshot == null) {
                message(completedRangeSnapshot == null ? "Waiting for range samples." : "Refreshing range; displaying previous completed scan.");
                return 0;
            }
            int above = 0;
            int below = 0;
            int unknown = 0;
            int pending = 0;
            int refreshing = 0;
            for (byte sample : rangeSnapshot.samples()) {
                if ((sample & FrequencySignalVisualization.SAMPLE_REFRESHING) != 0) refreshing++;
                switch (sample & ~FrequencySignalVisualization.SAMPLE_REFRESHING) {
                    case FrequencySignalVisualization.SAMPLE_ABOVE -> above++;
                    case FrequencySignalVisualization.SAMPLE_BELOW -> below++;
                    case FrequencySignalVisualization.SAMPLE_UNKNOWN -> unknown++;
                    default -> pending++;
                }
            }
            int directions = rangeSnapshot.envelopeDirections();
            message(String.format(Locale.ROOT, "Range scan %s | boundary directions %d/%d | above %d | below %d | unknown %d | pending %d | refreshing %d", rangeSnapshot.finished() ? "complete" : "in progress", directions, FrequencySignalVisualization.RANGE_SEGMENTS, above, below, unknown, pending, refreshing));
            if (directions == 0) message("No positive range boundary measured yet. Check signal amplitude, minimum amplitude and loaded geometry.");
            return 1;
        }
        if (!enabled || snapshot == null || snapshot.error() != FrequencySignalVisualization.OK) {
            message("No signal readings yet. Look at a receiver and use /spectra_signals on.");
            return 0;
        }

        message("Receiver " + snapshot.receiverPos().toShortString() + ", matching signals " + snapshot.matchingSignals() + ", visible transmitters " + snapshot.traces().size() + ".");
        for (Trace trace : snapshot.traces()) {
            message(String.format(Locale.ROOT, "TX %s: %s | %.1f m | %.3f MHz / %.0f Hz band | in-band %.1f%% | received %.5g | SINR %.2f dB | material loss %.2f dB | transmission %.4f%s", trace.transmitter().toShortString(), trace.status(), trace.distanceMeters(), trace.centerFrequencyHz() * 1.0e-6, trace.bandwidthHz(), trace.inBandPowerFraction() * 100.0, trace.amplitude(), trace.sinrDb(), trace.attenuationDb(), trace.transmissionFactor(), trace.complete() ? "" : trace.limited() ? " | detail limit reached" : " | detail unavailable"));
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
        if (trace.pathView() != null) {
            var view = trace.pathView();
            message(String.format(Locale.ROOT, "Current path sample: direct %.5g | combined %.5g | %d reflected arrivals%s", view.directAmplitude(), view.combinedAmplitude(), view.reflections().size(), view.completeWithinSearch() ? "" : " | reflection geometry unavailable"));
            for (var reflected : view.reflections()) {
                message(String.format(Locale.ROOT, "Reflection (%d bounces): amplitude %.5g | %.6f MHz | delay %.5g s | phase %.3f rad", reflected.bounces().size(), reflected.amplitude(), reflected.frequencyHz() * 1.0e-6, reflected.delaySeconds(), reflected.phaseRadians()));
            }
        }
        if (trace.spans().isEmpty()) {
            message("No direct material path details available for this signal.");
            return trace.pathView() == null ? 0 : 1;
        }

        message("Direct material path from " + trace.transmitter().toShortString() + " (first 16 segments, " + trace.materialChanges() + " material changes):");
        List<Span> spans = trace.spans();
        for (int i = 0; i < Math.min(16, spans.size()); i++) {
            Span span = spans.get(i);
            double fromDistance = trace.distanceMeters() * span.start();
            double toDistance = trace.distanceMeters() * span.end();
            double fromAmplitude = sample(trace, span, span.start());
            double toAmplitude = sample(trace, span, span.end());
            message(String.format(Locale.ROOT, "%.2f–%.2f m: %s | %.3f dB/m | strength %.4g -> %.4g", fromDistance, toDistance, span.material().toString(), span.lossDbPerMeter(), fromAmplitude, toAmplitude));
        }

        if (spans.size() > 16) {
            message("Additional segments: " + (spans.size() - 16) + ".");
        }

        if (!trace.complete()) {
            message("Direct material path detail is incomplete.");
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
            completedRangeSnapshot = null;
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
        if (rangeTransmitter == null || !mc.level.getChunkSource().hasChunk(rangeTransmitter.getX() >> 4, rangeTransmitter.getZ() >> 4) || !FrequencyDevTransmitter.isDevTransmitter(mc.level.getBlockEntity(rangeTransmitter)) || !FrequencySignalVisualization.withinViewerRange(mc.level, mc.player.position(), rangeTransmitter)) {
            stop();
            return;
        }

        if (responseAge < 1000) responseAge++;
        if (responseAge > FrequencySignalVisualization.RANGE_REFRESH_TICKS * 4) {
            rangeSnapshot = null;
            completedRangeSnapshot = null;
        }
        if (refreshTicks > 0) {
            refreshTicks--;
            return;
        }

        refreshTicks = FrequencySignalVisualization.RANGE_REFRESH_TICKS - 1;
        PacketDistributor.sendToServer(new FrequencySignalVisualization.RangeQuery(rangeTransmitter, minimumRangeAmplitude));
    }

    public static void receiveRange(RangeReply reply) {
        if (!enabled || !rangeMode || rangeTransmitter == null || !rangeTransmitter.equals(reply.transmitterPos()) || Minecraft.getInstance().level != selectedLevel) {
            return;
        }

        responseAge = 0;
        if (reply.error() == FrequencySignalVisualization.INVALIDATED) {
            if (reply.minimumAmplitude() != minimumRangeAmplitude) return;
            rangeSnapshot = null;
            refreshTicks = 0;
            return;
        }
        if (reply.error() != FrequencySignalVisualization.OK) {
            stop();
            return;
        }

        if (reply.minimumAmplitude() != minimumRangeAmplitude) return;
        rangeSnapshot = reply;
        if (reply.finished()) completedRangeSnapshot = reply;
    }

    public static void receive(Reply reply) {
        if (!enabled || receiver == null || !receiver.equals(reply.receiverPos()) || Minecraft.getInstance().level != selectedLevel) {
            return;
        }

        responseAge = 0;
        if (reply.error() == FrequencySignalVisualization.INVALIDATED) {
            snapshot = null;
            refreshTicks = 0;
            return;
        }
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
            message("Signals: " + reply.traces().size() + " | clear: " + clear + " | interfered: " + interfered + ". Use /spectra_signals info for readings.");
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
            renderReflections(pose, consumer, trace, time);

            if (!trace.complete() || trace.spans().isEmpty()) {
                if (trace.pathView() == null || trace.pathView().directAmplitude() > 0.0) {
                    line(pose, consumer, start, end, color, 0.15f, 0.15f);
                }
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
                    LevelRenderer.renderLineBox(pose, consumer, new AABB(point.x - side, point.y - side, point.z - side, point.x + side, point.y + side, point.z + side), 0.4f, 0.9f, 1.0f, 1.0f);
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
                LevelRenderer.renderLineBox(pose, consumer, new AABB(center.x - size, center.y - size, center.z - size, center.x + size, center.y + size, center.z + size), color[0] * fade, color[1] * fade, color[2] * fade, 1.0f);
            }
        }

        pose.popPose();
        buffers.endBatch(RenderType.lines());
    }

    private static void renderReflections(PoseStack pose, VertexConsumer consumer, Trace trace, float time) {
        var view = trace.pathView();
        if (view == null) return;
        float[] reflectedColor = {0.85f, 0.35f, 1.0f};
        for (var arrival : view.reflections()) {
            Vec3 from = view.transmitter(), to = view.receiver();
            float fade = Math.max(0.25f, brightness(arrival.amplitude(), Math.max(trace.sourceAmplitude(), arrival.amplitude())));
            double total = 0.0;
            Vec3 previous = from;
            for (Vec3 bounce : arrival.bounces()) {
                line(pose, consumer, previous, bounce, reflectedColor, fade, fade);
                double side = 0.11;
                LevelRenderer.renderLineBox(pose, consumer, new AABB(bounce.x - side, bounce.y - side, bounce.z - side, bounce.x + side, bounce.y + side, bounce.z + side), reflectedColor[0], reflectedColor[1], reflectedColor[2], 1.0f);
                total += previous.distanceTo(bounce);
                previous = bounce;
            }
            line(pose, consumer, previous, to, reflectedColor, fade, fade);
            total += previous.distanceTo(to);
            if (total > 0.0) {
                double distance = ((time * 0.55) % 1.0 + 1.0) % 1.0 * total;
                Vec3 point = to;
                previous = from;
                for (int i = 0; i <= arrival.bounces().size(); i++) {
                    Vec3 next = i == arrival.bounces().size() ? to : arrival.bounces().get(i);
                    double length = previous.distanceTo(next);
                    if (length > 0.0 && distance <= length) {
                        point = previous.lerp(next, distance / length);
                        break;
                    }

                    distance -= length;
                    previous = next;
                }
                double size = 0.065;
                LevelRenderer.renderLineBox(pose, consumer, new AABB(point.x - size, point.y - size, point.z - size, point.x + size, point.y + size, point.z + size), reflectedColor[0] * fade, reflectedColor[1] * fade, reflectedColor[2] * fade, 1.0f);
            }
        }
    }

    private static void renderRange(RenderLevelStageEvent event, Minecraft mc) {
        boolean refreshing = rangeSnapshot == null || !rangeSnapshot.finished();
        RangeReply visible = rangeSnapshot == null || refreshing && rangeSnapshot.samples().length == 0 && completedRangeSnapshot != null ? completedRangeSnapshot : rangeSnapshot;
        if (visible == null || rangeTransmitter == null || visible.distances().length != FrequencySignalVisualization.RANGE_SEGMENTS) {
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
        float brightness = refreshing && visible == completedRangeSnapshot ? 0.55f : 1.0f;
        float[] distances = visible.distances();
        int count = distances.length;
        Vec3 center = visible.origin();
        byte[] samples = visible.samples();
        if (samples.length != 0) {
            float[] above = {0.2f, 0.9f, 0.5f};
            float[] below = {1.0f, 0.3f, 0.2f};
            float[] unknown = {0.6f, 0.6f, 0.6f};
            for (int index = 0; index < samples.length; index++) {
                int sample = samples[index] & ~FrequencySignalVisualization.SAMPLE_REFRESHING;
                if (sample == FrequencySignalVisualization.SAMPLE_PENDING) continue;
                float sampleBrightness = (samples[index] & FrequencySignalVisualization.SAMPLE_REFRESHING) != 0 ? 0.55f : brightness;
                double angle = (Math.PI * 2.0 * (index % count)) / count;
                double distance = FrequencySignalVisualization.rangeSampleDistance(index / count);
                Vec3 point = center.add(Math.cos(angle) * distance, 0.0, Math.sin(angle) * distance);
                float[] sampleColor = sample == FrequencySignalVisualization.SAMPLE_ABOVE ? above
                        : sample == FrequencySignalVisualization.SAMPLE_BELOW ? below : unknown;
                double size = sample == FrequencySignalVisualization.SAMPLE_ABOVE ? 0.45 : 0.2;
                line(pose, consumer, point.add(0, -size, 0), point.add(0, size, 0), sampleColor, 0.8f * sampleBrightness, 0.8f * sampleBrightness);
            }
        }

        renderEnvelope(pose, consumer, center, visible, color, refreshing ? 0.55f : brightness);

        pose.popPose();
        buffers.endBatch(RenderType.lines());
    }

    private static void renderEnvelope(PoseStack pose, VertexConsumer consumer, Vec3 center, RangeReply reply, float[] color, float brightness) {
        float[] distances = reply.distances();
        int count = distances.length;
        for (int i = 0; i < count; i++) {
            if (!reply.hasEnvelopePoint(i)) continue;
            double a = Math.PI * 2.0 * i / count;
            Vec3 from = center.add(Math.cos(a) * distances[i], 0.0, Math.sin(a) * distances[i]);
            Vec3 raised = from.add(0.0, 1.25, 0.0);
            line(pose, consumer, from, raised, color, brightness, brightness);
            int next = (i + 1) % count;
            if (!reply.hasEnvelopePoint(next)) continue;
            double b = Math.PI * 2.0 * next / count;
            Vec3 to = center.add(Math.cos(b) * distances[next], 0.0, Math.sin(b) * distances[next]);
            line(pose, consumer, from, to, color, brightness, brightness);
            line(pose, consumer, raised, to.add(0.0, 1.25, 0.0), color, brightness, brightness);
        }
    }

    private record Endpoint(BlockPos block, Vec3 world, Pose3dc pose) {}

    private static Endpoint endpoint(ClientLevel level, BlockPos pos, float partialTick) {
        var sublevel = SableCompanion.INSTANCE.getContaining(level, pos);
        Pose3dc pose = sublevel instanceof ClientSubLevelAccess ship ? ship.renderPose(partialTick) : sublevel == null ? null : sublevel.logicalPose();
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
            LevelRenderer.renderLineBox(stack, consumer, new AABB(world.x - 0.54, world.y - 0.54, world.z - 0.54, world.x + 0.54, world.y + 0.54, world.z + 0.54), color[0], color[1], color[2], 1.0f);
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
        return FrequencySignalStrengthCurve.amplitudeAt(trace.sourceAmplitude(), trace.distanceMeters(), fraction, span.start(), span.startLossDb(), span.lossDbPerMeter(), span.transmission());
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

    private static void line(PoseStack pose, VertexConsumer consumer, Vec3 from, Vec3 to, float[] color, float brightnessFrom, float brightnessTo) {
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