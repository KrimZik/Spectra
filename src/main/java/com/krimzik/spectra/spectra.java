package com.krimzik.spectra;

import com.krimzik.spectra.api.FrequencyApi;
import com.krimzik.spectra.api.SpectraProfileCommand;
import com.krimzik.spectra.api.material.FrequencyMaterialConfig;
import com.krimzik.spectra.api.material.WavePathMaterialBatchDiagnostic;
import com.krimzik.spectra.api.material.WavePathWorldDiagnostic;
import com.krimzik.spectra.api.material.WaveReflectionDepthDiagnostic;
import com.krimzik.spectra.dev.*;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;

@Mod(spectra.MODID)
public final class spectra {
    public static final String MODID = "spectra";

    public spectra(IEventBus modEventBus, ModContainer modContainer) {
        FrequencyMaterialConfig.register(modEventBus, modContainer);
        FrequencyApi.init();
        FrequencyDevTransmitter.register(modEventBus);
        FrequencyDevReceiver.register(modEventBus);
        FrequencySignalVisualization.register(modEventBus);

        if (!FMLEnvironment.production) {
            FrequencyMotionDiagnostic.install();
            FrequencyEmitterLifecycleDiagnostic.install();
            FrequencyBlockStressDiagnostic.install();
            FrequencyMaterialBenchmarkDiagnostic.install();
            SpectraProfileCommand.install();
            WavePathMaterialBatchDiagnostic.install();
            WavePathWorldDiagnostic.install();
            WaveReflectionDepthDiagnostic.install();
        }
    }
}