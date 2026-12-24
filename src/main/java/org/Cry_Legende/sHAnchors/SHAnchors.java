package org.Cry_Legende.sHAnchors;

import com.bgsoftware.superiorskyblock.api.SuperiorSkyblockAPI;
import com.bgsoftware.superiorskyblock.api.island.Island;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.Cry_Legende.sHAnchors.network.IslandHosts;
import org.Cry_Legende.sHAnchors.network.SkyBridgeHosts;
import org.Cry_Legende.socle.ConversionObjets;
import org.Cry_Legende.socle.DialogBlindness;
import org.Cry_Legende.socle.FichierConfig;
import org.Cry_Legende.socle.NomsJeu;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.permissions.Permission;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public final class SHAnchors extends JavaPlugin {

    static final String BYPASS_PERMISSION = "shanchors.bypass";
    static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder().character('&').hexColors().build();
    // Codes de couleur (& ou §) qu'un joueur pourrait glisser dans un nom
    private static final Pattern CODES = Pattern.compile("(?i)[&§](#[0-9a-f]{6}|[0-9a-fk-orx])|§");

    private volatile YamlConfiguration config = new YamlConfiguration();
    private volatile YamlConfiguration messages = new YamlConfiguration();
    // Noms de config.yml déjà résolus (blocs, sons, particules) : un nom inconnu n'est signalé qu'une fois par chargement
    private final Map<String, Optional<?>> names = new ConcurrentHashMap<>();
    // Dernière téléportation de chaque joueur : délai entre deux, et pas d'indication juste à l'arrivée
    private final Map<UUID, Long> lastTeleport = new ConcurrentHashMap<>();
    private final List<BukkitTask> tasks = new ArrayList<>();

    private AnchorStore store;
    private AnchorMenus menus;
    private NameInput nameInput;
    private DialogBlindness blindness;
    private ConversionObjets conversion;
    private NamespacedKey itemKey;
    private boolean ssb;
    // Non nul seulement avec SHSkyBridge (plusieurs serveurs se partagent les îles) : les ancres d'une île hébergée
    // ailleurs ne sont ni vérifiées ni retirées ici, et une liaison n'est jamais supprimée faute de pouvoir la vérifier
    private IslandHosts hosts;

    private volatile Particle.DustOptions dustPublic = new Particle.DustOptions(Color.PURPLE, 1f);
    private volatile Particle.DustOptions dustIsland = new Particle.DustOptions(Color.RED, 1f);
    // Une par couleur de teinture, à la taille de config.yml ; remplacée d'un bloc à chaque chargement
    private volatile Map<DyeColor, Particle.DustOptions> dustColors = Map.of();

    @Override
    public void onEnable() {
        // Un premier chargement par PlugMan n'enregistre pas les permissions du plugin.yml
        PluginManager pm = getServer().getPluginManager();
        for (Permission permission : getPluginMeta().getPermissions()) {
            if (pm.getPermission(permission.getName()) == null) pm.addPermission(permission);
        }
        itemKey = new NamespacedKey(this, "ancre");
        try {
            config = FichierConfig.charger(this, "config.yml");
        } catch (IOException | InvalidConfigurationException e) {
            // Jamais réécrit : le fichier du serveur reste tel quel, les valeurs du jar servent en attendant
            getLogger().severe("config.yml illisible (" + detail(e) + "), valeurs du jar utilisées. Corrigez le fichier puis faites /shanchors reload.");
            config = jarFile("config.yml");
        }
        try {
            messages = FichierConfig.charger(this, "messages.yml");
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().severe("messages.yml illisible (" + detail(e) + "), textes du jar utilisés. Corrigez le fichier puis faites /shanchors reload.");
            messages = jarFile("messages.yml");
        }

        ssb = pm.getPlugin("SuperiorSkyblock2") != null;
        getLogger().info(ssb ? "SuperiorSkyblock2 détecté : ancres limitées aux îles." : "SuperiorSkyblock2 absent : ancres posables partout.");
        enableNetwork();

        store = new AnchorStore(this);
        store.load();
        menus = new AnchorMenus(this, store);
        enableDialogs();
        nameInput = new NameInput(this, store, menus, blindness);
        pm.registerEvents(new AnchorListener(this, store, menus), this);
        pm.registerEvents(menus, this);
        pm.registerEvents(nameInput, this);
        // Ancres données avant la marque du plugin : remplacées par l'objet actuel, elles s'empilent avec les nouvelles
        conversion = new ConversionObjets(this, List.of(Material.RESPAWN_ANCHOR),
            (objet, porteur) -> isLegacyAnchorItem(objet) ? anchorItem(objet.getAmount()) : null);
        AnchorCommand command = new AnchorCommand(this, store);
        Objects.requireNonNull(getCommand("shanchors")).setExecutor(command);
        Objects.requireNonNull(getCommand("shanchors")).setTabCompleter(command);

        removeOrphans();
        applySettings();
    }

    @Override
    public void onDisable() {
        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        if (store != null) store.save(false);
        if (conversion != null) conversion.arreter();
        if (blindness != null) blindness.shutdown();
        if (menus != null) menus.closeAll();
    }

    /**
     * Passe en mode réseau si SHSkyBridge est installé et 'reseau.actif' est vrai. Les classes qui touchent à SHSkyBridge
     * ne sont chargées qu'ici : sans lui, le plugin se comporte comme sur un serveur seul.
     */
    private void enableNetwork() {
        if (!config.getBoolean("reseau.actif", true)) return;
        if (!ssb || !getServer().getPluginManager().isPluginEnabled("SHSkyBridge")) return;
        try {
            hosts = SkyBridgeHosts.open();
            getLogger().info("SHSkyBridge détecté : seules les ancres des îles hébergées ici sont vérifiées, aucune liaison n'est supprimée faute de pouvoir la vérifier.");
        } catch (Exception | LinkageError e) {
            hosts = null;
            getLogger().severe("SHSkyBridge présent mais inutilisable, fonctionnement d'un serveur seul : " + e);
        }
    }

    /** Dialogues natifs pour saisir un nom (Paper 1.21.6 et plus), sinon tout passe par le chat. */
    private void enableDialogs() {
        try {
            Class.forName("io.papermc.paper.event.player.PlayerCustomClickEvent");
            blindness = new DialogBlindness(this, config.getBoolean("dialogs.blind-during-dialogs", true));
        } catch (ClassNotFoundException | LinkageError e) {
            blindness = null;
            getLogger().info("Dialogues indisponibles sur ce serveur : les noms se tapent dans le chat.");
        }
    }

    /**
     * Relit config.yml et messages.yml. Les deux sont lus avant d'être pris en compte : si l'un est illisible rien ne
     * change. anchors.yml (données) n'est jamais touché.
     *
     * @return null si tout est rechargé, sinon « fichier : erreur »
     */
    String reloadFiles() {
        YamlConfiguration freshConfig;
        YamlConfiguration freshMessages;
        try {
            freshConfig = FichierConfig.charger(this, "config.yml");
        } catch (IOException e) {
            return "config.yml : " + detail(e);
        } catch (InvalidConfigurationException e) {
            return detail(e);
        }
        try {
            freshMessages = FichierConfig.charger(this, "messages.yml");
        } catch (IOException e) {
            return "messages.yml : " + detail(e);
        } catch (InvalidConfigurationException e) {
            return detail(e);
        }
        config = freshConfig;
        messages = freshMessages;
        if (blindness != null) blindness.setEnabled(config.getBoolean("dialogs.blind-during-dialogs", true));
        applySettings();
        return null;
    }

    /** Réglages tirés de config.yml à chaque chargement : couleurs, noms à résoudre, tâches régulières. */
    private void applySettings() {
        names.clear();
        float size = (float) config.getDouble("particles.size");
        dustPublic = new Particle.DustOptions(color("particles.color-public", Color.PURPLE), size);
        dustIsland = new Particle.DustOptions(color("particles.color-island", Color.RED), size);
        Map<DyeColor, Particle.DustOptions> colors = new EnumMap<>(DyeColor.class);
        for (DyeColor dye : DyeColor.values()) colors.put(dye, new Particle.DustOptions(dye.getColor(), size));
        dustColors = colors;

        tasks.forEach(BukkitTask::cancel);
        tasks.clear();
        long effects = Math.max(1L, config.getLong("particles.interval-ticks"));
        tasks.add(getServer().getScheduler().runTaskTimer(this, new AnchorEffects(this, store), effects, effects));
        long save = 20L * Math.max(1L, config.getLong("save-delay-seconds"));
        tasks.add(getServer().getScheduler().runTaskTimer(this, store::saveIfChanged, save, save));
        long cleanup = 20L * 60 * Math.max(1L, config.getLong("cleanup-minutes"));
        tasks.add(getServer().getScheduler().runTaskTimer(this, this::removeOrphans, cleanup, cleanup));
    }

    /** Retire les ancres dont le bloc a disparu. Seuls les chunks chargés sont examinés : ne charge aucun chunk. */
    private void removeOrphans() {
        List<Anchor> orphans = store.orphans(this::isForeign);
        for (Anchor anchor : orphans) store.remove(anchor.id());
        if (!orphans.isEmpty()) getLogger().info(orphans.size() + " ancre(s) dont le bloc a disparu retirée(s).");
    }

    // ------------------------------------------------------------------ îles

    boolean hasIslands() {
        return ssb;
    }

    /** Mode réseau actif (plusieurs serveurs hébergent des îles). */
    boolean isNetwork() {
        return hosts != null;
    }

    /** Île qui contient ce point, null sans SuperiorSkyblock2 ou hors de toute île. */
    Island islandAt(Location location) {
        return ssb && location.getWorld() != null ? SuperiorSkyblockAPI.getIslandAt(location) : null;
    }

    /**
     * Vrai si l'ancre est sur une île hébergée par un autre serveur : ses chunks ne sont pas à jour ici, ce qu'on y lit
     * ne prouve rien. Jamais vrai sans SHSkyBridge, ni pour une ancre hors de toute île.
     */
    boolean isForeign(Anchor anchor) {
        if (hosts == null || anchor.world() == null) return false;
        Island island = islandAt(anchor.location());
        return island != null && !hosts.isHostedHere(island.getUniqueId());
    }

    /** Peut poser une ancre ici : membre de l'île (ou permission bypass, ou serveur sans îles). */
    boolean canBuildAt(Player player, Location location) {
        if (!ssb || player.hasPermission(BYPASS_PERMISSION)) return true;
        Island island = islandAt(location);
        return island != null && island.isMember(SuperiorSkyblockAPI.getPlayer(player));
    }

    /** Peut ouvrir le menu de l'ancre : membre de son île. */
    boolean canManage(Player player, Anchor anchor) {
        return anchor.world() != null && canBuildAt(player, anchor.location());
    }

    /** Peut s'en servir : ancre ouverte aux visiteurs, ou membre de son île. */
    boolean canUse(Player player, Anchor anchor) {
        return !ssb || !anchor.isIslandOnly() || canManage(player, anchor);
    }

    /** Ancre sur laquelle le joueur se tient (bloc sous ses pieds, ou à ses pieds), null sinon. */
    Anchor anchorUnder(Player player) {
        Block feet = player.getLocation().getBlock();
        Block block = feet.getType() == Material.RESPAWN_ANCHOR ? feet : feet.getRelative(0, -1, 0);
        return block.getType() == Material.RESPAWN_ANCHOR ? store.at(block) : null;
    }

    Map<UUID, Long> lastTeleport() {
        return lastTeleport;
    }

    // ------------------------------------------------------------------ objet ancre

    ItemStack anchorItem(int amount) {
        ItemStack item = new ItemStack(Material.RESPAWN_ANCHOR, Math.max(1, amount));
        ItemMeta meta = item.getItemMeta();
        meta.itemName(component(config.getString("anchor.name")));
        meta.lore(components(config.getStringList("anchor.lore")));
        meta.setEnchantmentGlintOverride(true);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    /** Ancre de téléportation : marquée par le plugin, ou d'un format plus ancien (Solidité et description). */
    boolean isAnchorItem(ItemStack item) {
        if (item == null || item.getType() != Material.RESPAWN_ANCHOR || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(itemKey, PersistentDataType.BYTE) || isLegacyAnchorItem(item);
    }

    /** Ancre de téléportation d'un format plus ancien : Solidité et une description, sans la marque du plugin. */
    boolean isLegacyAnchorItem(ItemStack item) {
        if (item == null || item.getType() != Material.RESPAWN_ANCHOR || !item.hasItemMeta()) return false;
        ItemMeta meta = item.getItemMeta();
        return !meta.getPersistentDataContainer().has(itemKey, PersistentDataType.BYTE)
            && meta.hasEnchant(Enchantment.UNBREAKING) && meta.hasLore();
    }

    // ------------------------------------------------------------------ textes

    YamlConfiguration config() {
        return config;
    }

    /** Texte de messages.yml (celui du jar si la clé manque au fichier du serveur), null s'il n'existe pas. */
    String raw(String key) {
        return messages.getString(key);
    }

    List<String> rawList(String key) {
        return messages.getStringList(key);
    }

    /** Envoie un message de messages.yml dans le chat. Un message vide n'est pas envoyé. */
    void send(CommandSender to, String key, String... placeholders) {
        String text = raw(key);
        if (text == null || text.isEmpty()) return;
        to.sendMessage(LEGACY.deserialize(fill(text, placeholders)));
    }

    /** Envoie un message de messages.yml au-dessus de la barre d'objets. Un message vide n'est pas envoyé. */
    void actionBar(Player to, String key, String... placeholders) {
        String text = raw(key);
        if (text == null || text.isEmpty()) return;
        to.sendActionBar(LEGACY.deserialize(fill(text, placeholders)));
    }

    /** Nom de l'ancre, ou « Ancre x y z » (message unnamed) si elle n'en a pas. */
    String label(Anchor anchor) {
        if (anchor.name() != null) return anchor.name();
        return fill(Objects.requireNonNullElse(raw("unnamed"), "%x% %y% %z%"), coords(anchor));
    }

    static String[] coords(Anchor anchor) {
        return new String[]{"%x%", String.valueOf(anchor.x()), "%y%", String.valueOf(anchor.y()), "%z%", String.valueOf(anchor.z())};
    }

    /** Nom tapé par un joueur : sans codes de couleur, espaces resserrés, coupé à la longueur permise. */
    String cleanName(String typed) {
        String text = typed == null ? "" : typed;
        // « &&a1 » redonnerait « &1 » après un seul passage : on recommence jusqu'à ce qu'il n'y ait plus de code
        for (String before = null; !text.equals(before); ) {
            before = text;
            text = CODES.matcher(text).replaceAll("");
        }
        text = text.replaceAll("\\s+", " ").strip();
        int max = maxNameLength();
        return text.length() > max ? text.substring(0, max).strip() : text;
    }

    int maxNameLength() {
        return Math.clamp(config.getInt("names.max-length"), 1, 64);
    }

    /**
     * Remplace les placeholders (« %nom% », valeur, « %x% », valeur…) en un seul passage : un nom de joueur qui contient
     * « %x% » reste tel quel.
     */
    static String fill(String text, String... placeholders) {
        if (text == null || placeholders.length < 2 || text.indexOf('%') < 0) return text;
        Map<String, String> values = new HashMap<>();
        for (int i = 0; i + 1 < placeholders.length; i += 2) values.put(placeholders[i], placeholders[i + 1]);
        StringBuilder out = new StringBuilder(text.length() + 16);
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '%') {
                int end = text.indexOf('%', i + 1);
                if (end > 0) {
                    String value = values.get(text.substring(i, end + 1));
                    if (value != null) {
                        out.append(value);
                        i = end + 1;
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    /** Texte d'objet ou de menu : couleurs &, sans l'italique que le jeu met aux noms d'objets. */
    static Component component(String legacy) {
        return LEGACY.deserialize(legacy == null ? "" : legacy).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    static List<Component> components(List<String> lines) {
        List<Component> out = new ArrayList<>(lines.size());
        for (String line : lines) out.add(component(line));
        return out;
    }

    // ------------------------------------------------------------------ noms du jeu, sons, couleurs

    /** Bloc ou objet nommé à {@code path} dans config.yml, null si le nom est inconnu (signalé une fois). */
    Material material(String path) {
        return (Material) names.computeIfAbsent(path,
            p -> Optional.ofNullable(NomsJeu.materiau(config.getString(p), getLogger(), "config.yml " + p))).orElse(null);
    }

    /**
     * Objet d'un bouton de la couleur d'une paire : {@code path}.colored-material (« %teinture%_DYE »), ou {@code path}.material
     * sans couleur choisie.
     */
    Material material(String path, DyeColor color) {
        String pattern = color == null ? null : config.getString(path + ".colored-material");
        if (pattern == null || pattern.isBlank()) return material(path + ".material");
        String name = pattern.replace("%teinture%", color.name());
        Material material = (Material) names.computeIfAbsent(path + ".colored-material " + name,
            p -> Optional.ofNullable(NomsJeu.materiau(name, getLogger(), "config.yml " + p))).orElse(null);
        return material != null ? material : material(path + ".material");
    }

    /** Particule nommée à {@code path} dans config.yml, null si le nom est inconnu (signalé une fois). */
    Particle particle(String path) {
        return (Particle) names.computeIfAbsent(path,
            p -> Optional.ofNullable(NomsJeu.particule(config.getString(p), getLogger(), "config.yml " + p))).orElse(null);
    }

    /** Couleur choisie pour la paire, sinon celle de l'accès de l'ancre. */
    Particle.DustOptions dust(Anchor anchor) {
        DyeColor color = anchor.color();
        if (color != null) return dustColors.getOrDefault(color, dustPublic);
        return anchor.isIslandOnly() ? dustIsland : dustPublic;
    }

    /** Nom d'une couleur dans config.yml (colors.names), avec ses codes ; colors.none sans couleur choisie. */
    String colorName(DyeColor color) {
        return color == null ? config.getString("colors.none") : config.getString("colors.names." + color.name(), color.name());
    }

    /**
     * Son de config.yml entendu par ce seul joueur : ancien nom (ENTITY_PLAYER_LEVELUP) ou clé
     * (minecraft:entity.player.levelup). Son vide ou "none" : silence ; nom inconnu : silence, signalé une fois.
     */
    void playSound(Player player, String key) {
        playSound(player, key, player.getLocation());
    }

    void playSound(Player player, String key, Location where) {
        ConfigurationSection section = config.getConfigurationSection("sounds." + key);
        if (section == null) return;
        String raw = section.getString("sound");
        if (raw == null || raw.isBlank() || raw.strip().equalsIgnoreCase("none")) return;
        Sound sound = (Sound) names.computeIfAbsent("sounds." + key + ".sound",
            p -> Optional.ofNullable(NomsJeu.son(raw, getLogger(), "config.yml " + p))).orElse(null);
        if (sound == null) return;
        player.playSound(where, sound, (float) section.getDouble("volume", 1.0), (float) section.getDouble("pitch", 1.0));
    }

    /** Couleur RRGGBB en hexadécimal (avec ou sans #) ; une valeur illisible garde la couleur d'origine. */
    private Color color(String path, Color fallback) {
        String raw = String.valueOf(config.getString(path)).strip();
        try {
            return Color.fromRGB(Integer.parseInt(raw.startsWith("#") ? raw.substring(1) : raw, 16));
        } catch (IllegalArgumentException e) {
            getLogger().warning("config.yml " + path + " : couleur illisible « " + raw + " » (attendu RRGGBB), couleur d'origine utilisée.");
            return fallback;
        }
    }

    private YamlConfiguration jarFile(String name) {
        YamlConfiguration yaml = new YamlConfiguration();
        try (var in = getResource(name)) {
            if (in != null) yaml.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().severe(name + " du jar illisible : " + detail(e));
        }
        return yaml;
    }

    /** Erreur de lecture sur une seule ligne, sans code couleur. */
    static String detail(Exception error) {
        String text = String.valueOf(error.getMessage()).replaceAll("[\\s&§]+", " ").trim();
        return text.length() > 200 ? text.substring(0, 200) + "..." : text;
    }
}
