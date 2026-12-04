package com.krimzik.spectra.dev;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RangeSampleQueueTest {
    @Test
    void invalidationPreservesUnrelatedCompletedSamples() {
        var queue = new RangeSampleQueue(8);
        for (int i = 0; i < 8; i++) assertTrue(queue.finish(queue.claim()));
        assertTrue(queue.finished());
        assertTrue(queue.invalidate(3));
        assertTrue(queue.invalidate(6));
        assertFalse(queue.invalidate(3));
        assertEquals(6, queue.completed());
        assertEquals(3, queue.claim().index);
        assertEquals(6, queue.claim().index);
        assertNull(queue.claim());
    }

    @Test
    void invalidatedWorkerCannotRestoreStaleResult() {
        var queue = new RangeSampleQueue(3);
        var old = queue.claim();
        assertEquals(0, old.index);
        assertTrue(queue.invalidate(0));
        assertTrue(old.obsolete);
        assertFalse(queue.invalidate(0));
        assertEquals(1, queue.inFlight());
        assertFalse(queue.finish(old));
        assertEquals(0, queue.completed());
        assertTrue(queue.finish(queue.claim()));
        assertTrue(queue.finish(queue.claim()));
        var replacement = queue.claim();
        assertEquals(0, replacement.index);
        assertFalse(queue.finish(old));
        assertTrue(queue.finish(replacement));
        assertTrue(queue.finished());
    }

    @Test
    void rejectedSubmissionRetriesWithoutLosingProgress() {
        var queue = new RangeSampleQueue(4);
        assertTrue(queue.finish(queue.claim()));
        var rejected = queue.claim();
        queue.retry(rejected);
        assertEquals(1, queue.completed());
        assertEquals(0, queue.inFlight());
        assertEquals(2, queue.claim().index);
        assertEquals(3, queue.claim().index);
        var retry = queue.claim();
        assertEquals(1, retry.index);
        assertTrue(queue.finish(retry));
        assertFalse(queue.finish(rejected));
    }

    @Test
    void repeatedChangesDoNotStarveUnrelatedSamples() {
        var queue = new RangeSampleQueue(16);
        for (int i = 0; i < 16; i++) {
            var ticket = queue.claim();
            assertEquals(i, ticket.index);
            queue.invalidate(0);
            assertEquals(i != 0, queue.finish(ticket));
        }
        assertEquals(15, queue.completed());
        assertEquals(0, queue.claim().index);
    }

    @Test
    void retirementMarksOutstandingWorkObsolete() {
        var queue = new RangeSampleQueue(4);
        var first = queue.claim();
        var second = queue.claim();
        queue.retire();
        assertTrue(first.obsolete);
        assertTrue(second.obsolete);
        assertFalse(queue.finish(first));
        assertFalse(queue.finish(second));
        assertEquals(0, queue.completed());
    }

    @Test
    void continuousMotionAllowsEverySampleToFinishAndRefresh() {
        int count = 1584;
        int workers = 12;
        var queue = new RangeSampleQueue(count);
        var sampled = new java.util.BitSet(count);
        for (int tick = 0; tick < count / workers * 2; tick++) {
            var tickets = new RangeSampleQueue.Ticket[workers];
            for (int i = 0; i < workers; i++) {
                tickets[i] = queue.claim();
                assertNotNull(tickets[i]);
                assertEquals((tick * workers + i) % count, tickets[i].index);
            }
            for (int index = 0; index < count; index++) queue.refresh(index);
            for (var ticket : tickets) {
                assertFalse(ticket.obsolete);
                assertTrue(queue.finish(ticket));
                sampled.set(ticket.index);
                assertTrue(queue.refreshing(ticket.index));
            }
            assertEquals(Math.min(count, (tick + 1) * workers), sampled.cardinality());
            assertEquals(0, queue.completed());
            assertEquals(0, queue.inFlight());
        }
        assertEquals(count, sampled.cardinality());
        int remaining = 0;
        while (!queue.finished()) {
            var ticket = queue.claim();
            assertTrue(queue.finish(ticket));
            assertFalse(queue.refreshing(ticket.index));
            remaining++;
        }
        assertEquals(count, remaining);
        assertEquals(count, queue.completed());
    }

    @Test
    void strictInvalidationSupersedesMotionRefresh() {
        var queue = new RangeSampleQueue(1);
        var ticket = queue.claim();
        assertTrue(queue.refresh(0));
        assertFalse(queue.refresh(0));
        assertFalse(ticket.obsolete);
        assertTrue(queue.invalidate(0));
        assertTrue(ticket.obsolete);
        assertFalse(queue.refresh(0));
        assertFalse(queue.finish(ticket));
        var replacement = queue.claim();
        assertFalse(queue.finish(ticket));
        assertTrue(queue.finish(replacement));
        assertTrue(queue.finished());
    }

    @Test
    void motionRefreshDoesNotInvalidatePendingOrUnrelatedSamples() {
        var queue = new RangeSampleQueue(3);
        assertFalse(queue.refresh(0));
        for (int i = 0; i < 3; i++) assertTrue(queue.finish(queue.claim()));
        assertTrue(queue.refresh(1));
        assertFalse(queue.refresh(1));
        assertTrue(queue.refreshing(1));
        assertFalse(queue.refreshing(0));
        assertFalse(queue.refreshing(2));
        assertEquals(2, queue.completed());
        var ticket = queue.claim();
        assertEquals(1, ticket.index);
        assertTrue(queue.refreshing(1));
        assertTrue(queue.finish(ticket));
        assertFalse(queue.refreshing(1));
        assertTrue(queue.finished());
    }

    @Test
    void retirementAndRejectedSubmissionsStillRejectMotionTickets() {
        var queue = new RangeSampleQueue(2);
        var rejected = queue.claim();
        assertTrue(queue.refresh(rejected.index));
        queue.retry(rejected);
        assertEquals(0, queue.inFlight());
        assertFalse(queue.finish(rejected));
        var first = queue.claim();
        var second = queue.claim();
        queue.refresh(first.index);
        queue.retire();
        assertTrue(first.obsolete);
        assertTrue(second.obsolete);
        assertFalse(queue.finish(first));
        assertFalse(queue.finish(second));
    }

    @Test
    void conservativeCoverageContainsEveryPaddedEndpointBox() {
        double padding = 32.0;
        assertTrue(RangeSampleQueue.intersects(0.5, 64.5, 0.5, 128.5, 64.5, 0.5, padding, 96, 0, -16, 112, 256, 0));
        assertFalse(RangeSampleQueue.intersects(0.5, 64.5, 0.5, -128.5, 64.5, 0.5, padding, 96, 0, -16, 112, 256, 0));
        assertTrue(RangeSampleQueue.intersects(0.5, 64.5, 0.5, 128.5, 64.5, 0.5, padding, 140, 64, 16, 141, 65, 17));
        assertFalse(RangeSampleQueue.intersects(0.5, 64.5, 0.5, 128.5, 64.5, 0.5, padding, 140, 100, 16, 141, 101, 17));
    }
}