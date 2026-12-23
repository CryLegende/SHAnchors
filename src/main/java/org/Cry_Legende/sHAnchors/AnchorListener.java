package org.Cry_Legende.sHAnchors;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.BoundingBox;

import java.util.UUID;

/** Pose, casse, clic droit et téléportation (s'accroupir sur une ancre liée). */
final class AnchorListener implements Listener {

    private final SHAnchors plugin;
    private final AnchorStore store;
    private final AnchorMenus menus;

    AnchorListener(SHAnchors plugin, AnchorStore store, AnchorMenus menus) {
        this.plugin = plugin;
        this.store = store;
        this.menus = menus;
    }

    // ------------------------------------------------------------------ pose et casse

    /** Une ancre se pose sur son île : refusée tôt, avant que d'autres plugins ne la voient posée. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onPlaceCheck(BlockPlaceEvent event) {
        if (!plugin.isAnchorItem(event.getItemInHand())) return;
        if (!plugin.canBuildAt(event.getPlayer(), event.getBlockPlaced().getLocation())) {
            event.setCancelled(true);
            plugin.send(event.getPlayer(), "not-on-island");
        }
    }

    /** Enregistrée seulement quand la pose est acquise (aucun plugin ne l'a annulée). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        if (block.getType() != Material.RESPAWN_ANCHOR || !plugin.isAnchorItem(event.getItemInHand())) return;
        store.add(Anchor.placed(block));
        plugin.send(event.getPlayer(), "anchor-placed");
    }

    /**
     * Seulement quand la casse est acquise : si un plugin l'annulait après coup, le bloc resterait et l'objet tomberait
     * quand même. L'objet ancre remplace le butin normal (une ancre de réapparition ordinaire).
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getType() != Material.RESPAWN_ANCHOR) return;
        Anchor anchor = store.at(block);
        if (anchor == null) return;
        event.setDropItems(false);
        Anchor partner = store.get(store.partner(anchor.id()));
        store.remove(anchor.id());
        block.getWorld().dropItemNaturally(block.getLocation(), plugin.anchorItem(1));
        if (partner != null) {
            plugin.send(event.getPlayer(), "anchor-broken-linked", "%nom%", plugin.label(partner));
        } else {
            plugin.send(event.getPlayer(), "anchor-broken");
        }
    }

    // ------------------------------------------------------------------ clic droit

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.RESPAWN_ANCHOR) return;
        Anchor anchor = store.at(block);
        if (anchor == null) return;
        Player player = event.getPlayer();
        // Accroupi : on peut poser un bloc contre l'ancre, mais jamais la charger ni la faire exploser
        if (player.isSneaking()) {
            event.setUseInteractedBlock(Event.Result.DENY);
            return;
        }
        boolean denied = event.useInteractedBlock() == Event.Result.DENY;
        event.setCancelled(true);
        // Le menu s'ouvre au clic de la main principale ; celui de l'autre main est seulement bloqué
        if (event.getHand() != EquipmentSlot.HAND || denied) return;
        if (plugin.canManage(player, anchor)) {
            menus.openMain(player, anchor);
            return;
        }
        Anchor partner = store.get(store.partner(anchor.id()));
        if (partner != null && plugin.canUse(player, anchor)) {
            plugin.actionBar(player, "hint", "%nom%", plugin.label(partner));
        }
    }

    // ------------------------------------------------------------------ téléportation

    @EventHandler(ignoreCancelled = true)
    public void onSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) return;
        Player player = event.getPlayer();
        Anchor origin = plugin.anchorUnder(player);
        if (origin == null) return;
        UUID partnerId = store.partner(origin.id());
        if (partnerId == null) return;
        if (!plugin.canUse(player, origin)) {
            plugin.send(player, "cannot-use-restricted-anchor");
            plugin.playSound(player, "refused");
            return;
        }
        Anchor destination = store.get(partnerId);
        if (destination == null) {
            // Destination dans un monde pas encore chargé, ou (plusieurs serveurs) sur un autre serveur : la liaison reste
            if (!store.isPending(partnerId) && !plugin.isNetwork()) {
                store.unlinkIf(origin.id(), partnerId);
                plugin.send(player, "destination-missing");
            }
            return;
        }
        long now = System.currentTimeMillis();
        Long last = plugin.lastTeleport().get(player.getUniqueId());
        if (last != null && now - last < plugin.config().getLong("teleport.delay-ms")) return;
        plugin.lastTeleport().put(player.getUniqueId(), now);

        World world = destination.world();
        if (world == null) return;
        if (plugin.isForeign(destination)) {
            // Île hébergée ailleurs : ses chunks ne sont pas à jour ici, SHSkyBridge envoie le joueur sur son serveur
            go(player, destination, new Location(world, destination.x() + 0.5, destination.y() + 1, destination.z() + 0.5), false);
            return;
        }
        // Le chunk d'arrivée est chargé sans bloquer le serveur, puis l'arrivée est vérifiée
        world.getChunkAtAsync(destination.x() >> 4, destination.z() >> 4).thenAccept(chunk -> arrive(player, destination));
    }

    private void arrive(Player player, Anchor destination) {
        if (!player.isOnline() || store.get(destination.id()) != destination) return;
        Block block = destination.block();
        if (block == null) return;
        if (block.getType() != Material.RESPAWN_ANCHOR) {
            store.remove(destination.id());
            plugin.send(player, "destination-missing");
            plugin.lastTeleport().remove(player.getUniqueId());
            return;
        }
        Location exit = exit(destination);
        if (exit == null) {
            plugin.send(player, "exit-blocked", "%nom%", plugin.label(destination));
            plugin.playSound(player, "refused");
            plugin.lastTeleport().remove(player.getUniqueId());
            return;
        }
        go(player, destination, exit, true);
    }

    /**
     * Point d'arrivée au-dessus de l'ancre : sur un tapis ou une dalle posés dessus s'il y en a, avec la place d'un joueur
     * au-dessus. Null si la sortie est bouchée (bloc plein, lave) : le joueur ne doit pas arriver dans un mur.
     */
    private static Location exit(Anchor anchor) {
        World world = anchor.world();
        Block above = anchor.block().getRelative(0, 1, 0);
        if (above.getType() == Material.LAVA || above.getRelative(0, 1, 0).getType() == Material.LAVA) return null;
        double top = 0;
        for (BoundingBox box : above.getCollisionShape().getBoundingBoxes()) top = Math.max(top, box.getMaxY());
        if (top > 0.5) return null;
        double floor = anchor.y() + 1 + top;
        BoundingBox body = new BoundingBox(anchor.x() + 0.2, floor + 0.01, anchor.z() + 0.2,
            anchor.x() + 0.8, floor + 1.8, anchor.z() + 0.8);
        if (world.hasCollisionsIn(body)) return null;
        return new Location(world, anchor.x() + 0.5, floor, anchor.z() + 0.5);
    }

    private void go(Player player, Anchor destination, Location target, boolean checked) {
        Location from = player.getLocation();
        switch (destination.orientation()) {
            case DEFAULT -> {
                target.setYaw(from.getYaw());
                target.setPitch(from.getPitch());
            }
            case CUSTOM -> target.setYaw(destination.customYaw());
            default -> target.setYaw(destination.orientation().yaw());
        }
        effects(player, from);
        // Vers une île d'un autre serveur (pas de contrôle de l'arrivée), les bêtes restent
        LeashedAnimals herd = checked ? LeashedAnimals.leave(plugin, player, target) : null;
        player.teleportAsync(target).whenComplete((done, error) -> {
            boolean success = Boolean.TRUE.equals(done);
            if (herd != null) {
                if (success) herd.follow();
                else herd.cancel();
            }
            if (success) {
                plugin.lastTeleport().put(player.getUniqueId(), System.currentTimeMillis());
                effects(player, player.getLocation());
                plugin.actionBar(player, "teleported", "%nom%", plugin.label(destination));
            } else if (checked) {
                // Vers une île d'un autre serveur, SHSkyBridge annule la téléportation et envoie le joueur : pas un échec
                plugin.send(player, "teleport-failed");
                plugin.lastTeleport().remove(player.getUniqueId());
            }
        });
    }

    /**
     * Certaines bêtes n'ont pas le droit de se téléporter seules (celles nées d'un spawner, pour que les endermen restent dans
     * leur ferme : refus au tout début, en LOWEST). Tenues en laisse, elles suivent quand même leur maître ; un refus venu plus
     * tard d'un autre plugin reste.
     */
    @EventHandler(priority = EventPriority.LOW)
    public void onAnimalTeleport(EntityTeleportEvent event) {
        if (event.isCancelled() && LeashedAnimals.isCrossing(event.getEntity())) event.setCancelled(false);
    }

    private void effects(Player player, Location location) {
        World world = location.getWorld();
        if (world == null) return;
        Particle particle = plugin.particle("teleport.particle");
        // Une particule qui demande des données (couleur, bloc…) n'a rien pour s'afficher ici
        if (particle != null && particle.getDataType() == Void.class) {
            world.spawnParticle(particle, location.clone().add(0, 0.5, 0),
                plugin.config().getInt("teleport.particle-amount"), 0.5, 0.5, 0.5, 0.5);
        }
        plugin.playSound(player, "teleport", location);
    }

    // ------------------------------------------------------------------ mondes et joueurs

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        store.resolvePending();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        store.unloadWorld(event.getWorld());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        plugin.lastTeleport().remove(event.getPlayer().getUniqueId());
    }
}
