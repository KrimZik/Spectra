package com.krimzik.spectra.compat.create;

import com.krimzik.spectra.api.BlockFrequencyEndpoints;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.CarriageContraption;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import dev.ryanhcode.sable.companion.SableCompanion;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Predicate;

final class CreateCarriageAccess {
    private static final Map<Carriage, TickClaims> TICKS = new WeakHashMap<>();

    private CreateCarriageAccess() {}

    private static final class TickClaims {
        private int tick;
        private final HashSet<BlockPos> positions = new HashSet<>();
    }

    static synchronized boolean claimTick(Carriage carriage, int tick, BlockPos pos) {
        var claims = TICKS.computeIfAbsent(carriage, key -> new TickClaims());
        if (claims.tick != tick) {
            claims.tick = tick;
            claims.positions.clear();
        }
        return claims.positions.add(pos.immutable());
    }

    static boolean authoritative(ServerLevel level, CarriageContraptionEntity entity) {
        if (!(entity.getContraption() instanceof CarriageContraption) || entity.isRemoved() || entity.level() != level) return false;
        var carriage = entity.getCarriage();
        if (carriage == null) return false;
        var dimensional = carriage.getDimensionalIfPresent(level.dimension());
        return dimensional != null && dimensional.entity != null && dimensional.entity.get() == entity;
    }

    static boolean whole(ServerLevel level, CarriageContraptionEntity entity) {
        return authoritative(level, entity) && ((CarriageContraption) entity.getContraption()).notInPortal() && entity.getCarriage().getDimensionalIfPresent(level.dimension()).pivot == null;
    }

    static boolean supported(ServerLevel level, CarriageContraptionEntity entity) {
        return authoritative(level, entity) && !(entity.getVehicle() instanceof AbstractContraptionEntity) && SableCompanion.INSTANCE.getContaining(level, entity.getAnchorVec()) == null && SableCompanion.INSTANCE.getTrackingOrVehicleSubLevel(entity) == null;
    }

    static List<CarriageContraption> otherRepresentations(CarriageContraptionEntity entity) {
        var peers = new ArrayList<CarriageContraption>(1);
        entity.getCarriage().forEachPresentEntity(other -> {
            if (other != entity && other.level() instanceof ServerLevel level && authoritative(level, other)) peers.add((CarriageContraption) other.getContraption());
        });
        return peers;
    }

    static boolean visible(CarriageContraption contraption, List<CarriageContraption> peers, BlockPos pos) {
        if (contraption.isHiddenInPortal(pos)) return false;
        for (var peer : peers) {
            if (!peer.isHiddenInPortal(pos)) return false;
        }
        return true;
    }

    static boolean owns(ServerLevel level, CarriageContraptionEntity entity, BlockPos pos) {
        if (!supported(level, entity)) return false;
        return visible((CarriageContraption) entity.getContraption(), otherRepresentations(entity), pos);
    }

    static void synchronizeJoining(CarriageContraptionEntity owner, Predicate<CarriageContraptionEntity> initialized) {
        var carriage = owner.getCarriage();
        if (carriage == null || owner.getContraption() == null) return;
        var blocks = owner.getContraption().getBlocks();
        carriage.forEachPresentEntity(other -> {
            if (other == owner || !(other.level() instanceof ServerLevel level) || !authoritative(level, other) || !initialized.test(other)) return;
            for (var candidate : other.getContraption().getBlocks().entrySet()) {
                var source = candidate.getValue();
                if (!(source.state().getBlock() instanceof BlockFrequencyEndpoints)) continue;
                var target = blocks.get(candidate.getKey());
                if (target == null || target.state() != source.state() || java.util.Objects.equals(target.nbt(), source.nbt())) continue;
                blocks.put(candidate.getKey(), new StructureBlockInfo(target.pos(), target.state(), source.nbt() == null ? null : source.nbt().copy()));
            }
        });
    }

    static void synchronizeChange(CarriageContraptionEntity owner, BlockPos pos, StructureBlockInfo source, CompoundTag before, CompoundTag saved) {
        var carriage = owner.getCarriage();
        if (carriage == null) return;
        carriage.forEachPresentEntity(other -> {
            if (other == owner || !(other.level() instanceof ServerLevel level) || !authoritative(level, other)) return;
            var blocks = other.getContraption().getBlocks();
            var info = blocks.get(pos);
            if (info == null || info.state() != source.state() || info == source || info.nbt() != null && info.nbt() == source.nbt()) return;
            if (info.nbt() == null) {
                blocks.put(pos, new StructureBlockInfo(info.pos(), info.state(), saved.copy()));
            } else {
                mergeChanges(info.nbt(), before, saved);
            }
        });
    }

    static void mergeChanges(CompoundTag target, CompoundTag before, CompoundTag saved) {
        for (var key : before.getAllKeys()) {
            if (!saved.contains(key)) target.remove(key);
        }
        for (var key : saved.getAllKeys()) {
            var value = saved.get(key);
            if (!java.util.Objects.equals(before.get(key), value)) target.put(key, value.copy());
        }
    }
}
