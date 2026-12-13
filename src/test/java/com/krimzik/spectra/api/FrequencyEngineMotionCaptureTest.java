package com.krimzik.spectra.api;

import com.krimzik.spectra.api.TRx.FrequencyEmitter;
import com.krimzik.spectra.api.TRx.FrequencyReceiver;
import com.krimzik.spectra.api.motion.FrequencyMotionSnapshot;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrequencyEngineMotionCaptureTest extends FrequencyEngineFixture {
    private static final class Emitter implements FrequencyEmitter {
        Vec3 position;
        FrequencySignal signal;
        final boolean fixed;
        boolean enabled = true;

        Emitter(Vec3 position, FrequencySignal signal, boolean fixed) {
            this.position = position;
            this.signal = signal;
            this.fixed = fixed;
        }

        @Override public Vec3 position() { return position; }
        @Override public FrequencySignal signal() { return signal; }
        @Override public boolean hasFixedWorldPosition() { return fixed; }
        @Override public boolean isEmitting() { return enabled; }
    }

    @AfterEach
    void cleanup() {
        engine.shutdown();
    }

    private static Class<?> nested(String name) throws Exception {
        return Class.forName(FrequencyEngine.class.getName() + "$" + name);
    }

    private static Method method(Class<?> type, String name, Class<?>... parameters) throws Exception {
        var method = type.getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private static Object plan(Constructor<?> constructor, Vec3 position) throws Exception {
        return constructor.newInstance(new FrequencyMotionSnapshot(position.x, position.y, position.z, 0.0, 0.0, 0.0), true, true, true, true, 1L);
    }

    private List<?> capture(Method method, Vec3 position, double range, Object plan) throws Exception {
        return (List<?>) method.invoke(engine, null, position, range, 100000.0, 12000.0, 2000.0, plan);
    }

    @Test
    void mixedMotionFramePreservesCandidatesAndDoesNotSurvivePopulationChange() throws Exception {
        try (var space = mockWorldSpace(level)) {
            Emitter live = null;
            for (int i = 0; i < 96; i++) {
                var position = new Vec3(i % 12 * 0.07, i / 12 * 0.07, 0.0);
                var emitter = new Emitter(position, new FrequencySignal(100000.0, 1.0, 0.0, 343.0, i % 3 == 0 ? 2000.0 : 0.0), i % 2 == 0);
                engine.registerChunkBound(BlockPos.containing(position), emitter);
                if (!emitter.fixed) live = emitter;
            }

            var planType = nested("MotionPlan");
            var planConstructor = planType.getDeclaredConstructor(FrequencyMotionSnapshot.class, boolean.class, boolean.class, boolean.class, boolean.class, long.class);
            planConstructor.setAccessible(true);
            var frameType = nested("EmitterCaptureFrame");
            var frameConstructor = frameType.getDeclaredConstructor(FrequencyEngine.class);
            frameConstructor.setAccessible(true);
            var dense = method(frameType, "denseMotionCandidates", Vec3.class, double.class, planType);
            var retain = method(frameType, "retainMotionCandidates", Vec3.class, double.class, planType, List.class);
            var normal = method(FrequencyEngine.class, "motionCandidates", FrequencyReceiver.class, Vec3.class, double.class, double.class, double.class, double.class, planType);
            Vec3 first = Vec3.ZERO, second = new Vec3(0.4, 0.3, 0.2);
            Object firstPlan = plan(planConstructor, first), secondPlan = plan(planConstructor, second);
            Object frame = frameConstructor.newInstance(engine);
            assertNull(dense.invoke(frame, first, 256.0, firstPlan));
            List<?> original = capture(normal, first, 256.0, firstPlan);
            assertEquals(96, original.size());
            retain.invoke(frame, first, 256.0, firstPlan, original);
            assertEquals(capture(normal, second, 256.0, secondPlan), dense.invoke(frame, second, 256.0, secondPlan));
            assertNull(dense.invoke(frame, second, 0.01, secondPlan));

            live.position = new Vec3(2.0, 3.0, 4.0);
            live.signal = new FrequencySignal(100000.0, 2.0, 0.1, 343.0, 3000.0);
            Object next = frameConstructor.newInstance(engine);
            List<?> current = capture(normal, first, 256.0, firstPlan);
            retain.invoke(next, first, 256.0, firstPlan, current);
            assertNotEquals(original, current);
            assertEquals(capture(normal, second, 256.0, secondPlan), dense.invoke(next, second, 256.0, secondPlan));
            engine.register(new Emitter(Vec3.ZERO, live.signal, false));
            assertNull(dense.invoke(next, second, 256.0, secondPlan));
        }
    }
}
