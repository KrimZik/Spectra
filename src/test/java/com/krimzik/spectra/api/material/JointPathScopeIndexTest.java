package com.krimzik.spectra.api.material;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JointPathScopeIndexTest {
    private static JointPathScopeIndex.Stamp stamp(long version, Object... dependencies) {
        return new JointPathScopeIndex.Stamp(new long[]{version}, List.of(dependencies));
    }

    @Test
    void exactDependenciesAndLayoutDetermineReuse() {
        var index = new JointPathScopeIndex<String>(4);
        var section = new String("section");
        var equalButDifferent = new String("section");
        var first = index.resolve("a", stamp(1, section));
        assertSame(first, index.resolve("a", stamp(1, section)));
        assertNotSame(first, index.resolve("b", stamp(1, section)));
        var changed = index.resolve("a", stamp(1, equalButDifferent));
        assertNotSame(first, changed);
        assertSame(changed, index.resolve("a", stamp(1, equalButDifferent)));
        assertNotSame(changed, index.resolve("a", stamp(2, equalButDifferent)));
    }

    @Test
    void regionEvictionAndRemovalNeverReviveOldScopes() {
        var index = new JointPathScopeIndex<String>(2);
        var section = new Object();
        var a = index.resolve("a", stamp(1, section));
        var b = index.resolve("b", stamp(1, section));
        assertSame(a, index.resolve("a", stamp(1, section)));
        index.resolve("c", stamp(1, section));
        assertTrue(index.summary().contains("scopeEvictions=1"));
        assertSame(a, index.resolve("a", stamp(1, section)));
        assertNotSame(b, index.resolve("b", stamp(1, section)));
        index.removeIf("a"::equals);
        assertNotSame(a, index.resolve("a", stamp(1, section)));
        index.clear();
        assertTrue(index.summary().contains("retainedScopes=0"));
    }
}
