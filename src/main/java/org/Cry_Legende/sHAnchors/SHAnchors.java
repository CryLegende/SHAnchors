package org.Cry_Legende.sHAnchors;

import com.bgsoftware.superiorskyblock.api.SuperiorSkyblockAPI;
import com.bgsoftware.superiorskyblock.api.island.Island;
import com.bgsoftware.superiorskyblock.api.wrappers.SuperiorPlayer;
import org.Cry_Legende.sHAnchors.network.IslandHosts;
import org.Cry_Legende.sHAnchors.network.SkyBridgeHosts;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.world.WorldLoadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.NumberConversions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.stream.Collectors;

public class SHAnchors extends JavaPlugin {
    private static SHAnchors instance;
    private FileConfiguration config;
    // Textes de messages.yml, remplacés d'un bloc par /shanchors reload
    private volatile YamlConfiguration messages = new YamlConfiguration();
    private final Map<UUID, TeleportAnchor> anchors = new HashMap<>();
    private final Map<UUID, UUID> linkedAnchors = new HashMap<>();
    private final Map<UUID, UUID> anchorSelectionMode = new HashMap<>();
    private final Map<UUID, Long> teleportCooldown = new HashMap<>();
    private final Map<ChunkKey, Set<UUID>> anchorsByChunk = new HashMap<>();
    // Entrées d'anchors.yml gardées telles quelles : monde pas encore chargé (PhantomWorlds) ou entrée illisible
    private final Map<String, Object> pendingAnchors = new LinkedHashMap<>();
    // Faux si anchors.yml existe mais n'a pas pu être lu : on ne le réécrit pas
    private boolean anchorsLoaded = true;
    // Écritures d'anchors.yml dans l'ordre des copies : une copie ancienne n'écrase jamais une plus récente
    private final Object saveLock = new Object();
    private long saveSequence;
    private long writtenSequence;

    // Particule des ancres liées (section particles), relue par /shanchors reload
    private Particle.DustOptions particlePublic = new Particle.DustOptions(Color.PURPLE, 1.0f);
    private Particle.DustOptions particleIslandOnly = new Particle.DustOptions(Color.RED, 1.0f);
    private double particleRadius = 16;
    // Noms de config.yml déjà résolus (blocs, sons, particules) : un nom inconnu n'est signalé qu'une fois par chargement
    private final Map<String, Optional<?>> names = new HashMap<>();

    private boolean ssbHookEnabled = false;
    // Non nul seulement avec SHSkyBridge (plusieurs serveurs se partagent les îles) : les ancres d'une île hébergée
    // ailleurs ne sont ni vérifiées ni retirées ici, et une liaison n'est jamais supprimée faute de pouvoir la vérifier
    private IslandHosts hosts;

    private static final String BYPASS_PERMISSION = "shanchors.bypass";

    @Override
    public void onEnable() {
        instance = this;
        try {
            config = FichierConfig.charger(this, "config.yml");
        } catch (IOException | InvalidConfigurationException e) {
            // Jamais réécrit : le fichier du serveur reste tel quel, les valeurs du jar servent en attendant
            getLogger().severe("config.yml illisible (" + detail(e) + "), valeurs du jar utilisées. Corrigez le fichier puis faites /shanchors reload.");
            config = jarConfig("config.yml");
        }
        applySettings();
        try {
            messages = readMessages(config);
        } catch (IOException | InvalidConfigurationException e) {
            // Jamais réécrit : le fichier du serveur reste tel quel, les textes du jar servent en attendant
            getLogger().severe("messages.yml illisible (" + detail(e) + "), textes du jar utilisés. Corrigez le fichier puis faites /shanchors reload.");
            messages = jarMessages();
        }

        if (Bukkit.getPluginManager().getPlugin("SuperiorSkyblock2") != null) {
            ssbHookEnabled = true;
            getLogger().info("SuperiorSkyblock2 détecté : hook activé.");
        } else {
            ssbHookEnabled = false;
            getLogger().info("SuperiorSkyblock2 non détecté : hook désactivé.");
        }

        enableNetwork();

        getServer().getPluginManager().registerEvents(new AnchorListener(this), this);
        AnchorCommand anchorCommand = new AnchorCommand(this);
        Objects.requireNonNull(getCommand("shanchors")).setExecutor(anchorCommand);
        getCommand("shanchors").setTabCompleter(anchorCommand);

        loadAnchors();
        cleanupOrphanedAnchorsLightweight();

        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (TeleportAnchor anchor : new ArrayList<>(anchors.values())) {
                World world = anchor.getLocation().getWorld();
                if (world == null) continue;

                Location loc = anchor.getLocation();
                if (!world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;
                if (!linkedAnchors.containsKey(anchor.getId())) continue;
                if (loc.getBlock().getType() != Material.RESPAWN_ANCHOR) continue;

                if (!world.getNearbyPlayers(loc, particleRadius, particleRadius, particleRadius).isEmpty()) {
                    Location particleLoc = loc.clone().add(0.5, 1.2, 0.5);
                    Particle.DustOptions dustOptions = anchor.isIslandOnly() ? particleIslandOnly : particlePublic;
                    world.spawnParticle(Particle.DUST, particleLoc, 1, 0, 0, 0, 0, dustOptions);
                }
            }
        }, 0L, Math.max(1L, config.getLong("particles.interval-ticks")));

        long cleanupIntervalTicks = 20L * 60 * Math.max(1L, config.getLong("autosave-minutes"));
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            cleanupOrphanedAnchorsLightweight();
            // Sauvegarde régulière : un arrêt brutal du serveur ne perd plus les ancres posées depuis le démarrage
            saveAnchors(true);
        }, cleanupIntervalTicks, cleanupIntervalTicks);
    }

    @Override
    public void onDisable() {
        saveAnchors(false);
        // Sécurité pour Plugman : nettoyage explicite
        HandlerList.unregisterAll(this);
        Bukkit.getScheduler().cancelTasks(this);
        instance = null;
    }

    public static SHAnchors getInstance() {
        return instance;
    }

    /**
     * Passe en mode réseau si SHSkyBridge est installé et 'reseau.actif' est vrai. Les classes qui touchent à SHSkyBridge
     * ne sont chargées qu'ici : sans lui, le plugin se comporte exactement comme avant.
     */
    private void enableNetwork() {
        if (!config.getBoolean("reseau.actif", true)) return;
        if (!ssbHookEnabled || !Bukkit.getPluginManager().isPluginEnabled("SHSkyBridge")) return;
        try {
            hosts = SkyBridgeHosts.open();
            getLogger().info("SHSkyBridge détecté : seules les ancres des îles hébergées ici sont vérifiées, aucune liaison n'est supprimée faute de pouvoir la vérifier.");
        } catch (Exception | LinkageError e) {
            hosts = null;
            getLogger().severe("SHSkyBridge présent mais inutilisable, fonctionnement d'un serveur seul : " + e);
        }
    }

    /** Mode réseau actif (plusieurs serveurs hébergent des îles). */
    public boolean isNetwork() {
        return hosts != null;
    }

    /**
     * Vrai si l'ancre est sur une île hébergée par un autre serveur : ses chunks ne sont pas à jour ici, ce qu'on y lit
     * ne prouve rien. Jamais vrai sans SHSkyBridge, ni pour une ancre hors de toute île.
     */
    public boolean isForeign(TeleportAnchor anchor) {
        if (hosts == null) return false;
        Island island = SuperiorSkyblockAPI.getIslandAt(anchor.getLocation());
        return island != null && !hosts.isHostedHere(island.getUniqueId());
    }

    /** Texte de messages.yml, couleurs appliquées. Les placeholders sont passés par paires : "%player%", "Steve". */
    public String message(String key, String... placeholders) {
        String text = messages.getString(key);
        if (text == null) text = key;
        for (int i = 0; i + 1 < placeholders.length; i += 2) {
            text = text.replace(placeholders[i], placeholders[i + 1]);
        }
        return ChatColor.translateAlternateColorCodes('&', text);
    }

    private YamlConfiguration jarMessages() {
        return jarConfig("messages.yml");
    }

    private YamlConfiguration jarConfig(String name) {
        try (Reader reader = new InputStreamReader(Objects.requireNonNull(getResource(name)), StandardCharsets.UTF_8)) {
            return YamlConfiguration.loadConfiguration(reader);
        } catch (IOException | RuntimeException e) {
            return new YamlConfiguration();
        }
    }

    /**
     * messages.yml du serveur, complété par les textes nouveaux du jar. S'il n'existe pas, il est créé à partir de la
     * section 'messages' de config.yml (textes du serveur conservés) puis de celles du jar ; cette section n'est plus lue
     * ensuite.
     */
    private YamlConfiguration readMessages(FileConfiguration source) throws IOException, InvalidConfigurationException {
        File file = new File(getDataFolder(), "messages.yml");
        YamlConfiguration defaults = jarMessages();
        if (!file.exists()) {
            ConfigurationSection legacy = source.getConfigurationSection("messages");
            YamlConfiguration created = new YamlConfiguration();
            created.options().setHeader(List.of(
                "Messages de SHAnchors. Couleurs avec &. Placeholders : %player%, %amount%, %status%, %commands%,",
                "%file%, %error%, %world%, %x%, %y%, %z%, %orientation%. Un message vide n'est pas envoyé."));
            for (String key : defaults.getKeys(true)) {
                if (defaults.isConfigurationSection(key)) continue;
                created.set(key, legacy != null && legacy.isString(key) ? legacy.getString(key) : defaults.getString(key));
            }
            if (legacy != null) {
                for (String key : legacy.getKeys(true)) {
                    if (legacy.isString(key) && !created.contains(key)) created.set(key, legacy.getString(key));
                }
            }
            getDataFolder().mkdirs();
            created.save(file);
        }
        return FichierConfig.charger(this, "messages.yml");
    }

    /**
     * Relit config.yml et messages.yml. Les deux sont lus avant d'être pris en compte : si l'un est illisible rien ne
     * change. anchors.yml (données) n'est jamais touché.
     *
     * @return null si tout est rechargé, sinon « fichier : erreur »
     */
    public String reloadFiles() {
        YamlConfiguration fresh;
        try {
            fresh = FichierConfig.charger(this, "config.yml");
        } catch (IOException e) {
            return "config.yml : " + detail(e);
        } catch (InvalidConfigurationException e) {
            return detail(e);
        }
        YamlConfiguration freshMessages;
        try {
            freshMessages = readMessages(fresh);
        } catch (IOException e) {
            return "messages.yml : " + detail(e);
        } catch (InvalidConfigurationException e) {
            return detail(e);
        }
        config = fresh;
        messages = freshMessages;
        applySettings();
        return null;
    }

    /** Réglages tirés de config.yml une fois par chargement : particule des ancres liées, noms à résoudre. */
    private void applySettings() {
        names.clear();
        float size = (float) config.getDouble("particles.size");
        particlePublic = new Particle.DustOptions(color("particles.color-public", Color.PURPLE), size);
        particleIslandOnly = new Particle.DustOptions(color("particles.color-island", Color.RED), size);
        particleRadius = config.getDouble("particles.radius");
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

    /** Bloc ou objet nommé à {@code path} dans config.yml, null si le nom est inconnu (signalé une fois). */
    public Material material(String path) {
        return (Material) names.computeIfAbsent(path,
            p -> Optional.ofNullable(NomsJeu.materiau(config.getString(p), getLogger(), "config.yml " + p))).orElse(null);
    }

    /** Particule nommée à {@code path} dans config.yml, null si le nom est inconnu (signalé une fois). */
    public Particle particle(String path) {
        return (Particle) names.computeIfAbsent(path,
            p -> Optional.ofNullable(NomsJeu.particule(config.getString(p), getLogger(), "config.yml " + p))).orElse(null);
    }

    /** Erreur de lecture sur une seule ligne, sans code couleur. */
    private static String detail(Exception error) {
        String text = String.valueOf(error.getMessage()).replaceAll("[\s&§]+", " ").trim();
        return text.length() > 200 ? text.substring(0, 200) + "..." : text;
    }

    public FileConfiguration getPluginConfig() {
        return config;
    }

    // --- ACCESSEURS POUR LES CLASSES EXTERNES ---
    public Map<UUID, TeleportAnchor> getAnchors() {
        return anchors;
    }

    public Map<UUID, UUID> getLinkedAnchors() {
        return linkedAnchors;
    }

    public Map<UUID, UUID> getAnchorSelectionMode() {
        return anchorSelectionMode;
    }

    public Map<UUID, Long> getTeleportCooldown() {
        return teleportCooldown;
    }

    public Map<ChunkKey, Set<UUID>> getAnchorsByChunk() {
        return anchorsByChunk;
    }

    public boolean isSsbHookEnabled() {
        return ssbHookEnabled;
    }

    public static String getBypassPermission() {
        return BYPASS_PERMISSION;
    }

    public void addAnchorToChunkMap(TeleportAnchor anchor) {
        anchorsByChunk.computeIfAbsent(ChunkKey.of(anchor.getLocation()), k -> new HashSet<>()).add(anchor.getId());
    }

    public void removeAnchorFromChunkMap(TeleportAnchor anchor) {
        ChunkKey chunk = ChunkKey.of(anchor.getLocation());
        Set<UUID> chunkAnchors = anchorsByChunk.get(chunk);
        if (chunkAnchors != null) {
            chunkAnchors.remove(anchor.getId());
            if (chunkAnchors.isEmpty()) {
                anchorsByChunk.remove(chunk);
            }
        }
    }

    public boolean isPendingAnchor(UUID id) {
        return pendingAnchors.containsKey(id.toString());
    }

    public ItemStack createAnchorItem(int amount) {
        ItemStack item = new ItemStack(Material.RESPAWN_ANCHOR, amount);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(ChatColor.translateAlternateColorCodes('&', config.getString("anchor.name")));
            List<String> lore = config.getStringList("anchor.lore");
            lore = lore.stream().map(line -> ChatColor.translateAlternateColorCodes('&', line)).collect(Collectors.toList());
            meta.setLore(lore);
            meta.addEnchant(Enchantment.UNBREAKING, 1, true);
            meta.addItemFlags(ItemFlag.HIDE_ENCHANTS);
            item.setItemMeta(meta);
        }
        return item;
    }

    public boolean isAnchorItem(ItemStack item) {
        if (item == null || item.getType() != Material.RESPAWN_ANCHOR) return false;
        ItemMeta meta = item.getItemMeta();
        return meta != null && meta.hasEnchant(Enchantment.UNBREAKING) && meta.hasLore();
    }

    public void openAnchorGui(Player player, TeleportAnchor anchor) {
        String guiTitle = ChatColor.translateAlternateColorCodes('&', config.getString("gui.title", "&8Gestion de l'Ancre"));
        int rows = Math.clamp(config.getInt("gui.rows"), 1, 6);
        Inventory gui = Bukkit.createInventory(new AnchorInventoryHolder(anchor), rows * 9, guiTitle);

        UUID linkedId = linkedAnchors.get(anchor.getId());

        String linkBtnKey = linkedId != null ? "gui.unlink-item" : "gui.link-item";
        Material linkBtnMaterial = material(linkBtnKey + ".material");
        if (linkBtnMaterial != null) {
            ItemStack linkBtnItem = createGuiItem(linkBtnMaterial, config.getString(linkBtnKey + ".name"), config.getStringList(linkBtnKey + ".lore"));
            gui.setItem(config.getInt("gui.slots.link", 15), linkBtnItem);
        }

        if (linkedId != null) {
            TeleportAnchor linkedAnchor = anchors.get(linkedId);
            Material matLinked = material("gui.linked-anchor-item.material");
            if (linkedAnchor != null && matLinked != null) {
                Location loc = linkedAnchor.getLocation();
                ItemStack linkedItem = createGuiItem(matLinked,
                    config.getString("gui.linked-anchor-item.name"),
                    config.getStringList("gui.linked-anchor-item.lore"),
                    "%x%", String.valueOf(loc.getBlockX()),
                    "%y%", String.valueOf(loc.getBlockY()),
                    "%z%", String.valueOf(loc.getBlockZ())
                );
                gui.setItem(config.getInt("gui.slots.linked", 13), linkedItem);
            }
        }

        if (ssbHookEnabled) {
            String accessBtnKey = anchor.isIslandOnly() ? "gui.access-public-item" : "gui.access-island-item";
            Material accessBtnMaterial = material(accessBtnKey + ".material");
            if (accessBtnMaterial != null) {
                ItemStack accessBtnItem = createGuiItem(accessBtnMaterial, config.getString(accessBtnKey + ".name"), config.getStringList(accessBtnKey + ".lore"));
                gui.setItem(config.getInt("gui.slots.access", 11), accessBtnItem);
            }
        }

        String orientName = config.getString("gui.orientation-item.states." + anchor.getOrientation().name(), anchor.getOrientation().name());
        Material orientMat = material("gui.orientation-item.material");
        if (orientMat != null) {
            ItemStack orientItem = createGuiItem(orientMat,
                config.getString("gui.orientation-item.name"),
                config.getStringList("gui.orientation-item.lore"),
                "%orientation%", orientName);
            gui.setItem(config.getInt("gui.slots.orientation", 17), orientItem);
        }

        Material fillerMat = material("gui.filler-item.material");
        if (fillerMat != null) {
            ItemStack fillerItem = createGuiItem(fillerMat, config.getString("gui.filler-item.name"), Collections.emptyList());
            for (int i = 0; i < gui.getSize(); i++) {
                if (gui.getItem(i) == null) {
                    gui.setItem(i, fillerItem);
                }
            }
        }

        player.openInventory(gui);
    }

    private ItemStack createGuiItem(Material material, String name, List<String> lore, String... replacements) {
        ItemStack item = new ItemStack(material, 1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(ChatColor.translateAlternateColorCodes('&', name));
            List<String> finalLore = new ArrayList<>();
            for (String line : lore) {
                String tempLine = line;
                for (int i = 0; i < replacements.length; i += 2) {
                    tempLine = tempLine.replace(replacements[i], replacements[i + 1]);
                }
                finalLore.add(ChatColor.translateAlternateColorCodes('&', tempLine));
            }
            meta.setLore(finalLore);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        return item;
    }

    public TeleportAnchor getAnchorAt(Location location) {
        Set<UUID> chunkAnchors = anchorsByChunk.get(ChunkKey.of(location));
        if (chunkAnchors == null) return null;

        for (UUID anchorId : chunkAnchors) {
            TeleportAnchor anchor = anchors.get(anchorId);
            if (anchor != null && anchor.getLocation().equals(location)) {
                if (location.getBlock().getType() != Material.RESPAWN_ANCHOR) {
                    cleanupInvalidAnchor(anchor);
                    return null;
                }
                return anchor;
            }
        }
        return null;
    }

    private void cleanupInvalidAnchor(TeleportAnchor anchor) {
        anchors.remove(anchor.getId());
        removeAnchorFromChunkMap(anchor);
        UUID linkedId = linkedAnchors.remove(anchor.getId());
        if (linkedId != null) {
            linkedAnchors.remove(linkedId);
        }
    }

    private enum Resolution {OK, WORLD_MISSING, INVALID}

    /**
     * Lecture brute d'anchors.yml (sans désérialiser les Location) : un emplacement dont le monde n'est pas
     * encore chargé est gardé en attente et réécrit tel quel, au lieu d'être perdu à la sauvegarde suivante.
     */
    private void loadAnchors() {
        File file = new File(getDataFolder(), "anchors.yml");
        if (!file.exists()) return;
        Object parsed;
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            parsed = new Yaml(new SafeConstructor(new LoaderOptions())).load(reader);
        } catch (IOException | RuntimeException e) {
            anchorsLoaded = false;
            getLogger().severe("anchors.yml illisible, les ancres ne seront pas sauvegardées pour ne pas l'écraser : " + e.getMessage());
            return;
        }
        if (!(parsed instanceof Map<?, ?> root)) return;
        for (Map.Entry<?, ?> entry : root.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Resolution result = resolveAnchor(key, entry.getValue());
            if (result == Resolution.OK) continue;
            pendingAnchors.put(key, entry.getValue());
            if (result == Resolution.INVALID) {
                getLogger().warning("Ancre " + key + " illisible : entrée conservée telle quelle dans anchors.yml.");
            }
        }
        if (!pendingAnchors.isEmpty()) {
            getLogger().info(pendingAnchors.size() + " ancre(s) en attente (monde pas encore chargé ou entrée illisible).");
        }
    }

    private static World worldOf(Map<?, ?> location) {
        Object worldKey = location.get("world_key");
        if (worldKey != null) {
            NamespacedKey namespaced = NamespacedKey.fromString(String.valueOf(worldKey));
            return namespaced == null ? null : Bukkit.getWorld(namespaced);
        }
        Object name = location.get("world");
        return name == null ? null : Bukkit.getWorld(String.valueOf(name));
    }

    private Resolution resolveAnchor(String key, Object rawEntry) {
        try {
            UUID id = UUID.fromString(key);
            if (!(rawEntry instanceof Map<?, ?> raw) || !(raw.get("location") instanceof Map<?, ?> loc)) {
                return Resolution.INVALID;
            }
            Object linkedRaw = raw.get("linked");
            UUID linkedId = linkedRaw == null ? null : UUID.fromString(String.valueOf(linkedRaw));
            World world = worldOf(loc);
            if (world == null) return Resolution.WORLD_MISSING;
            Location location = new Location(world, NumberConversions.toDouble(loc.get("x")),
                NumberConversions.toDouble(loc.get("y")), NumberConversions.toDouble(loc.get("z")),
                NumberConversions.toFloat(loc.get("yaw")), NumberConversions.toFloat(loc.get("pitch")));
            boolean islandOnly = raw.get("islandOnly") instanceof Boolean b && b;
            AnchorOrientation orientation;
            try {
                orientation = AnchorOrientation.valueOf(String.valueOf(raw.get("orientation") == null ? "DEFAULT" : raw.get("orientation")));
            } catch (IllegalArgumentException e) {
                orientation = AnchorOrientation.DEFAULT;
            }
            TeleportAnchor anchor = new TeleportAnchor(id, location, islandOnly, orientation);
            anchors.put(id, anchor);
            addAnchorToChunkMap(anchor);
            if (linkedId != null) {
                linkedAnchors.put(id, linkedId);
            }
            return Resolution.OK;
        } catch (RuntimeException e) {
            return Resolution.INVALID;
        }
    }

    /**
     * Appelé quand un monde se charge : les ancres en attente dans ce monde deviennent actives.
     */
    public void resolvePendingAnchors() {
        if (pendingAnchors.isEmpty()) return;
        int resolved = 0;
        for (Iterator<Map.Entry<String, Object>> it = pendingAnchors.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Object> entry = it.next();
            if (resolveAnchor(entry.getKey(), entry.getValue()) == Resolution.OK) {
                it.remove();
                resolved++;
            }
        }
        if (resolved > 0) {
            getLogger().info(resolved + " ancre(s) en attente activée(s) avec le chargement de leur monde.");
        }
    }

    /**
     * Copie les ancres sur le thread principal (rapide) ; la mise en YAML et l'écriture d'anchors.yml se font
     * hors du thread principal quand {@code async} est vrai. Le YAML de toutes les ancres coûtait 7 à 42 ms de tick.
     */
    private void saveAnchors(boolean async) {
        if (!anchorsLoaded) return;
        List<AnchorSnapshot> snapshot = new ArrayList<>(anchors.size());
        for (Map.Entry<UUID, TeleportAnchor> entry : anchors.entrySet()) {
            TeleportAnchor anchor = entry.getValue();
            UUID linkedId = linkedAnchors.get(anchor.getId());
            snapshot.add(new AnchorSnapshot(entry.getKey().toString(), anchor.getLocation().clone(), anchor.isIslandOnly(),
                anchor.getOrientation().name(), linkedId == null ? null : linkedId.toString()));
        }
        Map<String, Object> pending = new LinkedHashMap<>(pendingAnchors);
        long sequence = ++saveSequence;
        if (async) {
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> writeAnchors(snapshot, pending, sequence));
        } else {
            writeAnchors(snapshot, pending, sequence);
        }
    }

    private record AnchorSnapshot(String key, Location location, boolean islandOnly, String orientation, String linked) {
    }

    private void writeAnchors(List<AnchorSnapshot> snapshot, Map<String, Object> pending, long sequence) {
        synchronized (saveLock) {
            // Une copie plus récente a déjà été écrite (sauvegarde de l'arrêt pendant une sauvegarde régulière)
            if (sequence < writtenSequence) return;
            writtenSequence = sequence;
            YamlConfiguration yaml = new YamlConfiguration();
            for (AnchorSnapshot anchor : snapshot) {
                yaml.set(anchor.key() + ".location", anchor.location());
                yaml.set(anchor.key() + ".islandOnly", anchor.islandOnly());
                yaml.set(anchor.key() + ".orientation", anchor.orientation());
                if (anchor.linked() != null) {
                    yaml.set(anchor.key() + ".linked", anchor.linked());
                }
            }
            pending.forEach(yaml::set);
            // Fichier temporaire puis remplacement : un arrêt pendant l'écriture ne laisse pas un anchors.yml tronqué
            File target = new File(getDataFolder(), "anchors.yml");
            File temp = new File(getDataFolder(), "anchors.yml.tmp");
            try {
                yaml.save(temp);
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                getLogger().severe("Impossible de sauvegarder les ancres dans anchors.yml: " + e.getMessage());
            }
        }
    }

    /**
     * Retire les ancres dont le bloc a disparu. Seuls les chunks chargés sont examinés : ne charge aucun chunk.
     */
    private void cleanupOrphanedAnchorsLightweight() {
        int cleanedCount = 0;
        for (TeleportAnchor anchor : new ArrayList<>(anchors.values())) {
            Location loc = anchor.getLocation();
            World world = loc.getWorld();
            if (world == null || !world.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) continue;
            // Chunk d'une île hébergée ailleurs, chargé ici par hasard : son contenu n'est pas celui de l'île
            if (isForeign(anchor)) continue;
            if (loc.getBlock().getType() != Material.RESPAWN_ANCHOR) {
                cleanupInvalidAnchor(anchor);
                cleanedCount++;
            }
        }
        if (cleanedCount > 0) {
            getLogger().info("Nettoyage léger terminé. " + cleanedCount + " ancre(s) orpheline(s) supprimée(s).");
        }
    }

    public void playSound(Player player, String configKey) {
        playSound(player, configKey, player.getLocation());
    }

    /**
     * Son de config.yml entendu par ce seul joueur : ancien nom (ENTITY_PLAYER_LEVELUP) ou clé
     * (minecraft:entity.player.levelup). Son vide ou "none" : silence ; nom inconnu : silence, signalé une fois.
     */
    public void playSound(Player player, String configKey, Location where) {
        ConfigurationSection sec = config.getConfigurationSection(configKey);
        if (sec == null) return;
        String raw = sec.getString("sound");
        if (raw == null || raw.isBlank() || raw.trim().equalsIgnoreCase("none")) return;
        Sound sound = (Sound) names.computeIfAbsent(configKey + ".sound",
            p -> Optional.ofNullable(NomsJeu.son(raw, getLogger(), "config.yml " + p))).orElse(null);
        if (sound == null) return;
        float volume = (float) sec.getDouble("volume", 1.0);
        float pitch = (float) sec.getDouble("pitch", 1.0);
        player.playSound(where, sound, volume, pitch);
    }
}

// -----------------------------------------------------------
// CLASSES DÉPLACÉES EN DEHORS DE LA CLASSE PRINCIPALE
// POUR ÉVITER LES ERREURS LORS DU RELOAD PLUGMAN
// -----------------------------------------------------------

class AnchorCommand implements TabExecutor {
    static final String GIVE_PERMISSION = "shanchors.admin.give";
    static final String RELOAD_PERMISSION = "shanchors.admin.reload";
    static final String INFO_PERMISSION = "shanchors.admin.info";

    private final SHAnchors plugin;

    public AnchorCommand(SHAnchors plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "give" -> give(sender, args);
            case "reload" -> reload(sender);
            case "info" -> info(sender);
            default -> usage(sender);
        }
        return true;
    }

    private boolean allowed(CommandSender sender, String permission) {
        if (sender.hasPermission(permission)) return true;
        sender.sendMessage(plugin.message("no-permission"));
        return false;
    }

    private void usage(CommandSender sender) {
        List<String> commands = allowedCommands(sender);
        if (commands.isEmpty()) {
            sender.sendMessage(plugin.message("no-permission"));
            return;
        }
        sender.sendMessage(plugin.message("admin-usage", "%commands%", String.join("|", commands)));
    }

    private List<String> allowedCommands(CommandSender sender) {
        List<String> commands = new ArrayList<>();
        if (sender.hasPermission(GIVE_PERMISSION)) commands.add("give");
        if (sender.hasPermission(RELOAD_PERMISSION)) commands.add("reload");
        if (sender.hasPermission(INFO_PERMISSION) && sender instanceof Player) commands.add("info");
        return commands;
    }

    private void give(CommandSender sender, String[] args) {
        if (!allowed(sender, GIVE_PERMISSION)) return;
        if (args.length < 2) {
            sender.sendMessage(plugin.message("specify-player"));
            return;
        }
        Player target = Bukkit.getPlayer(args[1]);
        if (target == null) {
            sender.sendMessage(plugin.message("player-not-found"));
            return;
        }
        int amount = 1;
        if (args.length >= 3) {
            try {
                amount = Integer.parseInt(args[2]);
            } catch (NumberFormatException e) {
                sender.sendMessage(plugin.message("invalid-amount"));
                return;
            }
        }
        target.getInventory().addItem(plugin.createAnchorItem(amount));
        sender.sendMessage(plugin.message("anchor-given", "%player%", target.getName(), "%amount%", String.valueOf(amount)));
    }

    private void reload(CommandSender sender) {
        if (!allowed(sender, RELOAD_PERMISSION)) return;
        String error = plugin.reloadFiles();
        if (error != null) {
            plugin.getLogger().warning(error + ". Rechargement annulé, ancienne configuration conservée.");
            sender.sendMessage(plugin.message("reload-error", "%error%", error));
            return;
        }
        sender.sendMessage(plugin.message("reload-done"));
    }

    /** Ancre regardée par le joueur : position, accès, orientation et liaison. */
    private void info(CommandSender sender) {
        if (!allowed(sender, INFO_PERMISSION)) return;
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.message("player-only"));
            return;
        }
        Block block = player.getTargetBlockExact(5);
        TeleportAnchor anchor = block == null ? null : plugin.getAnchorAt(block.getLocation());
        if (anchor == null) {
            player.sendMessage(plugin.message("info-none"));
            return;
        }
        player.sendMessage(plugin.message("info-header"));
        player.sendMessage(plugin.message("info-position", place(anchor.getLocation())));
        player.sendMessage(plugin.message("info-access", "%status%",
            plugin.message(anchor.isIslandOnly() ? "status-island" : "status-public")));
        String orientation = plugin.getPluginConfig().getString("gui.orientation-item.states." + anchor.getOrientation().name(),
            anchor.getOrientation().name());
        player.sendMessage(plugin.message("info-orientation", "%orientation%", ChatColor.translateAlternateColorCodes('&', orientation)));
        UUID linkedId = plugin.getLinkedAnchors().get(anchor.getId());
        TeleportAnchor destination = linkedId == null ? null : plugin.getAnchors().get(linkedId);
        if (linkedId == null) {
            player.sendMessage(plugin.message("info-link-none"));
        } else if (destination != null) {
            player.sendMessage(plugin.message("info-link", place(destination.getLocation())));
        } else if (plugin.isPendingAnchor(linkedId)) {
            player.sendMessage(plugin.message("info-link-pending"));
        } else {
            player.sendMessage(plugin.message("info-link-unknown"));
        }
        if (plugin.isForeign(anchor)) {
            player.sendMessage(plugin.message("info-foreign"));
        }
    }

    private static String[] place(Location location) {
        World world = location.getWorld();
        return new String[]{"%world%", world == null ? "?" : world.getName(),
            "%x%", String.valueOf(location.getBlockX()), "%y%", String.valueOf(location.getBlockY()), "%z%", String.valueOf(location.getBlockZ())};
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String start = args[0].toLowerCase(Locale.ROOT);
            return allowedCommands(sender).stream().filter(option -> option.startsWith(start)).toList();
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("give") && sender.hasPermission(GIVE_PERMISSION)) {
            String start = args[1].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(start)).toList();
        }
        return List.of();
    }
}

class AnchorListener implements Listener {
    private final SHAnchors plugin;

    public AnchorListener(SHAnchors plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onWorldLoad(WorldLoadEvent event) {
        plugin.resolvePendingAnchors();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        plugin.getTeleportCooldown().remove(event.getPlayer().getUniqueId());
        plugin.getAnchorSelectionMode().remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onBlockPlace(BlockPlaceEvent event) {
        ItemStack item = event.getItemInHand();
        if (!plugin.isAnchorItem(item)) return;

        Player player = event.getPlayer();
        Location loc = event.getBlockPlaced().getLocation();
        FileConfiguration config = plugin.getPluginConfig();

        if (plugin.isSsbHookEnabled() && !player.hasPermission(SHAnchors.getBypassPermission())) {
            Island island = SuperiorSkyblockAPI.getIslandAt(loc);
            SuperiorPlayer sPlayer = SuperiorSkyblockAPI.getPlayer(player);
            if (island == null || !island.isMember(sPlayer)) {
                player.sendMessage(plugin.message("not-on-island"));
                event.setCancelled(true);
                return;
            }
        }
        if (event.isCancelled()) return;

        TeleportAnchor anchor = new TeleportAnchor(loc);
        plugin.getAnchors().put(anchor.getId(), anchor);
        plugin.addAnchorToChunkMap(anchor);
        player.sendMessage(plugin.message("anchor-placed"));
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (event.getPlayer().isSneaking()) return;
        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.RESPAWN_ANCHOR) return;
        TeleportAnchor anchor = plugin.getAnchorAt(block.getLocation());
        if (anchor == null) return;
        Player player = event.getPlayer();
        FileConfiguration config = plugin.getPluginConfig();

        if (plugin.isSsbHookEnabled() && !player.hasPermission(SHAnchors.getBypassPermission())) {
            Island island = SuperiorSkyblockAPI.getIslandAt(anchor.getLocation());
            SuperiorPlayer sPlayer = SuperiorSkyblockAPI.getPlayer(player);
            if (island == null || !island.isMember(sPlayer)) {
                event.setCancelled(true);
                return;
            }
        }
        if (event.useInteractedBlock() == Event.Result.DENY) return;

        if (plugin.getAnchorSelectionMode().containsKey(player.getUniqueId())) {
            UUID firstAnchorId = plugin.getAnchorSelectionMode().get(player.getUniqueId());
            if (firstAnchorId.equals(anchor.getId())) {
                player.sendMessage(plugin.message("cant-link-same"));
                return;
            }
            if (plugin.getLinkedAnchors().containsKey(firstAnchorId) || plugin.getLinkedAnchors().containsKey(anchor.getId())) {
                player.sendMessage(plugin.message("already-linked"));
                plugin.getAnchorSelectionMode().remove(player.getUniqueId());
                return;
            }
            plugin.getLinkedAnchors().put(firstAnchorId, anchor.getId());
            plugin.getLinkedAnchors().put(anchor.getId(), firstAnchorId);
            player.sendMessage(plugin.message("anchor-linked"));
            plugin.playSound(player, "sounds.link-performed");
            plugin.getAnchorSelectionMode().remove(player.getUniqueId());
            event.setCancelled(true);
            return;
        }

        event.setCancelled(true);
        plugin.openAnchorGui(player, anchor);
    }

    @EventHandler
    public void onPlayerToggleSneak(PlayerToggleSneakEvent event) {
        if (!event.isSneaking()) return;
        Player player = event.getPlayer();
        Location loc = player.getLocation();
        TeleportAnchor originAnchor;
        Block blockAtFeet = loc.getBlock();
        Block blockBelow = loc.clone().subtract(0, 1, 0).getBlock();

        if (blockAtFeet.getType() == Material.RESPAWN_ANCHOR) {
            originAnchor = plugin.getAnchorAt(blockAtFeet.getLocation());
        } else if (blockBelow.getType() == Material.RESPAWN_ANCHOR) {
            originAnchor = plugin.getAnchorAt(blockBelow.getLocation());
        } else {
            return;
        }
        if (originAnchor == null) return;

        FileConfiguration config = plugin.getPluginConfig();

        if (plugin.isSsbHookEnabled() && originAnchor.isIslandOnly() && !player.hasPermission(SHAnchors.getBypassPermission())) {
            Island island = SuperiorSkyblockAPI.getIslandAt(originAnchor.getLocation());
            SuperiorPlayer sPlayer = SuperiorSkyblockAPI.getPlayer(player);
            if (island == null || !island.isMember(sPlayer)) {
                player.sendMessage(plugin.message("cannot-use-restricted-anchor"));
                return;
            }
        }

        UUID linkedId = plugin.getLinkedAnchors().get(originAnchor.getId());
        if (linkedId == null) return;

        TeleportAnchor destAnchor = plugin.getAnchors().get(linkedId);
        if (destAnchor == null) {
            // Destination dans un monde pas encore chargé : on garde la liaison. Avec plusieurs serveurs, une
            // destination inconnue ici est sur un autre serveur : la liaison reste aussi
            if (!plugin.isPendingAnchor(linkedId) && !plugin.isNetwork()) {
                plugin.getLinkedAnchors().remove(originAnchor.getId());
            }
            return;
        }

        // Une destination sur une île hébergée ailleurs n'est pas vérifiée (ses chunks ne sont pas à jour ici, les lire
        // les chargerait pour rien) : SHSkyBridge envoie le joueur sur le serveur de l'île
        boolean destinationChecked = !plugin.isForeign(destAnchor);
        if (originAnchor.getLocation().getBlock().getType() != Material.RESPAWN_ANCHOR ||
            (destinationChecked && destAnchor.getLocation().getBlock().getType() != Material.RESPAWN_ANCHOR)) {
            plugin.getLinkedAnchors().remove(originAnchor.getId());
            return;
        }

        long now = System.currentTimeMillis();
        long delay = config.getLong("teleport.delay-ms", 500);
        if (plugin.getTeleportCooldown().containsKey(player.getUniqueId())) {
            long lastTp = plugin.getTeleportCooldown().get(player.getUniqueId());
            if (now - lastTp < delay) return;
        }
        plugin.getTeleportCooldown().put(player.getUniqueId(), now);

        Location destLoc = destAnchor.getLocation();
        World destWorld = destLoc.getWorld();
        if (destWorld == null) return;

        Location safeLoc = destLoc.clone().add(0.5, 1.05, 0.5);
        if (destAnchor.getOrientation() == AnchorOrientation.DEFAULT) {
            safeLoc.setYaw(player.getLocation().getYaw());
            safeLoc.setPitch(player.getLocation().getPitch());
        } else {
            safeLoc.setYaw(destAnchor.getOrientation().getYaw());
            safeLoc.setPitch(0f);
        }

        playTeleportEffects(player, player.getLocation());
        player.teleportAsync(safeLoc).thenAccept(success -> {
            if (success) {
                playTeleportEffects(player, player.getLocation());
                player.sendMessage(plugin.message("teleported"));
            } else if (destinationChecked) {
                // Vers une île d'un autre serveur, SHSkyBridge annule la téléportation et envoie le joueur : pas un échec
                player.sendMessage(plugin.message("teleport-failed"));
                plugin.getTeleportCooldown().remove(player.getUniqueId());
            }
        });
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        FileConfiguration config = plugin.getPluginConfig();
        if (!(event.getInventory().getHolder() instanceof AnchorInventoryHolder holder)) return;
        event.setCancelled(true);
        TeleportAnchor guiAnchor = holder.getAnchor();
        if (!(event.getWhoClicked() instanceof Player)) return;

        Player player = (Player) event.getWhoClicked();
        ItemStack clicked = event.getCurrentItem();
        if (clicked == null || clicked.getType() == Material.AIR) return;

        Material linkMat = plugin.material("gui.link-item.material");
        Material unlinkMat = plugin.material("gui.unlink-item.material");
        Material accessPublicMat = plugin.material("gui.access-public-item.material");
        Material accessIslandMat = plugin.material("gui.access-island-item.material");
        Material orientationMat = plugin.material("gui.orientation-item.material");

        if (clicked.getType() == linkMat) {
            plugin.getAnchorSelectionMode().put(player.getUniqueId(), guiAnchor.getId());
            player.sendMessage(plugin.message("link-start"));
            player.closeInventory();
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (plugin.getAnchorSelectionMode().remove(player.getUniqueId()) != null) {
                    player.sendMessage(plugin.message("link-expired"));
                    plugin.playSound(player, "sounds.link-expired");
                }
            }, 20L * Math.max(1L, config.getLong("link-timeout-seconds")));

        } else if (clicked.getType() == unlinkMat) {
            UUID linkedId = plugin.getLinkedAnchors().get(guiAnchor.getId());
            if (linkedId != null) {
                plugin.getLinkedAnchors().remove(linkedId);
                plugin.getLinkedAnchors().remove(guiAnchor.getId());
                player.sendMessage(plugin.message("anchor-unlinked"));
                plugin.playSound(player, "sounds.link-deleted");
            } else {
                player.sendMessage(plugin.message("not-linked"));
            }
            player.closeInventory();

        } else if (plugin.isSsbHookEnabled() && (clicked.getType() == accessPublicMat || clicked.getType() == accessIslandMat)) {
            guiAnchor.setIslandOnly(!guiAnchor.isIslandOnly());
            String status = plugin.message(guiAnchor.isIslandOnly() ? "status-island" : "status-public");
            player.sendMessage(plugin.message("anchor-access-changed", "%status%", status));
            plugin.playSound(player, "sounds.toggle-access");
            plugin.openAnchorGui(player, guiAnchor);

        } else if (clicked.getType() == orientationMat) {
            guiAnchor.setOrientation(guiAnchor.getOrientation().next());
            plugin.playSound(player, "sounds.toggle-access");
            plugin.openAnchorGui(player, guiAnchor);
        }
    }

    @EventHandler
    public void onInventoryDrag(InventoryDragEvent event) {
        // Glisser des objets sur le menu les y laisserait : ils disparaîtraient à la fermeture
        if (event.getInventory().getHolder() instanceof AnchorInventoryHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onBlockBreak(BlockBreakEvent event) {
        if (event.isCancelled()) return;
        Block block = event.getBlock();
        if (block.getType() != Material.RESPAWN_ANCHOR) return;
        TeleportAnchor anchor = plugin.getAnchorAt(block.getLocation());
        if (anchor != null) {
            block.getWorld().dropItemNaturally(block.getLocation(), plugin.createAnchorItem(1));
            UUID linkedId = plugin.getLinkedAnchors().get(anchor.getId());
            if (linkedId != null) {
                plugin.getLinkedAnchors().remove(linkedId);
                plugin.getLinkedAnchors().remove(anchor.getId());
            }
            plugin.getAnchors().remove(anchor.getId());
            plugin.removeAnchorFromChunkMap(anchor);
            event.setDropItems(false);
            Player breaker = event.getPlayer();
            FileConfiguration config = plugin.getPluginConfig();
            if (breaker != null)
                breaker.sendMessage(plugin.message("anchor-broken"));
        }
    }

    private void playTeleportEffects(Player player, Location location) {
        World world = location.getWorld();
        if (world != null) {
            Particle particle = plugin.particle("teleport.particle");
            // Une particule qui demande des données (couleur, bloc…) n'a rien pour s'afficher ici
            if (particle != null && particle.getDataType() == Void.class) {
                world.spawnParticle(particle, location.clone().add(0, 0.5, 0),
                    plugin.getPluginConfig().getInt("teleport.particle-amount"), 0.5, 0.5, 0.5, 0.5);
            }
            plugin.playSound(player, "sounds.teleport", location);
        }
    }
}

record ChunkKey(UUID world, int x, int z) {
    static ChunkKey of(Location location) {
        return new ChunkKey(location.getWorld().getUID(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }
}

class TeleportAnchor {
    private final UUID id;
    private final Location location;
    private boolean islandOnly;
    private AnchorOrientation orientation;

    public TeleportAnchor(Location location) {
        this.id = UUID.randomUUID();
        this.location = location;
        this.islandOnly = false;
        this.orientation = AnchorOrientation.DEFAULT;
    }

    public TeleportAnchor(UUID id, Location location, boolean islandOnly, AnchorOrientation orientation) {
        this.id = id;
        this.location = location;
        this.islandOnly = islandOnly;
        this.orientation = orientation != null ? orientation : AnchorOrientation.DEFAULT;
    }

    public UUID getId() {
        return id;
    }

    public Location getLocation() {
        return location;
    }

    public boolean isIslandOnly() {
        return islandOnly;
    }

    public void setIslandOnly(boolean islandOnly) {
        this.islandOnly = islandOnly;
    }

    public AnchorOrientation getOrientation() {
        return orientation;
    }

    public void setOrientation(AnchorOrientation orientation) {
        this.orientation = orientation;
    }
}

class AnchorInventoryHolder implements InventoryHolder {
    private final TeleportAnchor anchor;

    public AnchorInventoryHolder(TeleportAnchor anchor) {
        this.anchor = anchor;
    }

    public TeleportAnchor getAnchor() {
        return anchor;
    }

    @Override
    public Inventory getInventory() {
        return null;
    }
}

enum AnchorOrientation {
    DEFAULT, NORTH, SOUTH, EAST, WEST;

    public AnchorOrientation next() {
        int nextOrd = (this.ordinal() + 1) % values().length;
        return values()[nextOrd];
    }

    public float getYaw() {
        switch (this) {
            case NORTH:
                return 180f;
            case SOUTH:
                return 0f;
            case EAST:
                return -90f;
            case WEST:
                return 90f;
            default:
                return 0f;
        }
    }
}
