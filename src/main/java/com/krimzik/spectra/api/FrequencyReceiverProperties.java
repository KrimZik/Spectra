package com.krimzik.spectra.api;

public final class FrequencyReceiverProperties {
    public static final FrequencyReceiverProperties DEFAULT = new FrequencyReceiverProperties(-110.0, 0.0, 0.0, 6.0);

    private final double sensitivityDbm;
    private final double minimumSinrDb;
    private final double antennaGainDbi;
    private final double noiseFigureDb;
    private final double minimumPower;
    private final double minimumRatio;
    private final double antennaGain;
    private final double noisePerHz;

    public FrequencyReceiverProperties(double sensitivityDbm, double minimumSinrDb, double antennaGainDbi, double noiseFigureDb) {
        this.sensitivityDbm = sensitivityDbm;
        this.minimumSinrDb = minimumSinrDb;
        this.antennaGainDbi = antennaGainDbi;
        this.noiseFigureDb = noiseFigureDb;
        antennaGain = FrequencyPower.powerRatio(antennaGainDbi);
        minimumPower = FrequencyPower.wattsFromDbm(sensitivityDbm) / antennaGain;
        minimumRatio = FrequencyPower.powerRatio(minimumSinrDb);
        noisePerHz = FrequencyPower.thermalNoiseWatts(1.0, noiseFigureDb) / antennaGain;
        if (!Double.isFinite(minimumPower) || minimumPower <= 0.0 || !Double.isFinite(noisePerHz) || noisePerHz <= 0.0) throw new IllegalArgumentException("Invalid receiver power thresholds");
    }

    public FrequencyReceiverProperties(double sensitivityDbm, double minimumSinrDb) {
        this(sensitivityDbm, minimumSinrDb, 0.0, 6.0);
    }

    public double sensitivityDbm() {
        return sensitivityDbm;
    }

    public double minimumSinrDb() {
        return minimumSinrDb;
    }

    public double antennaGainDbi() {
        return antennaGainDbi;
    }

    public double noiseFigureDb() {
        return noiseFigureDb;
    }

    FrequencyReceptionRequirements capture(double bandwidthHz, double skirtHz, FrequencyEnvironmentalNoise environment) {
        double noise = (noisePerHz + environment.additionalNoisePerHz() / antennaGain) * Math.max(1.0, bandwidthHz + skirtHz);
        if (!Double.isFinite(noise) || noise <= 0.0) throw new IllegalArgumentException("Invalid receiver noise power");
        return new FrequencyReceptionRequirements(minimumPower, minimumRatio, antennaGain, noise);
    }
}