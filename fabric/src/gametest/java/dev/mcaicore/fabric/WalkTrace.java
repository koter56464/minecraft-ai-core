package dev.mcaicore.fabric;

import baritone.api.BaritoneAPI;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;

/** Test-only route samples. Use the same tick as capture.csv, even when the GPU drops a frame. */
final class WalkTrace {
    private final StringBuilder rows = new StringBuilder(
            "tick,x,y,z,yaw,pitch,vx,vz,ground,wet,collision,hurt,pathing,cursor,nodes,destination,nextPath,sprinting\n");

    void record(Minecraft client, long tick) {
        var p = client.player;
        if (p == null) return;
        var pathing = BaritoneAPI.getProvider().getPrimaryBaritone().getPathingBehavior();
        var current = pathing.getCurrent();
        int cursor = current == null ? -1 : current.getPosition();
        var v = p.getDeltaMovement();
        rows.append(tick).append(',').append(p.getX()).append(',').append(p.getY()).append(',')
                .append(p.getZ()).append(',').append(p.getYRot()).append(',').append(p.getXRot()).append(',')
                .append(v.x).append(',').append(v.z).append(',').append(p.onGround()).append(',')
                .append(p.isInWater()).append(',').append(p.horizontalCollision).append(',').append(p.hurtTime)
                .append(',').append(pathing.isPathing()).append(',').append(cursor).append(',');
        if (cursor >= 0 && current.getPath() != null) {
            var points = current.getPath().positions();
            for (int i = cursor; i < points.size() && i < cursor + 5; i++) {
                if (i > cursor) rows.append('|');
                var a = points.get(i);
                rows.append(a.getX()).append(' ').append(a.getY()).append(' ').append(a.getZ());
            }
        }
        rows.append(',');
        if (current != null && current.getPath() != null) {
            var end = current.getPath().getDest();
            rows.append(end.getX()).append(' ').append(end.getY()).append(' ').append(end.getZ());
        }
        rows.append(',').append(pathing.getNext() != null).append(',').append(p.isSprinting()).append('\n');
    }

    void save(Path folder) {
        try {
            Files.writeString(folder.resolve("walk.csv"), rows);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
