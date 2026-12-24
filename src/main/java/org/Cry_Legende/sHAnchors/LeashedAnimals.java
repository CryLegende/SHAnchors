package org.Cry_Legende.sHAnchors;

import com.bgsoftware.superiorskyblock.api.SuperiorSkyblockAPI;
import com.bgsoftware.superiorskyblock.api.island.Island;
import com.bgsoftware.superiorskyblock.api.island.IslandPrivilege;
import com.bgsoftware.superiorskyblock.api.wrappers.SuperiorPlayer;
import org.Cry_Legende.socle.Dons;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Les bêtes qu'un joueur tient en laisse et qui traversent une ancre avec lui.
 * <p>
 * Une laisse casse d'elle-même (et tombe au sol) dès que le joueur est à plus de 12 blocs : elle est donc retirée juste avant
 * son départ, puis remise à l'arrivée de chaque bête. Entre les deux, une laisse n'existe nulle part ailleurs qu'ici : si elle
 * ne peut pas être remise, elle est rendue au joueur en objet, une seule fois.
 * <p>
 * Une bête qui ne peut pas suivre (pas la place à l'arrivée, quelqu'un dessus) reste où elle est, et le joueur le lit.
 * Une bête empilée par WildStacker passe avec toute sa pile : c'est une seule entité.
 */
final class LeashedAnimals {

    /** Distance de laisse du jeu : au-delà, elle casse. */
    private static final double LEASH = 12;
    /** Une bête à cette distance du joueur arrivé garde sa laisse sans être déplacée. */
    private static final double CLOSE = 9;
    /** Directions essayées autour de l'ancre. */
    private static final int[][] AROUND = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /** Les bêtes en train de traverser une ancre. */
    private static final Set<UUID> CROSSING = ConcurrentHashMap.newKeySet();

    private record Traveller(Mob animal, Location arrival) {
    }

    private final SHAnchors plugin;
    private final Player player;
    private final List<Traveller> travellers = new ArrayList<>();
    private int noRoom;
    private int stuck;
    private int refused;

    private LeashedAnimals(SHAnchors plugin, Player player) {
        this.plugin = plugin;
        this.player = player;
    }

    static boolean isCrossing(Entity entity) {
        return CROSSING.contains(entity.getUniqueId());
    }

    /**
     * Juste avant le départ du joueur : choisit les bêtes qui le suivent et leur place à l'arrivée (son chunk est chargé), et
     * retire leur laisse. À finir par {@link #follow} s'il est parti, sinon par {@link #cancel}.
     */
    static LeashedAnimals leave(SHAnchors plugin, Player player, Location target) {
        LeashedAnimals herd = new LeashedAnimals(plugin, player);
        if (!plugin.config().getBoolean("teleport.leashed-animals", true)) return herd;
        Set<Long> used = new HashSet<>();
        List<Mob> untied = new ArrayList<>();
        for (Entity entity : player.getNearbyEntities(LEASH, LEASH, LEASH)) {
            if (!(entity instanceof Mob animal) || !animal.isLeashed() || !player.equals(animal.getLeashHolder())) continue;
            // arrivée toute proche : la laisse tient, la bête n'a pas à bouger
            boolean close = animal.getWorld().equals(target.getWorld()) && animal.getLocation().distance(target) <= CLOSE;
            boolean allowed = herd.mayTake(animal.getLocation(), target);
            boolean free = !animal.isInsideVehicle() && animal.isEmpty();
            Location arrival = allowed && free ? spot(animal, target, used) : null;
            if (arrival == null && close) continue;
            if (arrival != null) herd.travellers.add(new Traveller(animal, arrival));
            else if (!allowed) herd.refused++;
            else if (!free) herd.stuck++;
            else herd.noRoom++;
            untied.add(animal);
        }
        // une erreur pendant la recherche des places laisse toutes les bêtes attachées
        for (Mob animal : untied) animal.setLeashHolder(null);
        return herd;
    }

    /**
     * Le joueur peut emmener une bête d'ici à là-bas : sur une même île, il y a le droit de laisse ; d'une île à une autre, il
     * est en plus membre des deux. Hors de toute île, seulement avec shanchors.bypass.
     */
    private boolean mayTake(Location from, Location to) {
        if (!plugin.hasIslands() || player.hasPermission(SHAnchors.BYPASS_PERMISSION)) return true;
        Island here = plugin.islandAt(from);
        Island there = plugin.islandAt(to);
        if (here == null || there == null) return false;
        SuperiorPlayer superiorPlayer = SuperiorSkyblockAPI.getPlayer(player);
        IslandPrivilege leash = IslandPrivilege.getByName("LEASH");
        return here.hasPermission(superiorPlayer, leash) && there.hasPermission(superiorPlayer, leash)
            && (here.equals(there) || here.isMember(superiorPlayer) && there.isMember(superiorPlayer));
    }

    /**
     * Place où cette bête tient debout, autour de l'arrivée du joueur : au même niveau que lui, ou un bloc plus bas (le sol où
     * l'ancre est posée), au plus près selon sa largeur, puis sur l'ancre avec lui ; null s'il n'y en a aucune. Une place déjà
     * prise par une autre bête sert en dernier. Seuls les chunks chargés sont lus.
     */
    private static Location spot(Mob animal, Location target, Set<Long> used) {
        Location shared = null;
        int nearest = (int) Math.ceil(animal.getWidth() / 2 + 0.4);
        for (int distance = nearest; distance <= nearest + 1; distance++) {
            for (int[] direction : AROUND) {
                for (int down = 0; down <= 1; down++) {
                    Location at = target.clone().add(direction[0] * distance, 0, direction[1] * distance);
                    // l'ancre peut porter un tapis ou une dalle : le sol autour d'elle est au bloc entier
                    at.setY(Math.floor(target.getY()) - down);
                    if (!standsAt(animal, at) || behindWall(animal, target, at)) continue;
                    if (used.add(at.toBlockKey())) return at;
                    if (shared == null) shared = at;
                }
            }
        }
        if (shared == null && standsAt(animal, target)) shared = target.clone();
        return shared;
    }

    /** Un mur ou une barrière sépare cette place de l'ancre : la bête arriverait dans la pièce ou l'enclos d'à côté. */
    private static boolean behindWall(Mob animal, Location target, Location at) {
        Vector from = target.toVector().add(new Vector(0, 1, 0));
        Vector to = at.toVector().add(new Vector(0, Math.min(1, animal.getHeight() / 2), 0));
        Vector way = to.subtract(from);
        return target.getWorld().rayTraceBlocks(from.toLocation(target.getWorld()), way, way.length(),
            FluidCollisionMode.NEVER, true) != null;
    }

    private static boolean standsAt(Mob animal, Location at) {
        World world = at.getWorld();
        double half = animal.getWidth() / 2 - 0.01;
        BoundingBox body = new BoundingBox(at.getX() - half, at.getY() + 0.01, at.getZ() - half,
            at.getX() + half, at.getY() + animal.getHeight(), at.getZ() + half);
        for (double x : new double[]{body.getMinX(), body.getMaxX()}) {
            for (double z : new double[]{body.getMinZ(), body.getMaxZ()}) {
                if (!world.isChunkLoaded((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4)) return false;
            }
        }
        if (world.hasCollisionsIn(body)) return false;
        Block feet = at.getBlock();
        Block ground = world.getBlockAt(at.getBlockX(), (int) Math.floor(at.getY() - 0.05), at.getBlockZ());
        return feet.getType() != Material.LAVA && feet.getType() != Material.FIRE && !ground.getCollisionShape().getBoundingBoxes().isEmpty();
    }

    /** Le joueur est arrivé : chaque bête le rejoint et retrouve sa laisse. Fil principal. */
    void follow() {
        int leads = noRoom + stuck + refused;
        for (Traveller traveller : travellers) {
            Mob animal = traveller.animal();
            if (!animal.isValid()) {
                leads++;
                continue;
            }
            Location arrival = traveller.arrival();
            arrival.setYaw(animal.getLocation().getYaw());
            UUID id = animal.getUniqueId();
            CROSSING.add(id);
            animal.teleportAsync(arrival).whenComplete((done, error) -> {
                CROSSING.remove(id);
                if (Boolean.TRUE.equals(done) && attach(animal)) return;
                giveLeads(1);
                if (!Boolean.TRUE.equals(done) && SHAnchors.present(player)) plugin.send(player, "animal-failed");
            });
        }
        giveLeads(leads);
        if (noRoom > 0) plugin.send(player, noRoom == 1 ? "animal-no-room" : "animals-no-room", "%nombre%", String.valueOf(noRoom));
        if (stuck > 0) plugin.send(player, "animal-stuck");
        if (refused > 0) plugin.send(player, "animal-refused");
    }

    /** Le joueur n'est pas parti : les laisses retirées sont remises, ou rendues si une bête s'est éloignée. */
    void cancel() {
        int leads = noRoom + stuck + refused;
        for (Traveller traveller : travellers) {
            if (!attach(traveller.animal())) leads++;
        }
        giveLeads(leads);
    }

    private boolean attach(Mob animal) {
        return SHAnchors.present(player) && animal.isValid() && animal.getWorld().equals(player.getWorld())
            && animal.getLocation().distance(player.getLocation()) < LEASH && animal.setLeashHolder(player);
    }

    /** Laisses qui ne tiennent plus rien : dans l'inventaire du joueur, ou au sol là où il était s'il est parti. */
    private void giveLeads(int count) {
        if (count <= 0) return;
        ItemStack leads = new ItemStack(Material.LEAD, count);
        if (SHAnchors.present(player)) Dons.donner(player, leads);
        else player.getWorld().dropItem(player.getLocation(), leads);
    }
}
