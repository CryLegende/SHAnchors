package org.Cry_Legende.sHAnchors;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/**
 * Remplace au fil de l'eau les objets du plugin donnés dans un format plus ancien (nom, description, marque) par l'objet
 * actuel : même quantité, même case. Les deux formats ne s'empilent pas ensemble, le joueur ne voit donc plus qu'une
 * seule sorte d'objet.
 * <p>
 * Où et quand : l'inventaire et le coffre de l'End d'un joueur à sa connexion ; un conteneur posé (coffre, tonneau, boîte
 * de Shulker, entonnoir…) ou un coffre de l'End au moment où un joueur l'ouvre ; l'inventaire du joueur après la
 * fermeture d'un inventaire, après le ramassage d'un ancien objet, et toutes les 30 s environ (tour des joueurs en ligne,
 * pour les objets arrivés autrement : pages d'inventaire, courrier, commandes).
 * <p>
 * Jamais : les menus des plugins (inventaires sans bloc), l'objet tenu au curseur, le contenu des boîtes de Shulker
 * portées, et pas de tour pour un joueur qui a un menu ou une fenêtre de dialogue ouverts (un plugin peut y garder une
 * copie de l'objet qu'il va retirer).
 * <p>
 * Le convertisseur est fourni par le plugin : il rend le nouvel objet pour un ancien, null pour tout le reste (objet
 * actuel compris). Il garde les données propres à l'objet (valeur, propriétaire, niveau…). Une case n'est remplacée que
 * si le résultat est vraiment différent de l'objet en place.
 */
public final class ConversionObjets implements Listener {

    /** Nouvel objet pour un ancien objet du plugin (sa quantité est remise ensuite), null si rien à convertir. */
    @FunctionalInterface
    public interface Convertisseur {
        ItemStack convertir(ItemStack objet, Player porteur);
    }

    private static final NamespacedKey DIALOGUE = Objects.requireNonNull(NamespacedKey.fromString("skyhand:dialogue_affiche"));
    private static final long TOUR_TICKS = 20;
    private static final int TOUR_SECONDES = 30;
    private static final long DIALOGUE_MS = 60_000;

    private final Plugin plugin;
    private final Set<Material> materiaux;
    private final Convertisseur convertisseur;
    private final Set<UUID> prevus = ConcurrentHashMap.newKeySet();
    private final AtomicLong convertis = new AtomicLong();
    private final List<BukkitTask> taches = new ArrayList<>();
    private List<UUID> tour = List.of();
    private int position;

    /**
     * @param materiaux matières des anciens objets (tri rapide : un autre objet n'est jamais passé au convertisseur)
     */
    public ConversionObjets(Plugin plugin, Collection<Material> materiaux, Convertisseur convertisseur) {
        this.plugin = plugin;
        this.materiaux = materiaux.isEmpty() ? EnumSet.noneOf(Material.class) : EnumSet.copyOf(materiaux);
        this.convertisseur = convertisseur;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        taches.add(plugin.getServer().getScheduler().runTaskTimer(plugin, this::tourSuivant, TOUR_TICKS, TOUR_TICKS));
        taches.add(plugin.getServer().getScheduler().runTaskTimer(plugin, this::bilan, 12_000L, 12_000L));
    }

    /** À appeler dans onDisable. */
    public void arreter() {
        HandlerList.unregisterAll(this);
        taches.forEach(BukkitTask::cancel);
        taches.clear();
        bilan();
    }

    /** Convertit les anciens objets de cet inventaire. Rend le nombre de cases remplacées. */
    public int convertir(Inventory inventaire, Player porteur) {
        int remplacees = 0;
        for (int i = 0; i < inventaire.getSize(); i++) {
            ItemStack objet = inventaire.getItem(i);
            if (objet == null || !materiaux.contains(objet.getType())) continue;
            ItemStack nouveau = nouveau(objet, porteur);
            if (nouveau == null) continue;
            inventaire.setItem(i, nouveau);
            remplacees++;
        }
        if (remplacees > 0) convertis.addAndGet(remplacees);
        return remplacees;
    }

    /** Nouvel objet, à la quantité de l'ancien, ou null s'il n'y a rien à changer. */
    private ItemStack nouveau(ItemStack objet, Player porteur) {
        ItemStack nouveau;
        try {
            nouveau = convertisseur.convertir(objet.clone(), porteur);
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Conversion d'un ancien objet impossible (" + objet.getType() + ") : " + e, e);
            return null;
        }
        if (nouveau == null || nouveau.getType().isAir()) return null;
        nouveau = nouveau.clone();
        nouveau.setAmount(objet.getAmount());
        return nouveau.isSimilar(objet) ? null : nouveau;
    }

    /** Inventaire du joueur au tick suivant (une seule fois par tick, quel que soit le nombre de demandes). */
    private void planifier(Player joueur) {
        if (!prevus.add(joueur.getUniqueId()) || !plugin.isEnabled()) return;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            prevus.remove(joueur.getUniqueId());
            if (joueur.isOnline()) convertir(joueur.getInventory(), joueur);
        });
    }

    /** Une part des joueurs en ligne à chaque passage : chacun revient toutes les 30 s environ. */
    private void tourSuivant() {
        if (position >= tour.size()) {
            tour = new ArrayList<>(plugin.getServer().getOnlinePlayers().stream().map(Player::getUniqueId).toList());
            position = 0;
            if (tour.isEmpty()) return;
        }
        int part = Math.max(1, (tour.size() + TOUR_SECONDES - 1) / TOUR_SECONDES);
        long maintenant = System.currentTimeMillis();
        for (int n = 0; n < part && position < tour.size(); n++) {
            Player joueur = plugin.getServer().getPlayer(tour.get(position++));
            if (joueur == null || occupe(joueur, maintenant)) continue;
            convertir(joueur.getInventory(), joueur);
        }
    }

    /** Menu ouvert, ou fenêtre de dialogue affichée il y a moins d'une minute (clé commune aux plugins SkyHand). */
    private static boolean occupe(Player joueur, long maintenant) {
        if (joueur.getOpenInventory().getTopInventory().getType() != InventoryType.CRAFTING) return true;
        Long dialogue = joueur.getPersistentDataContainer().get(DIALOGUE, PersistentDataType.LONG);
        return dialogue != null && maintenant - dialogue < DIALOGUE_MS;
    }

    private void bilan() {
        long n = convertis.getAndSet(0);
        if (n > 0) plugin.getLogger().info(n + " ancien(s) objet(s) remplacé(s) par l'objet actuel.");
    }

    // ------------------------------------------------------------------ événements

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player joueur = event.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!joueur.isOnline()) return;
            convertir(joueur.getInventory(), joueur);
            convertir(joueur.getEnderChest(), joueur);
        });
    }

    /** Un conteneur posé ou le coffre de l'End, juste avant que le joueur n'en voie le contenu. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player joueur)) return;
        Inventory haut = event.getInventory();
        InventoryHolder support = haut.getHolder(false);
        if (haut.getType() == InventoryType.ENDER_CHEST || support instanceof Container || support instanceof DoubleChest) {
            convertir(haut, joueur);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClose(InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player joueur) planifier(joueur);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player joueur)) return;
        ItemStack objet = event.getItem().getItemStack();
        if (materiaux.contains(objet.getType()) && nouveau(objet, joueur) != null) planifier(joueur);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        prevus.remove(event.getPlayer().getUniqueId());
    }
}
