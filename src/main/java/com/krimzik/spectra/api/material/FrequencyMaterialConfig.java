package com.krimzik.spectra.api.material;

import com.krimzik.spectra.api.FrequencyEnvironmentalNoise;
import com.krimzik.spectra.math.WavePathSolver;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

public final class FrequencyMaterialConfig {
    static final ModConfigSpec SPEC;
    private static final int DEFAULT_REFLECTION_BOUNCES = 1;
    private static final int DEFAULT_DIFFRACTION_EDGES = 2;
    private static final int DEFAULT_PROPAGATION_PATHS = 4;
    private static final boolean DEFAULT_MULTIPATHING = true;
    private static final FrequencyEnvironmentalNoise DEFAULT_ENVIRONMENTAL_NOISE = FrequencyEnvironmentalNoise.NORMAL;
    private static final ModConfigSpec.BooleanValue ENABLED;

    private static final ModConfigSpec.BooleanValue REFLECTION;
    private static final ModConfigSpec.IntValue MAX_REFLECTION_BOUNCES;
    private static final ModConfigSpec.BooleanValue MULTIPATHING;
    private static final ModConfigSpec.BooleanValue REFRACTION;
    private static final ModConfigSpec.BooleanValue DIFFRACTION;
    private static final ModConfigSpec.IntValue MAX_DIFFRACTION_EDGES;
    private static final ModConfigSpec.IntValue MAX_PROPAGATION_PATHS;

    private static volatile boolean reflectionEnabled;
    private static volatile int maxReflectionBounces = DEFAULT_REFLECTION_BOUNCES;
    private static volatile boolean multipathingEnabled = DEFAULT_MULTIPATHING;
    private static volatile boolean refractionEnabled;
    private static volatile boolean diffractionEnabled;
    private static volatile int maxDiffractionEdges = DEFAULT_DIFFRACTION_EDGES;
    private static volatile int maxPropagationPaths = DEFAULT_PROPAGATION_PATHS;

    private static final int LOGICAL_PROCESSORS = Math.max(1, Runtime.getRuntime().availableProcessors());
    private static final int DEFAULT_THREADS = Math.min(6, LOGICAL_PROCESSORS);
    private static final ModConfigSpec.EnumValue<FrequencyEnvironmentalNoise> ENVIRONMENTAL_NOISE;
    private static volatile FrequencyEnvironmentalNoise environmentalNoise = DEFAULT_ENVIRONMENTAL_NOISE;

    private static final ModConfigSpec.IntValue THREADS;
    private static volatile int workerThreads = DEFAULT_THREADS;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.comment("Signal attenuation through materials.").push("materials");
        ENABLED = builder
                .comment("Allow materials to weaken signals passing through them.")
                .define("enabled", true);
        builder.pop();

        builder.comment("Signals bouncing off material surfaces.").push("reflection");
        REFLECTION = builder
                .comment("Allow signals to reflect off material surfaces.")
                .define("reflectionEnabled", true);
        MAX_REFLECTION_BOUNCES = builder
                .comment("Maximum reflections per path.")
                .defineInRange("maxReflectionBounces", DEFAULT_REFLECTION_BOUNCES, 1, WavePathSolver.MAX_REFLECTION_BOUNCES);
        builder.pop();

        builder.comment("Signals traveling along multiple paths.").push("multipathing");
        MULTIPATHING = builder
                .comment("Combine signals arriving along multiple paths.")
                .define("multipathingEnabled", DEFAULT_MULTIPATHING);
        MAX_PROPAGATION_PATHS = builder
                .comment("Maximum paths per received signal.")
                .defineInRange("maxPropagationPaths", DEFAULT_PROPAGATION_PATHS, 2, 8);
        builder.pop();

        builder.comment("Signals bending at material boundaries.").push("refraction");
        REFRACTION = builder
                .comment("Allow signals to bend at material boundaries.")
                .define("refractionEnabled", true);
        builder.pop();

        builder.push("diffraction");
        DIFFRACTION = builder.define("diffractionEnabled", true);
        MAX_DIFFRACTION_EDGES = builder.defineInRange("maxDiffractionEdges", DEFAULT_DIFFRACTION_EDGES, 1, 2);
        builder.pop();

        builder.comment("Noise affecting signal reception.").push("reception");
        ENVIRONMENTAL_NOISE = builder
                .comment("Environmental noise level. Higher noise makes signals harder to receive.")
                .defineEnum("environmentalNoise", DEFAULT_ENVIRONMENTAL_NOISE);
        builder.pop();

        builder.comment("Background processing settings.").push("performance");
        THREADS = builder
                .comment("Maximum background worker threads. 0 disables background processing.")
                .defineInRange("workerThreads", DEFAULT_THREADS, 0, LOGICAL_PROCESSORS);
        builder.pop();

        SPEC = builder.build();
    }

    private FrequencyMaterialConfig() {}

    public static boolean reflectionEnabled() {
        return reflectionEnabled;
    }

    public static boolean refractionEnabled() {
        return refractionEnabled;
    }

    public static boolean diffractionEnabled() {
        return diffractionEnabled && reflectionEnabled && multipathingEnabled;
    }

    public static int maxDiffractionEdges() {
        return maxDiffractionEdges;
    }

    public static FrequencyEnvironmentalNoise environmentalNoise() {
        return environmentalNoise;
    }

    public static int maxReflectionBounces() {
        return maxReflectionBounces;
    }

    public static int maxPropagationPaths() {
        return effectiveMaxPropagationPaths(reflectionEnabled(), maxReflectionBounces, multipathingEnabled, maxPropagationPaths);
    }

    static int effectiveMaxPropagationPaths(boolean reflection, int bounces, boolean multipathing, int maxPaths) {
        return reflection && bounces > 0 && multipathing ? maxPaths : 1;
    }

    public static int workerThreads() {
        return workerThreads;
    }

    public static void register(IEventBus bus, ModContainer container) {
        container.registerConfig(ModConfig.Type.SERVER, SPEC);
        bus.addListener(FrequencyMaterialConfig::onLoading);
        bus.addListener(FrequencyMaterialConfig::onReloading);
        bus.addListener(FrequencyMaterialConfig::onUnloading);
    }

    private static void onLoading(ModConfigEvent.Loading event) {
        apply(event);
    }

    private static void onReloading(ModConfigEvent.Reloading event) {
        apply(event);
    }

    private static void onUnloading(ModConfigEvent.Unloading event) {
        if (event.getConfig().getSpec() == SPEC) {
            FrequencyMaterialAttenuation.setEnabled(false);

            reflectionEnabled = false;
            maxReflectionBounces = DEFAULT_REFLECTION_BOUNCES;
            multipathingEnabled = DEFAULT_MULTIPATHING;
            refractionEnabled = false;
            diffractionEnabled = false;
            maxDiffractionEdges = DEFAULT_DIFFRACTION_EDGES;
            environmentalNoise = DEFAULT_ENVIRONMENTAL_NOISE;
            maxPropagationPaths = DEFAULT_PROPAGATION_PATHS;
            workerThreads = DEFAULT_THREADS;
        }
    }

    private static void apply(ModConfigEvent event) {
        if (event.getConfig().getSpec() == SPEC) {
            FrequencyMaterialAttenuation.setEnabled(ENABLED.get());

            reflectionEnabled = REFLECTION.get();
            maxReflectionBounces = MAX_REFLECTION_BOUNCES.get();
            multipathingEnabled = MULTIPATHING.get();
            refractionEnabled = REFRACTION.get();
            diffractionEnabled = DIFFRACTION.get();
            maxDiffractionEdges = MAX_DIFFRACTION_EDGES.get();
            environmentalNoise = ENVIRONMENTAL_NOISE.get();
            maxPropagationPaths = MAX_PROPAGATION_PATHS.get();
            workerThreads = THREADS.get();
        }
    }
}