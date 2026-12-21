package com.krimzik.spectra.api;

import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelObserver;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FrequencySableObserverLifecycleTest extends FrequencyEngineFixture {
    @Test
    void installsOnceAndClosesActiveOwnershipOnRemoval() {
        var container = mock(ServerSubLevelContainer.class);
        var ship = mock(ServerSubLevel.class);
        UUID id = UUID.randomUUID();
        when(ship.getUniqueId()).thenReturn(id);
        try (var sable = mockStatic(SubLevelContainer.class)) {
            sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(container);
            SableEmitterLifecycle.ensureInstalled(level, engine);
            SableEmitterLifecycle.ensureInstalled(level, engine);
            var captor = ArgumentCaptor.forClass(SubLevelObserver.class);
            verify(container, times(1)).addObserver(captor.capture());
            engine.registerSublevelBound(id, new TestEmitter(440.0));
            engine.registerReceiverSublevelBound(id, new TestReceiver(440.0, 0.0));
            captor.getValue().onSubLevelRemoved(ship, null);
            assertEquals(0, countMatches(engine, 440.0, 0.0));
            assertEquals(0, engine.receiverCount());
        } finally {
            engine.shutdown();
        }
    }

    @Test
    void queuedAndLateCallbacksDoNotAffectReplacementEngine() {
        var container = mock(ServerSubLevelContainer.class);
        var ship = mock(ServerSubLevel.class);
        UUID id = UUID.randomUUID();
        when(ship.getUniqueId()).thenReturn(id);
        var queued = new ArrayList<Runnable>();
        doAnswer(invocation -> {
            queued.add(invocation.getArgument(0));
            return null;
        }).when(server).execute(any(Runnable.class));
        try (var sable = mockStatic(SubLevelContainer.class)) {
            sable.when(() -> SubLevelContainer.getContainer(level)).thenReturn(container);
            SableEmitterLifecycle.ensureInstalled(level, engine);
            var captor = ArgumentCaptor.forClass(SubLevelObserver.class);
            verify(container).addObserver(captor.capture());
            var original = captor.getValue();
            engine.registerSublevelBound(id, new TestEmitter(440.0));
            when(server.isSameThread()).thenReturn(false);
            original.tick(container);
            original.onSubLevelRemoved(ship, null);
            assertEquals(2, queued.size());
            when(server.isSameThread()).thenReturn(true);
            engine.shutdown();
            engine.shutdown();
            assertNull(engine.sableObserverCleanup);
            assertThrows(IllegalStateException.class, () -> SableEmitterLifecycle.ensureInstalled(level, engine));
            var replacement = new FrequencyEngine(level);
            try {
                SableEmitterLifecycle.ensureInstalled(level, replacement);
                var next = ArgumentCaptor.forClass(SubLevelObserver.class);
                verify(container, times(2)).addObserver(next.capture());
                var current = next.getAllValues().get(1);
                assertNotSame(original, current);
                replacement.registerSublevelBound(id, new TestEmitter(440.0));
                queued.forEach(Runnable::run);
                assertEquals(1, countMatches(replacement, 440.0, 0.0));
                clearInvocations(container, ship, server);
                original.tick(container);
                original.onSubLevelRemoved(ship, null);
                verifyNoInteractions(container, ship, server);
                assertEquals(1, countMatches(replacement, 440.0, 0.0));
                current.onSubLevelRemoved(ship, null);
                assertEquals(0, countMatches(replacement, 440.0, 0.0));
            } finally {
                replacement.shutdown();
            }
        } finally {
            when(server.isSameThread()).thenReturn(true);
            engine.shutdown();
        }
    }
}
