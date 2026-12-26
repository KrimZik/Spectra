package com.krimzik.spectra.compat.create;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CreateVisualEndpointTest {
    @Test
    void markerCornersRotateWithTheLocalBlockCenter() {
        var center = new Vec3(3.5, 2.5, -1.5);
        double angle = Math.PI / 4.0, c = Math.cos(angle), s = Math.sin(angle);
        var marker = CreateVisualEndpoint.marker(center, p -> new Vec3(10.0 + c * p.x - s * p.y, 64.0 + s * p.x + c * p.y, 20.0 + p.z));
        assertEquals(10.0 + c * center.x - s * center.y, marker.world().x, 1.0e-12);
        assertEquals(64.0 + s * center.x + c * center.y, marker.world().y, 1.0e-12);
        assertEquals(20.0 + center.z, marker.world().z, 1.0e-12);
        var corners = marker.corners();
        assertEquals(8, corners.length);
        var xAxis = corners[1].subtract(corners[0]);
        var yAxis = corners[2].subtract(corners[0]);
        var zAxis = corners[4].subtract(corners[0]);
        assertEquals(1.08 * c, xAxis.x, 1.0e-12);
        assertEquals(1.08 * s, xAxis.y, 1.0e-12);
        assertEquals(-1.08 * s, yAxis.x, 1.0e-12);
        assertEquals(1.08 * c, yAxis.y, 1.0e-12);
        assertEquals(1.08, zAxis.z, 1.0e-12);
        for (int i = 0; i < corners.length; i++) {
            assertEquals(0.54 * Math.sqrt(3.0), corners[i].distanceTo(marker.world()), 1.0e-12);
            assertEquals(1.08, corners[i].distanceTo(corners[i ^ 1]), 1.0e-12);
            assertEquals(1.08, corners[i].distanceTo(corners[i ^ 2]), 1.0e-12);
            assertEquals(1.08, corners[i].distanceTo(corners[i ^ 4]), 1.0e-12);
            assertEquals(0.0, corners[i].lerp(corners[i ^ 7], 0.5).distanceTo(marker.world()), 1.0e-12);
        }
    }

    @Test
    void composedParentTransformAppliesToEveryCorner() {
        var center = new Vec3(2.5, 1.5, 4.5);
        var marker = CreateVisualEndpoint.marker(center, p -> {
            var create = new Vec3(-p.z + 8, p.y + 12, p.x + 5);
            return new Vec3(create.x * 2 + 100, -create.z + 64, create.y + 20);
        });
        assertEquals(new Vec3(107, 56.5, 33.5), marker.world());
        var corners = marker.corners();
        assertEquals(1.08, corners[0].distanceTo(corners[1]), 1.0e-12);
        assertEquals(1.08, corners[0].distanceTo(corners[2]), 1.0e-12);
        assertEquals(2.16, corners[0].distanceTo(corners[4]), 1.0e-12);
        assertEquals(-1.08, corners[1].y - corners[0].y, 1.0e-12);
        assertEquals(1.08, corners[2].z - corners[0].z, 1.0e-12);
        assertEquals(-2.16, corners[4].x - corners[0].x, 1.0e-12);
    }
}
