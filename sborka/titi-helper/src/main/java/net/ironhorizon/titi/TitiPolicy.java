package net.ironhorizon.titi;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Pure decisions shared by the server implementation and its lightweight tests. */
final class TitiPolicy {
    record Offset(int x, int y, int z) {}

    static final int SUMMON_COOLDOWN = 30;
    static final int PANEL_COOLDOWN = 10;
    static final double MAX_OWNER_DISTANCE_SQUARED = 48.0 * 48.0;
    static final List<Offset> SPAWN_OFFSETS = spawnOffsets();

    private TitiPolicy() {}

    static boolean acceptsAlias(String text) {
        if (text == null || text.length() > 256) {
            return false;
        }
        String normalized = text.strip().toLowerCase(Locale.ROOT);
        return normalized.equals("чепух") || normalized.equals("чепуха");
    }

    static boolean cooldownReady(int now, Integer last, int delay) {
        return last == null || Integer.compareUnsigned(now - last, delay) >= 0;
    }

    static String topic(boolean hurt, boolean nether, boolean underground,
                        boolean night, boolean early) {
        if (hurt) return "hurt";
        if (nether) return "nether";
        if (underground) return "underground";
        if (night) return "night";
        return early ? "early_progression" : "general";
    }

    private static List<Offset> spawnOffsets() {
        var result = new ArrayList<Offset>(72);
        for (int dy : new int[]{0, -1, 1}) {
            for (int radius = 1; radius <= 2; radius++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) == radius) {
                            result.add(new Offset(dx, dy, dz));
                        }
                    }
                }
            }
        }
        return List.copyOf(result);
    }
}
