package com.krimzik.spectra.api.material;

import java.lang.ref.WeakReference;
import java.util.Objects;

final class ShipCaptureIdentity extends WeakReference<Object> {
    private final Object capture;
    private final int hash;

    ShipCaptureIdentity(Object ship, Object capture) {
        super(Objects.requireNonNull(ship));
        this.capture = Objects.requireNonNull(capture);
        hash = 31 * System.identityHashCode(ship) + System.identityHashCode(capture);
    }

    @Override
    public int hashCode() { return hash; }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof ShipCaptureIdentity identity) || capture != identity.capture || hash != identity.hash) return false;
        Object ship = get();
        return ship != null && ship == identity.get();
    }
}
