package com.krimzik.spectra.dev;

import java.util.BitSet;

final class RangeSampleQueue {
    static final class Ticket {
        final int index;
        volatile boolean obsolete;
        boolean refreshAfterFinish;

        Ticket(int index) { this.index = index; }
    }

    private final BitSet pending;
    private final Ticket[] active;
    private int cursor;
    private int inFlight;

    RangeSampleQueue(int size) {
        pending = new BitSet(size);
        pending.set(0, size);
        active = new Ticket[size];
    }

    Ticket claim() {
        int index = pending.nextSetBit(cursor);
        if (index < 0) index = pending.nextSetBit(0);
        if (index < 0) return null;
        pending.clear(index);
        cursor = (index + 1) % active.length;
        var ticket = new Ticket(index);
        active[index] = ticket;
        inFlight++;
        return ticket;
    }

    boolean finish(Ticket ticket) {
        if (active[ticket.index] != ticket) return false;
        active[ticket.index] = null;
        inFlight--;
        if (ticket.obsolete) {
            pending.set(ticket.index);
            return false;
        }
        if (ticket.refreshAfterFinish) pending.set(ticket.index);
        return true;
    }

    void retry(Ticket ticket) {
        if (active[ticket.index] != ticket) return;
        ticket.obsolete = true;
        finish(ticket);
    }

    boolean invalidate(int index) {
        Ticket ticket = active[index];
        if (ticket != null) {
            if (ticket.obsolete) return false;
            ticket.obsolete = true;
            return true;
        }
        if (pending.get(index)) return false;
        pending.set(index);
        return true;
    }

    boolean refresh(int index) {
        Ticket ticket = active[index];
        if (ticket != null) {
            if (ticket.obsolete || ticket.refreshAfterFinish) return false;
            ticket.refreshAfterFinish = true;
            return true;
        }
        if (pending.get(index)) return false;
        pending.set(index);
        return true;
    }

    boolean refreshing(int index) {
        return pending.get(index) || active[index] != null;
    }

    void retire() {
        for (Ticket ticket : active) if (ticket != null) ticket.obsolete = true;
    }

    int inFlight() { return inFlight; }
    int completed() { return active.length - pending.cardinality() - inFlight; }
    boolean finished() { return pending.isEmpty() && inFlight == 0; }

    static boolean intersects(double ox, double oy, double oz, double tx, double ty, double tz, double padding, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return !(maxX < Math.min(ox, tx) - padding || minX > Math.max(ox, tx) + padding || maxY < Math.min(oy, ty) - padding || minY > Math.max(oy, ty) + padding || maxZ < Math.min(oz, tz) - padding || minZ > Math.max(oz, tz) + padding);
    }
}