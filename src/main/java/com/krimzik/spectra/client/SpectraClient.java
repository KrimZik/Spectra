package com.krimzik.spectra.client;

import com.krimzik.spectra.spectra;
import com.krimzik.spectra.dev.FrequencySignalVisualization;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = spectra.MODID, dist = Dist.CLIENT)
public final class SpectraClient {
    public SpectraClient(ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        FrequencySignalVisualization.setClientReceiver(SpectraSignalClient::receive);
        FrequencySignalVisualization.setRangeReceiver(SpectraSignalClient::receiveRange);
        NeoForge.EVENT_BUS.addListener(SpectraSignalClient::registerCommands);
        NeoForge.EVENT_BUS.addListener(SpectraSignalClient::onTick);
        NeoForge.EVENT_BUS.addListener(SpectraSignalClient::render);
    }
}