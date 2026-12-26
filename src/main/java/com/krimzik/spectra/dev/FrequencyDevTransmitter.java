package com.krimzik.spectra.dev;

import com.krimzik.spectra.spectra;
import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.FrequencyEngine;
import com.krimzik.spectra.api.FrequencySignal;
import com.krimzik.spectra.api.BlockFrequencyEndpoints;
import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.registration.FrequencyRegistration;
import com.mojang.serialization.MapCodec;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.registries.DeferredRegister;
import java.util.function.Supplier;
import java.util.UUID;

public final class FrequencyDevTransmitter {
    private static final double CENTER = 915_000_127.0;
    private static final FrequencySignal[] PROFILES = {
            new FrequencySignal(CENTER, 1.0, 0.0, 299_792_458.0),
            new FrequencySignal(CENTER + 15_000.0, 1.0, 0.0, 299_792_458.0, 20_000.0),
            new FrequencySignal(CENTER, 5.0, 0.0, 299_792_458.0, 100_000.0),
            new FrequencySignal(CENTER, 1.0, 0.0, 299_792_458.0, 20_000.0)
    };
    private static final String[] PROFILE_NAMES = {"Pure carrier", "Nearby channel", "Broadband high-power", "Same channel"};
    private static final DeferredRegister<net.minecraft.world.level.block.Block> BLOCKS = DeferredRegister.create(Registries.BLOCK, spectra.MODID);
    private static final Supplier<TestBlock> BLOCK = BLOCKS.register("dev_transmitter", () -> new TestBlock(BlockBehaviour.Properties.of().strength(1.0F)));
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(spectra.MODID);
    private static final Supplier<BlockItem> ITEM = ITEMS.register("dev_transmitter", () -> new BlockItem(BLOCK.get(), new Item.Properties()));
    private static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES = DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, spectra.MODID);
    private static final Supplier<BlockEntityType<TestBlockEntity>> TYPE = BLOCK_ENTITIES.register("dev_transmitter", () -> BlockEntityType.Builder.of(TestBlockEntity::new, BLOCK.get()).build(null));

    private static int loads;
    private static int removals;
    private static int chunkUnloads;
    private static int registrations;
    private static int ownerCloses;

    private FrequencyDevTransmitter() {}

    static double testFrequencyHz() {
        return CENTER;
    }

    static boolean isDevEmitter(FrequencyEmitter emitter) {
        return visualId(emitter) != null;
    }

    static UUID visualId(com.krimzik.spectra.api.TRx.FrequencyEndpoint endpoint) {
        return endpoint.sourceEndpoint() instanceof ProbeEmitter probe ? probe.owner.visualId : null;
    }

    static FrequencyEmitter emitterAt(ServerLevel level, BlockPos pos) {
        if (!level.getChunkSource().hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return null;
        return level.getBlockEntity(pos) instanceof TestBlockEntity owner && owner.registration != null && !owner.isRemoved() ? owner.emitter : null;
    }

    public static boolean isDevTransmitter(BlockEntity candidate) {
        return candidate instanceof TestBlockEntity;
    }

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        NeoForge.EVENT_BUS.addListener(FrequencyDevTransmitter::onCommands);
    }

    private static final class TestBlock extends BaseEntityBlock implements BlockFrequencyEndpoints {
        public static final MapCodec<TestBlock> CODEC = simpleCodec(TestBlock::new);

        private TestBlock(BlockBehaviour.Properties properties) {
            super(properties);
        }

        @Override
        protected MapCodec<? extends BaseEntityBlock> codec() {
            return CODEC;
        }

        @Override
        public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            return new TestBlockEntity(pos, state);
        }

        @Override
        public Endpoints frequencyEndpoints(BlockEntity owner) {
            return new Endpoints(((TestBlockEntity) owner).emitter, null);
        }

        @Override
        protected RenderShape getRenderShape(BlockState state) {
            return RenderShape.MODEL;
        }

        @Override
        protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
            if (level instanceof ServerLevel server && player instanceof ServerPlayer serverPlayer && level.getBlockEntity(pos) instanceof TestBlockEntity transmitter) {
                transmitter.nextProfile(server);
                FrequencySignal signal = transmitter.emitter.signal();
                serverPlayer.sendSystemMessage(Component.literal("[Spectra TX] " + PROFILE_NAMES[transmitter.mode] + " center=" + signal.frequencyHz() + " Hz bandwidth=" + signal.bandwidthHz() + " Hz"));
            }
            return InteractionResult.SUCCESS;
        }
    }

    private static final class TestBlockEntity extends BlockEntity {
        private final FrequencyEmitter emitter = new ProbeEmitter(this);
        private UUID visualId = UUID.randomUUID();
        private FrequencyRegistration registration;
        private int mode;

        private TestBlockEntity(BlockPos pos, BlockState state) {
            super(TYPE.get(), pos, state);
        }

        @Override
        protected void saveAdditional(CompoundTag tag, HolderLookup.Provider provider) {
            super.saveAdditional(tag, provider);
            tag.putInt("SpectrumMode", mode);
            tag.putUUID(FrequencyDevIdentity.TAG, visualId);
        }

        @Override
        protected void loadAdditional(CompoundTag tag, HolderLookup.Provider provider) {
            super.loadAdditional(tag, provider);
            mode = Math.floorMod(tag.getInt("SpectrumMode"), PROFILES.length);
            if (tag.hasUUID(FrequencyDevIdentity.TAG)) visualId = tag.getUUID(FrequencyDevIdentity.TAG);
        }

        @Override
        public void onLoad() {
            super.onLoad();
            if (level instanceof ServerLevel) {
                loads++;
                closeRegistration();
                registration = FrequencyApi.registerBlockEndpoints(this);
                registrations++;
            }
        }

        @Override
        public void onChunkUnloaded() {
            if (level instanceof ServerLevel) chunkUnloads++;
            closeRegistration();
        }

        @Override
        public void setRemoved() {
            if (level instanceof ServerLevel) removals++;
            closeRegistration();
            super.setRemoved();
        }

        private void nextProfile(ServerLevel level) {
            mode = (mode + 1) % PROFILES.length;
            if (registration != null) FrequencyApi.get(level).updateEmitter(emitter);
            setChanged();
        }

        private void closeRegistration() {
            if (registration != null) {
                registration.close();
                registration = null;
                ownerCloses++;
            }
        }
    }

    private static final class ProbeEmitter implements FrequencyEmitter {
        private final TestBlockEntity owner;

        private ProbeEmitter(TestBlockEntity owner) {
            this.owner = owner;
        }

        @Override
        public Vec3 position() {
            return Vec3.atCenterOf(owner.getBlockPos());
        }

        @Override
        public FrequencySignal signal() {
            return PROFILES[owner.mode];
        }
    }

    private static void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("freqtest")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("block")
                        .then(Commands.literal("status")
                                .executes(ctx -> status(ctx.getSource().getPlayerOrException())))));
    }

    private static int status(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        FrequencyEngine engine = FrequencyApi.get(level);
        int[] indexed = {0};
        int[] stale = {0};

        engine.forEachMatching(new FrequencyReceiver() {
            @Override
            public Vec3 position() { return Vec3.ZERO; }
            @Override
            public double tunedFrequencyHz() { return CENTER; }
            @Override
            public double toleranceHz() { return 0.0; }
        }, (emitter, signal) -> {
            if (emitter.sourceEndpoint() instanceof ProbeEmitter probe) {
                indexed[0]++;
                if (probe.owner.isRemoved()) stale[0]++;
            }
        });

        player.sendSystemMessage(Component.literal("[FreqTestBlock] indexed=" + indexed[0] + " stale=" + stale[0] + " engineTotal=" + engine.emitterCount()));
        player.sendSystemMessage(Component.literal("[FreqTestBlock] loads=" + loads + " registrations=" + registrations + " ownerCloses=" + ownerCloses + " removals=" + removals + " chunkUnloads=" + chunkUnloads));
        return stale[0] == 0 && indexed[0] <= 1 ? 1 : 0;
    }
}