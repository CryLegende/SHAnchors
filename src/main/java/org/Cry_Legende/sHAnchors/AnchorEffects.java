package org.Cry_Legende.sHAnchors;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tâche régulière (particles.interval-ticks) : la particule colorée au-dessus des ancres liées, vue par les joueurs
 * proches, et l'indication « Accroupissez-vous pour aller à … » pour qui se tient sur une ancre liée.
 * <p>
 * Le travail part des joueurs en ligne et des chunks autour d'eux : il suit le nombre de joueurs, pas le nombre d'ancres
 * posées sur le serveur. Seuls les chunks chargés sont lus.
 */
final class AnchorEffects implements Runnable {

    /** Une ancre atteinte par téléportation (dans ce délai) ne montre pas d'indication : le joueur vient d'arriver. */
    private static final long AFTER_ARRIVAL_MS = 3000;

    /** Ancre sous le joueur depuis {@code since} ; {@code silent} si elle a été atteinte par téléportation. */
    private record Standing(UUID anchor, long since, boolean silent) {
    }

    private final SHAnchors plugin;
    private final AnchorStore store;
    private final Map<UUID, Standing> standing = new ConcurrentHashMap<>();

    AnchorEffects(SHAnchors plugin, AnchorStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    @Override
    public void run() {
        double radius = Math.max(0, plugin.config().getDouble("particles.radius"));
        double radius2 = radius * radius;
        int chunks = (int) Math.ceil(radius / 16.0);
        String hint = plugin.raw("hint");
        long hintMs = 1000L * Math.max(0, plugin.config().getLong("teleport.hint-seconds"));
        long now = System.currentTimeMillis();
        if (store.size() == 0) {
            standing.clear();
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            Location at = player.getLocation();
            UUID world = at.getWorld().getUID();
            int cx = at.getBlockX() >> 4;
            int cz = at.getBlockZ() >> 4;
            if (radius > 0) {
                for (int dx = -chunks; dx <= chunks; dx++) {
                    for (int dz = -chunks; dz <= chunks; dz++) {
                        for (UUID id : store.inChunk(new ChunkKey(world, cx + dx, cz + dz))) {
                            particle(player, at, id, radius2);
                        }
                    }
                }
            }
            if (hint != null && !hint.isEmpty() && hintMs > 0) hint(player, now, hintMs);
            else standing.remove(player.getUniqueId());
        }
        standing.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
    }

    private void particle(Player player, Location at, UUID id, double radius2) {
        Anchor anchor = store.get(id);
        if (anchor == null || store.partner(id) == null) return;
        double x = anchor.x() + 0.5;
        double y = anchor.y() + 1.2;
        double z = anchor.z() + 0.5;
        double dx = at.getX() - x;
        double dy = at.getY() - y;
        double dz = at.getZ() - z;
        if (dx * dx + dy * dy + dz * dz > radius2 || !anchor.chunkLoaded()) return;
        Block block = anchor.block();
        if (block == null || block.getType() != Material.RESPAWN_ANCHOR) return;
        player.spawnParticle(Particle.DUST, x, y, z, 1, 0, 0, 0, 0, plugin.dust(anchor));
    }

    /** Sur une ancre liée et utilisable : l'indication, les premières secondes seulement. */
    private void hint(Player player, long now, long hintMs) {
        Anchor anchor = plugin.anchorUnder(player);
        UUID partnerId = anchor == null ? null : store.partner(anchor.id());
        Anchor partner = store.get(partnerId);
        if (partner == null || player.isSneaking()) {
            standing.remove(player.getUniqueId());
            return;
        }
        Standing state = standing.get(player.getUniqueId());
        if (state == null || !state.anchor().equals(anchor.id())) {
            Long arrived = plugin.lastTeleport().get(player.getUniqueId());
            state = new Standing(anchor.id(), now, arrived != null && now - arrived < AFTER_ARRIVAL_MS);
            standing.put(player.getUniqueId(), state);
        }
        if (state.silent() || now - state.since() >= hintMs) return;
        if (!plugin.canUse(player, anchor)) return;
        plugin.actionBar(player, "hint", "%nom%", plugin.label(partner));
    }
}
