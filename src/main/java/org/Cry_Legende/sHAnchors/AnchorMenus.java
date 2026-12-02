package org.Cry_Legende.sHAnchors;

import com.bgsoftware.superiorskyblock.api.island.Island;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Le menu d'une ancre (clic droit dessus) et la liste des ancres de l'île à qui la lier.
 * <p>
 * Les boutons se reconnaissent à leur case, jamais à leur objet : un objet de l'inventaire du joueur ne déclenche rien.
 * Un réglage changé met le menu à jour sur place, sans le fermer.
 */
final class AnchorMenus implements Listener {

    private static final int LIST_SIZE = 54;
    private static final int LIST_ENTRIES = 45;
    private static final Orientation[] SHOWN_STATES = {Orientation.DEFAULT, Orientation.NORTH, Orientation.EAST,
        Orientation.SOUTH, Orientation.WEST};

    /** Menu d'une ancre ouvert par un joueur. */
    static final class MainMenu implements InventoryHolder {
        final UUID anchor;
        Inventory inventory;

        MainMenu(UUID anchor) {
            this.anchor = anchor;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** Une page de la liste des ancres de l'île. {@code entries[case]} = ancre montrée dans cette case. */
    static final class ListMenu implements InventoryHolder {
        final UUID anchor;
        final int page;
        final UUID[] entries = new UUID[LIST_ENTRIES];
        Inventory inventory;

        ListMenu(UUID anchor, int page) {
            this.anchor = anchor;
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final SHAnchors plugin;
    private final AnchorStore store;
    private NameInput names;

    AnchorMenus(SHAnchors plugin, AnchorStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    void setNameInput(NameInput names) {
        this.names = names;
    }

    // ------------------------------------------------------------------ menu d'une ancre

    void openMain(Player player, Anchor anchor) {
        MainMenu menu = new MainMenu(anchor.id());
        int rows = Math.clamp(cfg().getInt("gui.rows"), 1, 6);
        menu.inventory = Bukkit.createInventory(menu, rows * 9,
            SHAnchors.component(SHAnchors.fill(cfg().getString("gui.title"), "%nom%", plugin.label(anchor))));
        fillMain(menu, anchor);
        player.openInventory(menu.inventory);
    }

    private void fillMain(MainMenu menu, Anchor anchor) {
        Inventory inventory = menu.inventory;
        inventory.clear();
        UUID partnerId = store.partner(anchor.id());
        if (partnerId == null) {
            set(inventory, "link", item("gui.link-item"));
        } else {
            Anchor partner = store.get(partnerId);
            String[] about = about(anchor, partner);
            set(inventory, "link", item("gui.linked-item", about));
            set(inventory, "unlink", item("gui.unlink-item", about));
        }
        if (plugin.hasIslands()) {
            set(inventory, "access", item(anchor.isIslandOnly() ? "gui.access-off-item" : "gui.access-on-item"));
        }
        set(inventory, "orientation", orientationItem(anchor));
        set(inventory, "name", item("gui.name-item", "%nom%", plugin.label(anchor)));
        ItemStack filler = item("gui.filler-item");
        if (filler != null) {
            for (int i = 0; i < inventory.getSize(); i++) {
                if (inventory.getItem(i) == null) inventory.setItem(i, filler);
            }
        }
    }

    /** Placeholders d'une ancre vue depuis {@code from} : nom, distance, coordonnées (inconnus si elle n'est pas ici). */
    private String[] about(Anchor from, Anchor other) {
        if (other == null) {
            String unknown = String.valueOf(plugin.raw("unknown-anchor"));
            return new String[]{"%nom%", unknown, "%distance%", "?", "%x%", "?", "%y%", "?", "%z%", "?"};
        }
        return new String[]{"%nom%", plugin.label(other), "%distance%", String.valueOf(Math.round(from.distance(other))),
            "%x%", String.valueOf(other.x()), "%y%", String.valueOf(other.y()), "%z%", String.valueOf(other.z())};
    }

    private ItemStack orientationItem(Anchor anchor) {
        String path = "gui.orientation-item";
        Material material = plugin.material(path + ".material");
        if (material == null) return null;
        String current = cfg().getString(path + ".current-state-line");
        String other = cfg().getString(path + ".state-line");
        List<String> lore = new ArrayList<>();
        for (String line : cfg().getStringList(path + ".lore")) {
            if (!line.strip().equals("%etats%")) {
                lore.add(line);
                continue;
            }
            for (Orientation state : SHOWN_STATES) {
                lore.add(SHAnchors.fill(state == anchor.orientation() ? current : other, "%etat%", stateName(state)));
            }
            if (anchor.orientation() == Orientation.CUSTOM) {
                lore.add(SHAnchors.fill(current, "%etat%", stateName(Orientation.CUSTOM)));
            }
        }
        return build(material, cfg().getString(path + ".name"), lore, false);
    }

    String stateName(Orientation state) {
        return cfg().getString("gui.orientation-item.states." + state.name(), state.name());
    }

    private void clickMain(Player player, MainMenu menu, int slot, ClickType click) {
        Anchor anchor = store.get(menu.anchor);
        if (anchor == null) {
            plugin.send(player, "anchor-gone");
            player.closeInventory();
            return;
        }
        if (!plugin.canManage(player, anchor)) {
            player.closeInventory();
            return;
        }
        UUID partnerId = store.partner(anchor.id());
        if (slot == slot("link")) {
            openList(player, anchor, 0);
        } else if (slot == slot("unlink") && partnerId != null) {
            Anchor partner = store.get(partnerId);
            store.unlink(anchor.id());
            plugin.send(player, "anchor-unlinked", about(anchor, partner));
            plugin.playSound(player, "link-deleted");
            fillMain(menu, anchor);
        } else if (slot == slot("access") && plugin.hasIslands()) {
            anchor.setIslandOnly(!anchor.isIslandOnly());
            store.changed();
            plugin.playSound(player, "toggle");
            fillMain(menu, anchor);
        } else if (slot == slot("orientation")) {
            if (click.isRightClick()) {
                anchor.setOrientation(Orientation.CUSTOM, player.getLocation().getYaw());
            } else {
                anchor.setOrientation(anchor.orientation().next(), anchor.customYaw());
            }
            store.changed();
            plugin.playSound(player, "toggle");
            fillMain(menu, anchor);
        } else if (slot == slot("name") && names != null) {
            names.start(player, anchor);
        }
    }

    private int slot(String button) {
        return cfg().getInt("gui.slots." + button, -1);
    }

    private static void put(Inventory inventory, ItemStack item, int slot) {
        if (item != null && slot >= 0 && slot < inventory.getSize()) inventory.setItem(slot, item);
    }

    private void set(Inventory inventory, String button, ItemStack item) {
        put(inventory, item, slot(button));
    }

    // ------------------------------------------------------------------ liste des ancres de l'île

    void openList(Player player, Anchor anchor, int page) {
        List<Anchor> found = candidates(anchor);
        UUID partnerId = store.partner(anchor.id());
        // rang lu une fois par ancre : une liaison qui change pendant le tri le rendrait incohérent
        Map<UUID, Integer> rank = new HashMap<>();
        for (Anchor o : found) rank.put(o.id(), o.id().equals(partnerId) ? 0 : store.partner(o.id()) == null ? 1 : 2);
        found.sort(Comparator.<Anchor>comparingInt(o -> rank.get(o.id())).thenComparingDouble(anchor::distance));
        int pages = Math.max(1, (found.size() + LIST_ENTRIES - 1) / LIST_ENTRIES);
        int shown = Math.clamp(page, 0, pages - 1);
        ListMenu menu = new ListMenu(anchor.id(), shown);
        String title = cfg().getString(pages > 1 ? "list.title-pages" : "list.title");
        menu.inventory = Bukkit.createInventory(menu, LIST_SIZE, SHAnchors.component(SHAnchors.fill(title,
            "%nom%", plugin.label(anchor), "%page%", String.valueOf(shown + 1), "%pages%", String.valueOf(pages))));
        Inventory inventory = menu.inventory;
        int start = shown * LIST_ENTRIES;
        for (int i = 0; i < LIST_ENTRIES && start + i < found.size(); i++) {
            Anchor other = found.get(start + i);
            UUID taken = store.partner(other.id());
            String[] about = about(anchor, other);
            ItemStack item;
            if (other.id().equals(partnerId)) {
                item = item("list.partner-item", about);
            } else if (taken == null) {
                item = item("list.free-item", about);
            } else {
                Anchor takenBy = store.get(taken);
                String by = takenBy == null ? String.valueOf(plugin.raw("unknown-anchor")) : plugin.label(takenBy);
                item = item("list.taken-item", concat(about, "%autre%", by));
            }
            if (item != null) {
                inventory.setItem(i, item);
                menu.entries[i] = other.id();
            }
        }
        if (found.isEmpty()) setList(inventory, "empty", item("list.empty-item"));
        setList(inventory, "back", item("list.back-item"));
        if (shown > 0) setList(inventory, "previous", item("list.previous-item"));
        if (shown < pages - 1) setList(inventory, "next", item("list.next-item"));
        player.openInventory(inventory);
    }

    /**
     * Les autres ancres de l'île de cette ancre. Sans SuperiorSkyblock2 (ou hors de toute île) : celles du même monde à
     * moins de list.max-distance-without-island blocs. Une ancre dont le bloc a disparu (chunk chargé) n'est pas proposée.
     */
    private List<Anchor> candidates(Anchor anchor) {
        List<Anchor> found = new ArrayList<>();
        World world = anchor.world();
        if (world == null) return found;
        Island island = plugin.islandAt(anchor.location());
        double max = cfg().getDouble("list.max-distance-without-island");
        for (Anchor other : store.all()) {
            if (other == anchor || !other.chunk().world().equals(anchor.chunk().world())) continue;
            if (island != null ? !island.isInsideRange(other.location()) : anchor.distance(other) > max) continue;
            if (other.chunkLoaded()) {
                Block block = other.block();
                if (block == null || block.getType() != Material.RESPAWN_ANCHOR) continue;
            }
            found.add(other);
        }
        return found;
    }

    private void clickList(Player player, ListMenu menu, int slot) {
        Anchor anchor = store.get(menu.anchor);
        if (anchor == null) {
            plugin.send(player, "anchor-gone");
            player.closeInventory();
            return;
        }
        if (!plugin.canManage(player, anchor)) {
            player.closeInventory();
            return;
        }
        if (slot == listSlot("back")) {
            openMain(player, anchor);
            return;
        }
        if (slot == listSlot("previous") && menu.page > 0) {
            openList(player, anchor, menu.page - 1);
            return;
        }
        if (slot == listSlot("next")) {
            openList(player, anchor, menu.page + 1);
            return;
        }
        if (slot < 0 || slot >= LIST_ENTRIES || menu.entries[slot] == null) return;
        Anchor target = store.get(menu.entries[slot]);
        if (target == null) {
            plugin.send(player, "anchor-gone");
            openList(player, anchor, menu.page);
            return;
        }
        if (target.id().equals(store.partner(anchor.id()))) return;
        switch (store.link(anchor.id(), target.id())) {
            case OK -> {
                plugin.send(player, "anchor-linked", "%nom%", plugin.label(target));
                plugin.playSound(player, "link-performed");
                openMain(player, anchor);
            }
            case TAKEN -> {
                plugin.send(player, "target-taken", "%nom%", plugin.label(target));
                plugin.playSound(player, "refused");
                openList(player, anchor, menu.page);
            }
            default -> {
                plugin.send(player, "anchor-gone");
                openList(player, anchor, menu.page);
            }
        }
    }

    private int listSlot(String button) {
        return cfg().getInt("list.slots." + button, -1);
    }

    private void setList(Inventory inventory, String button, ItemStack item) {
        put(inventory, item, listSlot(button));
    }

    // ------------------------------------------------------------------ objets des menus

    /** Objet d'un menu décrit dans config.yml (material, name, lore, glow), null si sa matière est inconnue. */
    private ItemStack item(String path, String... placeholders) {
        Material material = plugin.material(path + ".material");
        if (material == null) return null;
        List<String> lore = new ArrayList<>();
        for (String line : cfg().getStringList(path + ".lore")) lore.add(SHAnchors.fill(line, placeholders));
        return build(material, SHAnchors.fill(cfg().getString(path + ".name"), placeholders), lore, cfg().getBoolean(path + ".glow"));
    }

    private static ItemStack build(Material material, String name, List<String> lore, boolean glow) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return item;
        meta.displayName(SHAnchors.component(name));
        List<Component> lines = new ArrayList<>(lore.size());
        for (String line : lore) lines.add(SHAnchors.component(line));
        meta.lore(lines);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        if (glow) meta.setEnchantmentGlintOverride(true);
        item.setItemMeta(meta);
        return item;
    }

    private static String[] concat(String[] first, String... more) {
        String[] out = new String[first.length + more.length];
        System.arraycopy(first, 0, out, 0, first.length);
        System.arraycopy(more, 0, out, first.length, more.length);
        return out;
    }

    private YamlConfiguration cfg() {
        return plugin.config();
    }

    // ------------------------------------------------------------------ événements

    /**
     * Tout clic est bloqué tant qu'un de ces menus est ouvert (y compris depuis l'inventaire du joueur : un clic avec Maj
     * y déposerait un objet). Seules les cases du menu agissent, au tick suivant : ouvrir un menu pendant le traitement
     * d'un clic n'est pas sûr.
     */
    @EventHandler
    public void onClick(InventoryClickEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder(false);
        if (!(holder instanceof MainMenu) && !(holder instanceof ListMenu)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;
        int slot = event.getRawSlot();
        ClickType click = event.getClick();
        if (click == ClickType.DOUBLE_CLICK) return;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            // le joueur a pu fermer ou changer de menu entre-temps
            if (player.getOpenInventory().getTopInventory().getHolder(false) != holder) return;
            if (holder instanceof MainMenu main) clickMain(player, main, slot, click);
            else clickList(player, (ListMenu) holder, slot);
        });
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder(false);
        if (holder instanceof MainMenu || holder instanceof ListMenu) event.setCancelled(true);
    }

    /** Arrêt du plugin : ses menus encore ouverts sont fermés (leurs boutons ne répondraient plus). */
    void closeAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder(false);
            if (holder instanceof MainMenu || holder instanceof ListMenu) player.closeInventory();
        }
    }
}
