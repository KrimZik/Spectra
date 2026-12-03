package com.krimzik.spectra.api.material;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.neoforge.common.ModConfigSpec;

public final class FrequencyMaterialConfig {
    public static final ModConfigSpec SPEC;
    private static final ModConfigSpec.BooleanValue ENABLED;
    private static final ModConfigSpec.DoubleValue AIR_LOSS;
    private static final ModConfigSpec.DoubleValue WATER_LOSS;

    private static final ModConfigSpec.BooleanValue REFLECTION;
    private static final ModConfigSpec.IntValue MAX_REFLECTION_BOUNCES;
    private static final ModConfigSpec.BooleanValue MULTIPATHING;
    private static final ModConfigSpec.BooleanValue REFRACTION;
    private static final ModConfigSpec.BooleanValue DIFFRACTION;
    private static final ModConfigSpec.IntValue MAX_PROPAGATION_PATHS;

    private static volatile boolean reflectionEnabled;
    private static volatile int maxReflectionBounces = 1;
    private static volatile boolean multipathingEnabled = true;
    private static volatile boolean refractionEnabled;
    private static volatile boolean diffractionEnabled;
    private static volatile int maxPropagationPaths = 4;

    private static final ModConfigSpec.BooleanValue RECEIVER_QUALITY;
    private static final ModConfigSpec.DoubleValue RECEIVER_NOISE_POWER;
    private static final ModConfigSpec.DoubleValue RECEIVER_MINIMUM_SINR;

    private static volatile boolean receiverQualityEnabled = true;
    private static volatile double receiverNoisePower;
    private static volatile double receiverMinimumSinrDb = 10.0;

    private static final int LOGICAL_PROCESSORS = Math.max(1, Runtime.getRuntime().availableProcessors());
    private static final int DEFAULT_THREADS = Math.min(8, LOGICAL_PROCESSORS / 2);

    private static final ModConfigSpec.IntValue THREADS;
    private static volatile int workerThreads = DEFAULT_THREADS;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.push("materials");
        ENABLED = builder
                .comment("Enable material-dependent signal attenuation.")
                .define("enabled", true);

        AIR_LOSS = builder
                .comment("Additional attenuation through air, in dB per block.")
                .defineInRange("airLossDbPerMeter", 0.0, 0.0, 1000.0);

        WATER_LOSS = builder
                .comment("Attenuation through water, in dB per block.")
                .defineInRange("waterLossDbPerMeter", 0.5, 0.0, 1000.0);
        builder.pop();

        builder.push("waves");
        builder.push("reflection");
        REFLECTION = builder
                .comment("Enable material boundary reflection and reflected signal paths.")
                .define("reflectionEnabled", true);
        MAX_REFLECTION_BOUNCES = builder
                .comment("Maximum consecutive reflections per path. Zero disables reflected paths. Currently only single-bounce reflections are supported.")
                .defineInRange("maxReflectionBounces", 1, 0, 1);
        builder.pop();

        builder.push("multipathing");
        MULTIPATHING = builder
                .comment("Combine multiple propagation paths. Disabling this uses only the direct path.")
                .define("multipathingEnabled", true);
        MAX_PROPAGATION_PATHS = builder
                .comment("Maximum number of paths per transmitter and receiver, including the direct path. Higher values use more CPU.")
                .defineInRange("maxPropagationPaths", 4, 1, 8);
        builder.pop();

        REFRACTION = builder
                .comment("Enable refraction.")
                .define("refractionEnabled", true);

        DIFFRACTION = builder
                .comment("Enable diffraction.")
                .define("diffractionEnabled", true);

        builder.pop();

        builder.push("reception");
        RECEIVER_QUALITY = builder
                .comment("Reserved. Reception quality is currently calculated regardless of this setting.")
                .define("receiverQualityEnabled", true);
        RECEIVER_NOISE_POWER = builder
                .comment("Background noise. Zero means no background noise. (signal amplitude squared)")
                .defineInRange("receiverNoisePower", 0.0, 0.0, 1.0e18);
        RECEIVER_MINIMUM_SINR = builder
                .comment("Reserved. Reception quality reports SINR, but this global threshold is not currently applied.")
                .defineInRange("receiverMinimumSinrDb", 10.0, -120.0, 120.0);
        builder.pop();

        builder.push("performance");
        THREADS = builder
                .comment("Maximum threads allocated. Set to 0 to disable background processing.")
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
        return diffractionEnabled;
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

    public static boolean receiverQualityEnabled() {
        return receiverQualityEnabled;
    }

    public static double receiverNoisePower() {
        return receiverNoisePower;
    }

    public static double receiverMinimumSinrDb() {
        return receiverMinimumSinrDb;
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
            FrequencyMaterialRules.setEnvironmentLoss(0.0, 0.5);
            reflectionEnabled = true;
            maxReflectionBounces = 1;
            multipathingEnabled = true;
            refractionEnabled = true;
            diffractionEnabled = true;
            maxPropagationPaths = 4;
            receiverQualityEnabled = true;
            receiverNoisePower = 0.0;
            receiverMinimumSinrDb = 10.0;
            workerThreads = DEFAULT_THREADS;
        }
    }

    private static void apply(ModConfigEvent event) {
        if (event.getConfig().getSpec() == SPEC) {
            FrequencyMaterialRules.setEnvironmentLoss(AIR_LOSS.get(), WATER_LOSS.get());
            FrequencyMaterialAttenuation.setEnabled(ENABLED.get());

            reflectionEnabled = REFLECTION.get();
            maxReflectionBounces = MAX_REFLECTION_BOUNCES.get();
            multipathingEnabled = MULTIPATHING.get();
            refractionEnabled = REFRACTION.get();
            diffractionEnabled = DIFFRACTION.get();
            maxPropagationPaths = MAX_PROPAGATION_PATHS.get();
            receiverQualityEnabled = RECEIVER_QUALITY.get();
            receiverNoisePower = RECEIVER_NOISE_POWER.get();
            receiverMinimumSinrDb = RECEIVER_MINIMUM_SINR.get();
            workerThreads = THREADS.get();
        }
    }
}