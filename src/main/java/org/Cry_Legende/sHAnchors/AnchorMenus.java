package org.Cry_Legende.sHAnchors;

import com.bgsoftware.superiorskyblock.api.island.Island;
import net.kyori.adventure.text.Component;
import org.Cry_Legende.socle.Couleurs;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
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
 * Le menu d'une ancre (clic droit dessus), la liste des ancres de l'île à qui la lier et le choix de la couleur d'une paire.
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
        /** Case de l'ancre déjà liée qui attend un second clic, -1 sans attente ; l'ancre qui y perdrait sa liaison, et depuis quand. */
        int confirmSlot = -1;
        UUID confirmPartner;
        long confirmSince;

        ListMenu(UUID anchor, int page) {
            this.anchor = anchor;
            this.page = page;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** Choix de la couleur d'une paire. {@code colors} : couleur montrée dans chaque case. */
    static final class ColorMenu implements InventoryHolder {
        final UUID anchor;
        final Map<Integer, DyeColor> colors = new HashMap<>();
        Inventory inventory;

        ColorMenu(UUID anchor) {
            this.anchor = anchor;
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
            Couleurs.droit(SHAnchors.fill(cfg().getString("gui.title"), "%nom%", plugin.label(anchor))));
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
            set(inventory, "color", item("gui.color-item", anchor.color(), "%couleur%", plugin.colorName(anchor.color())));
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
        } else if (slot == slot("color") && partnerId != null) {
            openColors(player, anchor);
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
        menu.inventory = Bukkit.createInventory(menu, LIST_SIZE, Couleurs.droit(SHAnchors.fill(title,
            "%nom%", plugin.label(anchor), "%page%", String.valueOf(shown + 1), "%pages%", String.valueOf(pages))));
        Inventory inventory = menu.inventory;
        int start = shown * LIST_ENTRIES;
        for (int i = 0; i < LIST_ENTRIES && start + i < found.size(); i++) {
            Anchor other = found.get(start + i);
            ItemStack item = listItem(anchor, other);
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

    /** Une ancre de la liste : libre, liée à celle du menu, ou déjà liée à une autre (à la couleur de sa paire). */
    private ItemStack listItem(Anchor anchor, Anchor other) {
        UUID partnerId = store.partner(other.id());
        String[] about = about(anchor, other);
        if (partnerId == null) return item("list.free-item", about);
        if (partnerId.equals(anchor.id())) return item("list.partner-item", other.color(), about);
        return item("list.taken-item", other.color(), concat(about, "%autre%", label(partnerId)));
    }

    /** Nom d'une ancre, ou « Ancre lointaine » si elle n'est pas connue ici. */
    private String label(UUID id) {
        Anchor anchor = store.get(id);
        return anchor == null ? String.valueOf(plugin.raw("unknown-anchor")) : plugin.label(anchor);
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
        UUID losing = store.partner(target.id());
        if (losing != null && !confirmed(player, menu, slot, anchor, target, losing)) return;
        switch (losing == null ? store.link(anchor.id(), target.id()) : store.relink(anchor.id(), target.id(), losing)) {
            case OK -> {
                plugin.send(player, "anchor-linked", "%nom%", plugin.label(target));
                if (losing != null) plugin.send(player, "anchor-lost-link", "%nom%", label(losing));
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

    /**
     * Clic sur une ancre déjà liée à une autre ({@code losing}). Le premier change son icône, qui dit quelle liaison sera
     * coupée ; le second, sur la même case, la relie ici. Des clics à la suite ne suffisent pas : le second doit venir après une
     * pause de list.confirm-delay-ms, le temps de voir l'icône changer.
     */
    private boolean confirmed(Player player, ListMenu menu, int slot, Anchor anchor, Anchor target, UUID losing) {
        long now = System.currentTimeMillis();
        if (menu.confirmSlot == slot && losing.equals(menu.confirmPartner)) {
            long waited = now - menu.confirmSince;
            menu.confirmSince = now;
            return waited >= cfg().getLong("list.confirm-delay-ms");
        }
        if (menu.confirmSlot >= 0) {
            // une autre ancre attendait : elle reprend son icône
            Anchor before = store.get(menu.entries[menu.confirmSlot]);
            if (before != null) menu.inventory.setItem(menu.confirmSlot, listItem(anchor, before));
        }
        menu.confirmSlot = slot;
        menu.confirmPartner = losing;
        menu.confirmSince = now;
        UUID current = store.partner(anchor.id());
        String[] about = concat(about(anchor, target), "%autre%", label(losing), "%actuelle%", current == null ? "" : label(current));
        List<String> lore = new ArrayList<>();
        for (String line : cfg().getStringList("list.confirm-item.lore")) {
            // la ligne de l'ancre déjà liée à celle du menu n'a de sens que s'il y en a une
            if (current != null || !line.contains("%actuelle%")) lore.add(SHAnchors.fill(line, about));
        }
        Material material = plugin.material("list.confirm-item.material");
        put(menu.inventory, build(material == null ? Material.SHEARS : material,
            SHAnchors.fill(cfg().getString("list.confirm-item.name"), about), lore, true), slot);
        plugin.playSound(player, "toggle");
        return false;
    }

    private int listSlot(String button) {
        return cfg().getInt("list.slots." + button, -1);
    }

    private void setList(Inventory inventory, String button, ItemStack item) {
        put(inventory, item, listSlot(button));
    }

    // ------------------------------------------------------------------ couleur d'une paire

    private void openColors(Player player, Anchor anchor) {
        ColorMenu menu = new ColorMenu(anchor.id());
        int rows = Math.clamp(cfg().getInt("colors.rows"), 1, 6);
        menu.inventory = Bukkit.createInventory(menu, rows * 9, Couleurs.droit(cfg().getString("colors.title")));
        for (DyeColor color : DyeColor.values()) {
            int slot = cfg().getInt("colors.slots." + color.name(), -1);
            String path = color == anchor.color() ? "colors.current-item" : "colors.color-item";
            ItemStack item = item(path, color, "%couleur%", plugin.colorName(color));
            if (item != null && slot >= 0 && slot < menu.inventory.getSize()) {
                menu.inventory.setItem(slot, item);
                menu.colors.put(slot, color);
            }
        }
        put(menu.inventory, item("colors.default-item"), cfg().getInt("colors.slots.default", -1));
        put(menu.inventory, item("colors.back-item"), cfg().getInt("colors.slots.back", -1));
        ItemStack filler = item("gui.filler-item");
        for (int i = 0; filler != null && i < menu.inventory.getSize(); i++) {
            if (menu.inventory.getItem(i) == null) menu.inventory.setItem(i, filler);
        }
        player.openInventory(menu.inventory);
    }

    private void clickColors(Player player, ColorMenu menu, int slot) {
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
        DyeColor color = menu.colors.get(slot);
        if (color != null || slot == cfg().getInt("colors.slots.default", -1)) {
            store.setColor(anchor.id(), color);
            plugin.playSound(player, "toggle");
        } else if (slot != cfg().getInt("colors.slots.back", -1)) {
            return;
        }
        openMain(player, anchor);
    }

    // ------------------------------------------------------------------ objets des menus

    /** Objet d'un menu décrit dans config.yml (material, name, lore, glow), null si sa matière est inconnue. */
    private ItemStack item(String path, String... placeholders) {
        return item(path, null, placeholders);
    }

    /** Comme {@link #item(String, String...)}, à la couleur d'une paire si elle en a une (colored-material). */
    private ItemStack item(String path, DyeColor color, String... placeholders) {
        Material material = plugin.material(path, color);
        if (material == null) return null;
        List<String> lore = new ArrayList<>();
        for (String line : cfg().getStringList(path + ".lore")) lore.add(SHAnchors.fill(line, placeholders));
        return build(material, SHAnchors.fill(cfg().getString(path + ".name"), placeholders), lore, cfg().getBoolean(path + ".glow"));
    }

    private static ItemStack build(Material material, String name, List<String> lore, boolean glow) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) return item;
        meta.displayName(Couleurs.droit(name));
        List<Component> lines = new ArrayList<>(lore.size());
        for (String line : lore) lines.add(Couleurs.droit(line));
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
        if (!isOurs(holder)) return;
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
            else if (holder instanceof ListMenu list) clickList(player, list, slot);
            else clickColors(player, (ColorMenu) holder, slot);
        });
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        InventoryHolder holder = event.getView().getTopInventory().getHolder(false);
        if (isOurs(holder)) event.setCancelled(true);
    }

    private static boolean isOurs(InventoryHolder holder) {
        return holder instanceof MainMenu || holder instanceof ListMenu || holder instanceof ColorMenu;
    }

    /** Arrêt du plugin : ses menus encore ouverts sont fermés (leurs boutons ne répondraient plus). */
    void closeAll() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            InventoryHolder holder = player.getOpenInventory().getTopInventory().getHolder(false);
            if (isOurs(holder)) player.closeInventory();
        }
    }
}
