package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.material.FrequencyMaterialData;
import com.krimzik.spectra.api.motion.FrequencyMotion;
import com.krimzik.spectra.api.registration.FrequencyRegistration;
import com.krimzik.spectra.compat.create.CreateStructureLifecycle;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;

public final class FrequencyApi {
    private static final int RECEIVER_SPATIAL_REFRESH_BUDGET = 128;
    private static final Map<ServerLevel, FrequencyEngine> ENGINES = new IdentityHashMap<>();
    private static final Map<MinecraftServer, FrequencyBridgeRegistry> BRIDGES = new IdentityHashMap<>();
    private static final Map<MinecraftServer, FrequencyWorkerPool> WORKER_POOLS = new IdentityHashMap<>();

    private FrequencyApi() {}

    public static void init() {
        NeoForge.EVENT_BUS.addListener((AddReloadListenerEvent event) -> event.addListener(new FrequencyMaterialData()));
        NeoForge.EVENT_BUS.addListener(FrequencyApi::onChunkUnload);
        NeoForge.EVENT_BUS.addListener(FrequencyApi::onLevelUnload);
        NeoForge.EVENT_BUS.addListener(FrequencyApi::onServerStarted);
        NeoForge.EVENT_BUS.addListener(FrequencyApi::onServerStopped);
        NeoForge.EVENT_BUS.addListener(FrequencyApi::onEntityTeleport);
        NeoForge.EVENT_BUS.addListener(FrequencyApi::onEntityLeaveLevel);
        NeoForge.EVENT_BUS.addListener(FrequencyApi::onEntityTickPost);
        NeoForge.EVENT_BUS.addListener(FrequencyApi::onLevelTickPost);
        if (ModList.get().isLoaded("create")) CreateStructureLifecycle.install();
    }

    public static FrequencyRegistration registerBlockEndpoints(BlockEntity owner) {
        Objects.requireNonNull(owner);
        if (!(owner.getBlockState().getBlock() instanceof BlockFrequencyEndpoints block)) throw new IllegalArgumentException("Block does not expose frequency endpoints");
        var endpoints = Objects.requireNonNull(block.frequencyEndpoints(owner));
        var tick = block.frequencyTick(owner);
        var registration = registerBlockRoles(owner, endpoints);
        if (tick == null || (endpoints.emitter() == null && endpoints.receiver() == null)) return registration;
        try {
            return BlockFrequencyRuntime.attach((ServerLevel) owner.getLevel(), owner, get((ServerLevel) owner.getLevel()), endpoints, tick, registration);
        } catch (RuntimeException exception) {
            registration.close();
            throw exception;
        }
    }

    public static FrequencyRegistration registerBlockRuntime(ServerLevel level, BooleanSupplier task) {
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Frequency runtime must be accessed from the server thread");
        return BlockFrequencyRuntime.attach(level, Objects.requireNonNull(task));
    }

    public static boolean tickBlockEndpoints(FrequencyEngine engine, BlockFrequencyEndpoints.Endpoints endpoints, BlockFrequencyEndpoints.Tick tick) {
        if (!engine.blockEndpointsRegistered(endpoints) || !tick.tick(engine, endpoints)) return false;
        if (engine.blockEndpointsRegistered(endpoints)) engine.refreshBlockEndpointTuning(endpoints);
        return true;
    }

    private static FrequencyRegistration registerBlockRoles(BlockEntity owner, BlockFrequencyEndpoints.Endpoints endpoints) {
        if (endpoints.emitter() == null) return endpoints.receiver() == null ? () -> {} : registerBlockReceiver(owner, endpoints.receiver());
        FrequencyRegistration emitter = registerBlockEmitter(owner, endpoints.emitter());
        if (endpoints.receiver() == null) return emitter;
        FrequencyRegistration receiver;
        try {
            receiver = registerBlockReceiver(owner, endpoints.receiver());
        } catch (RuntimeException exception) {
            emitter.close();
            throw exception;
        }

        return new FrequencyRegistration() {
            private boolean closed;

            @Override
            public void close() {
                if (closed) return;
                closed = true;
                try {
                    receiver.close();
                } finally {
                    emitter.close();
                }
            }
        };
    }

    public static FrequencyRegistration registerBlockEmitter(BlockEntity owner, FrequencyEmitter emitter) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(emitter);

        if (!(owner.getLevel() instanceof ServerLevel level)) {
            throw new IllegalArgumentException("Emitter owner must belong to a server level");
        }

        if (owner.isRemoved()) {
            throw new IllegalStateException("Cannot register a removed block entity");
        }

        FrequencyEngine engine = get(level);
        if (ModList.get().isLoaded("sable")) {
            FrequencyRegistration registration = SableEmitterLifecycle.registerIfShip(level, owner.getBlockPos(), emitter, engine);

            if (registration != null) {
                return registration;
            }
        }

        return engine.registerChunkBound(owner.getBlockPos(), emitter);
    }

    public static FrequencyRegistration registerEntityEmitter(Entity owner, FrequencyEmitter emitter) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(emitter);

        if (!(owner.level() instanceof ServerLevel level)) throw new IllegalArgumentException("Emitter owner must belong to a server level");
        return get(level).registerEntityBound(owner, emitter);
    }

    public static FrequencyRegistration registerEntityReceiver(Entity owner, FrequencyReceiver receiver) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(receiver);

        if (!(owner.level() instanceof ServerLevel level)) {
            throw new IllegalArgumentException("Receiver owner must belong to a server level");
        }

        return get(level).registerReceiverEntityBound(owner, receiver);
    }

    public static FrequencyRegistration registerBlockReceiver(BlockEntity owner, FrequencyReceiver receiver) {
        Objects.requireNonNull(owner);
        Objects.requireNonNull(receiver);

        if (!(owner.getLevel() instanceof ServerLevel level)) {
            throw new IllegalArgumentException("Receiver owner must belong to a server level");
        }

        if (owner.isRemoved()) {
            throw new IllegalStateException("Cannot register a removed block entity");
        }

        FrequencyEngine engine = get(level);
        if (ModList.get().isLoaded("sable")) {
            FrequencyRegistration shipRegistration = SableEmitterLifecycle.registerReceiverIfShip(level, owner.getBlockPos(), receiver, engine);
            if (shipRegistration != null) {
                return shipRegistration;
            }
        }

        return engine.registerReceiverChunkBound(owner.getBlockPos(), receiver);
    }

    public static FrequencyEngine get(ServerLevel level) {
        Objects.requireNonNull(level);
        if (!level.getServer().isSameThread()) throw new IllegalStateException("Frequency engine must be accessed from the server thread");
        return ENGINES.computeIfAbsent(level, FrequencyEngine::new);
    }

    public static FrequencyBridgeRegistry bridges(MinecraftServer server) {
        Objects.requireNonNull(server);

        if (!server.isSameThread()) {
            throw new IllegalStateException("Bridge registry must be accessed from the server thread");
        }

        return BRIDGES.computeIfAbsent(server, FrequencyBridgeRegistry::new);
    }

    static FrequencyWorkerPool workers(MinecraftServer server) {
        Objects.requireNonNull(server);

        if (!server.isSameThread()) {
            throw new IllegalStateException("Spectra worker pool must be accessed from the server thread");
        }

        return WORKER_POOLS.computeIfAbsent(server, FrequencyWorkerPool::new);
    }

    private static void onChunkUnload(ChunkEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        long chunkKey = event.getChunk().getPos().toLong();

        Runnable cleanup = () -> {
            FrequencyEngine engine = ENGINES.get(level);

            if (engine != null) {
                engine.onChunkUnload(chunkKey);
            }
        };

        if (level.getServer().isSameThread()) {
            cleanup.run();
        } else {
            level.getServer().execute(cleanup);
        }
    }

    static void onLevelTickPost(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        FrequencyEngine engine = ENGINES.get(level);
        if (engine == null) {
            return;
        }

        BlockFrequencyRuntime.tick(level);

        if (engine.pendingReceiverWorldPositionRefreshCount() != 0) {
            engine.processDirtyReceiverWorldPositionsForTick(RECEIVER_SPATIAL_REFRESH_BUDGET);
        }

        engine.processCompletedReceptionBatches();
    }

    static void onLevelUnload(LevelEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        BlockFrequencyRuntime.close(level);
        FrequencyEngine engine = ENGINES.remove(level);
        if (engine != null) engine.shutdown();
    }

    private static void onServerStarted(ServerStartedEvent event) {
        workers(event.getServer()).start();
    }

    private static void onServerStopped(ServerStoppedEvent event) {
        MinecraftServer server = event.getServer();

        FrequencyBridgeRegistry registry = BRIDGES.remove(server);
        if (registry != null) {
            registry.shutdown();
        }

        var iterator = ENGINES.entrySet().iterator();

        while (iterator.hasNext()) {
            var entry = iterator.next();

            if (entry.getKey().getServer() == server) {
                BlockFrequencyRuntime.close(entry.getKey());
                entry.getValue().shutdown();
                iterator.remove();
            }
        }

        FrequencyWorkerPool workerPool = WORKER_POOLS.remove(server);
        if (workerPool != null) {
            workerPool.shutdown();
        }
    }

    private static void onEntityTeleport(EntityTeleportEvent event) {
        Entity entity = event.getEntity();
        if (!event.isCanceled() && entity.level() instanceof ServerLevel) {
            FrequencyMotion.markTeleported(entity);

            FrequencyEngine engine = ENGINES.get((ServerLevel) entity.level());
            if (engine != null) {
                engine.onEntityPositionChanged(entity);
            }
        }
    }

    private static void onEntityTickPost(EntityTickEvent.Post event) {
        Entity entity = event.getEntity();
        if (!(entity.level() instanceof ServerLevel level)) {
            return;
        }

        FrequencyEngine engine = ENGINES.get(level);
        if (engine != null) {
            engine.onTrackedEntityTick(entity);
        }
    }

    private static void onEntityLeaveLevel(EntityLeaveLevelEvent event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }

        Entity entity = event.getEntity();
        Runnable cleanup = () -> {
            FrequencyEngine engine = ENGINES.get(level);

            if (engine != null) {
                engine.onEntityLeave(entity);
            }

            FrequencyMotion.forgetEntity(entity);
        };

        if (level.getServer().isSameThread()) {
            cleanup.run();
        } else {
            level.getServer().execute(cleanup);
        }
    }
}