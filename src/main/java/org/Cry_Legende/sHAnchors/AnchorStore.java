package org.Cry_Legende.sHAnchors;

import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.util.NumberConversions;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.representer.Representer;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.logging.Logger;

/**
 * Les ancres et leurs liaisons, rangées par chunk, et le fichier anchors.yml.
 * <p>
 * Lectures sans verrou (tables concurrentes) ; toute modification qui touche plusieurs tables (pose, retrait, liaison) se
 * fait sous le verrou de l'objet, donc une liaison a toujours ses deux côtés. Chaque modification marque le fichier à
 * réécrire : {@link #saveIfChanged()}, appelé toutes les quelques secondes, le réécrit hors du fil du serveur.
 * <p>
 * Une entrée d'anchors.yml dont le monde n'est pas chargé (PhantomWorlds) ou illisible est gardée telle quelle et
 * réécrite à l'identique : elle n'est jamais perdue.
 */
final class AnchorStore {

    enum LinkResult {OK, SAME, MISSING, TAKEN}

    private final SHAnchors plugin;
    private final Logger log;
    private final File file;
    private final File temp;
    private final Map<UUID, Anchor> anchors = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> links = new ConcurrentHashMap<>();
    private final Map<ChunkKey, Set<UUID>> byChunk = new ConcurrentHashMap<>();
    // Entrées gardées telles quelles (monde pas chargé, entrée illisible), sous le verrou de l'objet
    private final Map<String, Object> pending = new LinkedHashMap<>();
    private final AtomicBoolean changed = new AtomicBoolean();
    // Faux si anchors.yml existe mais n'a pas pu être lu : il n'est alors jamais réécrit
    private volatile boolean readable = true;
    // Écritures dans l'ordre des copies : une copie ancienne n'écrase jamais une plus récente
    private final Object writeLock = new Object();
    private long sequence;
    private long written;

    AnchorStore(SHAnchors plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.file = new File(plugin.getDataFolder(), "anchors.yml");
        this.temp = new File(plugin.getDataFolder(), "anchors.yml.tmp");
    }

    // ------------------------------------------------------------------ lecture

    Anchor get(UUID id) {
        return id == null ? null : anchors.get(id);
    }

    Collection<Anchor> all() {
        return anchors.values();
    }

    int size() {
        return anchors.size();
    }

    /** Ancre enregistrée sur ce bloc (sans regarder le bloc lui-même), null sinon. */
    Anchor at(Block block) {
        Set<UUID> ids = byChunk.get(new ChunkKey(block.getWorld().getUID(), block.getX() >> 4, block.getZ() >> 4));
        if (ids == null) return null;
        for (UUID id : ids) {
            Anchor anchor = anchors.get(id);
            if (anchor != null && anchor.isAt(block)) return anchor;
        }
        return null;
    }

    /** Identifiants des ancres de ce chunk (vue en lecture, peut changer pendant le parcours). */
    Set<UUID> inChunk(ChunkKey chunk) {
        Set<UUID> ids = byChunk.get(chunk);
        return ids == null ? Set.of() : ids;
    }

    /** Ancre liée à celle-ci (peut être en attente ou inconnue ici), null sans liaison. */
    UUID partner(UUID id) {
        return links.get(id);
    }

    synchronized boolean isPending(UUID id) {
        return pending.containsKey(id.toString());
    }

    // ------------------------------------------------------------------ modifications

    /** Ancre posée. Une ancre déjà enregistrée sur le même bloc (bloc disparu sans être cassé) est retirée avant. */
    synchronized void add(Anchor anchor) {
        Block block = anchor.block();
        Anchor old = block == null ? null : at(block);
        if (old != null) removeQuietly(old.id());
        anchors.put(anchor.id(), anchor);
        byChunk.computeIfAbsent(anchor.chunk(), k -> ConcurrentHashMap.newKeySet()).add(anchor.id());
        changed();
    }

    /** Retire l'ancre et sa liaison des deux côtés. Rend l'ancre qui lui était liée (null sans liaison). */
    synchronized UUID remove(UUID id) {
        UUID partner = removeQuietly(id);
        changed();
        return partner;
    }

    private UUID removeQuietly(UUID id) {
        Anchor anchor = anchors.remove(id);
        if (anchor != null) {
            Set<UUID> ids = byChunk.get(anchor.chunk());
            if (ids != null) {
                ids.remove(id);
                if (ids.isEmpty()) byChunk.remove(anchor.chunk(), ids);
            }
        }
        return unlinkQuietly(id);
    }

    /**
     * Lie deux ancres. {@code from} perd d'abord son ancienne liaison s'il en avait une ; {@code to} doit être libre (ou déjà
     * liée à {@code from}).
     */
    synchronized LinkResult link(UUID from, UUID to) {
        if (from.equals(to)) return LinkResult.SAME;
        if (!anchors.containsKey(from) || !anchors.containsKey(to)) return LinkResult.MISSING;
        UUID taken = links.get(to);
        if (taken != null && !taken.equals(from)) return LinkResult.TAKEN;
        pair(from, to);
        return LinkResult.OK;
    }

    /**
     * Lie {@code from} à {@code to}, déjà liée à {@code expected} (lue quand le joueur a vu quelle liaison il allait couper) :
     * les deux anciennes liaisons sont supprimées. {@link LinkResult#TAKEN} si {@code to} a changé de liaison entre-temps.
     */
    synchronized LinkResult relink(UUID from, UUID to, UUID expected) {
        if (from.equals(to)) return LinkResult.SAME;
        if (!anchors.containsKey(from) || !anchors.containsKey(to)) return LinkResult.MISSING;
        if (!expected.equals(links.get(to))) return LinkResult.TAKEN;
        unlinkQuietly(to);
        pair(from, to);
        return LinkResult.OK;
    }

    /** Les deux ancres deviennent une paire, de la couleur de {@code from}, sinon de celle de {@code to}. */
    private void pair(UUID from, UUID to) {
        unlinkQuietly(from);
        links.put(from, to);
        links.put(to, from);
        DyeColor color = anchors.get(from).color();
        setColorQuietly(from, color != null ? color : anchors.get(to).color());
        changed();
    }

    /** Couleur de l'ancre et de celle qui lui est liée ; null = couleurs d'origine. */
    synchronized void setColor(UUID id, DyeColor color) {
        setColorQuietly(id, color);
        changed();
    }

    private void setColorQuietly(UUID id, DyeColor color) {
        Anchor anchor = anchors.get(id);
        if (anchor != null) anchor.setColor(color);
        UUID partnerId = links.get(id);
        Anchor partner = partnerId == null ? null : anchors.get(partnerId);
        if (partner != null) partner.setColor(color);
    }

    /** Supprime la liaison seulement si l'ancre est toujours liée à {@code expected} (lue juste avant). */
    synchronized void unlinkIf(UUID id, UUID expected) {
        if (expected.equals(links.get(id)) && unlinkQuietly(id) != null) changed();
    }

    /** Supprime la liaison des deux côtés. Rend l'ancre qui était liée, null s'il n'y en avait pas. */
    synchronized UUID unlink(UUID id) {
        UUID partner = unlinkQuietly(id);
        if (partner != null) changed();
        return partner;
    }

    private UUID unlinkQuietly(UUID id) {
        UUID partner = links.remove(id);
        if (partner != null) {
            links.remove(partner, id);
            forgetPendingLink(partner, id);
        }
        return partner;
    }

    /**
     * L'ancre {@code partner} est en attente (monde pas chargé) et son entrée dit encore « linked: id » : la liaison est
     * retirée de cette entrée, sinon elle reviendrait au chargement de son monde. Copie neuve : une écriture en cours peut
     * lire l'ancienne.
     */
    private void forgetPendingLink(UUID partner, UUID id) {
        Object raw = pending.get(partner.toString());
        if (raw instanceof Map<?, ?> entry && id.toString().equals(String.valueOf(entry.get("linked")))) {
            Map<Object, Object> copy = new LinkedHashMap<>(entry);
            copy.remove("linked");
            pending.put(partner.toString(), copy);
        }
    }

    /** Un réglage d'une ancre a changé (accès, orientation, nom) : à enregistrer. */
    void changed() {
        changed.set(true);
    }

    // ------------------------------------------------------------------ mondes

    /** Un monde se charge : ses ancres en attente deviennent actives. */
    synchronized void resolvePending() {
        if (pending.isEmpty()) return;
        int resolved = 0;
        for (Iterator<Map.Entry<String, Object>> it = pending.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<String, Object> entry = it.next();
            if (resolve(entry.getKey(), entry.getValue()) == Resolution.OK) {
                it.remove();
                resolved++;
            }
        }
        if (resolved > 0) log.info(resolved + " ancre(s) en attente activée(s) avec le chargement de leur monde.");
    }

    /** Un monde se décharge : ses ancres repassent en attente, telles qu'elles seraient enregistrées. */
    synchronized void unloadWorld(World world) {
        UUID uid = world.getUID();
        int moved = 0;
        for (Anchor anchor : new ArrayList<>(anchors.values())) {
            if (!anchor.chunk().world().equals(uid)) continue;
            pending.put(anchor.id().toString(), entry(anchor, links.get(anchor.id())));
            anchors.remove(anchor.id());
            Set<UUID> ids = byChunk.get(anchor.chunk());
            if (ids != null) {
                ids.remove(anchor.id());
                if (ids.isEmpty()) byChunk.remove(anchor.chunk(), ids);
            }
            // la liaison reste écrite dans l'entrée en attente ; l'ancre restée chargée garde la sienne
            links.remove(anchor.id());
            moved++;
        }
        if (moved > 0) log.info(moved + " ancre(s) mise(s) en attente avec le déchargement de " + world.getName() + ".");
    }

    // ------------------------------------------------------------------ fichier

    private enum Resolution {OK, WORLD_MISSING, INVALID}

    /** Lecture brute d'anchors.yml : une entrée dont le monde n'est pas chargé reste en attente. */
    synchronized void load() {
        if (!file.exists()) return;
        Object parsed;
        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            LoaderOptions options = new LoaderOptions();
            // la limite par défaut (3 Mo, environ 10 000 ancres) ferait démarrer le plugin vide
            options.setCodePointLimit(Integer.MAX_VALUE);
            parsed = new Yaml(new SafeConstructor(options)).load(reader);
        } catch (IOException | RuntimeException e) {
            readable = false;
            log.severe("anchors.yml illisible, il ne sera pas réécrit pour ne rien perdre : " + e.getMessage());
            return;
        }
        if (!(parsed instanceof Map<?, ?> root)) return;
        for (Map.Entry<?, ?> entry : root.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Resolution result = resolve(key, entry.getValue());
            if (result == Resolution.OK) continue;
            pending.put(key, entry.getValue());
            if (result == Resolution.INVALID) log.warning("Ancre " + key + " illisible : entrée gardée telle quelle dans anchors.yml.");
        }
        log.info(anchors.size() + " ancre(s) chargée(s)" + (pending.isEmpty() ? "." : ", " + pending.size()
            + " en attente (monde pas encore chargé ou entrée illisible)."));
    }

    private Resolution resolve(String key, Object raw) {
        try {
            UUID id = UUID.fromString(key);
            if (!(raw instanceof Map<?, ?> entry) || !(entry.get("location") instanceof Map<?, ?> loc)) return Resolution.INVALID;
            World world = worldOf(loc);
            if (world == null) return Resolution.WORLD_MISSING;
            Object linkedRaw = entry.get("linked");
            UUID linked = linkedRaw == null ? null : UUID.fromString(String.valueOf(linkedRaw));
            Object nameRaw = entry.get("name");
            String name = nameRaw == null || String.valueOf(nameRaw).isBlank() ? null : String.valueOf(nameRaw);
            Anchor anchor = new Anchor(id, world,
                NumberConversions.floor(NumberConversions.toDouble(loc.get("x"))),
                NumberConversions.floor(NumberConversions.toDouble(loc.get("y"))),
                NumberConversions.floor(NumberConversions.toDouble(loc.get("z"))),
                entry.get("islandOnly") instanceof Boolean b && b,
                Orientation.parse(entry.get("orientation")),
                NumberConversions.toFloat(entry.get("yaw")),
                name,
                Anchor.parseColor(entry.get("color")));
            anchors.put(id, anchor);
            byChunk.computeIfAbsent(anchor.chunk(), k -> ConcurrentHashMap.newKeySet()).add(id);
            if (linked != null && !linked.equals(id)) {
                UUID back = links.get(linked);
                // l'autre côté, déjà chargé, a changé de liaison entre-temps : celle-ci n'existe plus
                if (!anchors.containsKey(linked) || back == null || back.equals(id)) links.put(id, linked);
                if (anchors.containsKey(linked) && back == null && links.get(id) != null) links.put(linked, id);
            }
            return Resolution.OK;
        } catch (RuntimeException e) {
            return Resolution.INVALID;
        }
    }

    private static World worldOf(Map<?, ?> location) {
        Object key = location.get("world_key");
        if (key != null) {
            NamespacedKey namespaced = NamespacedKey.fromString(String.valueOf(key));
            return namespaced == null ? null : Bukkit.getWorld(namespaced);
        }
        Object name = location.get("world");
        return name == null ? null : Bukkit.getWorld(String.valueOf(name));
    }

    /** Entrée d'anchors.yml d'une ancre (même forme que Location de Bukkit pour l'emplacement). */
    private static Map<String, Object> entry(Anchor anchor, UUID linked) {
        Map<String, Object> location = new LinkedHashMap<>();
        location.put("==", "org.bukkit.Location");
        location.put("world_key", anchor.worldKey());
        location.put("x", (double) anchor.x());
        location.put("y", (double) anchor.y());
        location.put("z", (double) anchor.z());
        location.put("pitch", 0.0);
        location.put("yaw", 0.0);
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("location", location);
        entry.put("islandOnly", anchor.isIslandOnly());
        entry.put("orientation", anchor.orientation().name());
        if (anchor.orientation() == Orientation.CUSTOM) entry.put("yaw", (double) anchor.customYaw());
        if (anchor.name() != null) entry.put("name", anchor.name());
        if (anchor.color() != null) entry.put("color", anchor.color().name());
        if (linked != null) entry.put("linked", linked.toString());
        return entry;
    }

    /** Réécrit anchors.yml hors du fil du serveur si quelque chose a changé depuis la dernière écriture. */
    void saveIfChanged() {
        if (changed.getAndSet(false)) save(true);
    }

    /**
     * Copie les ancres (rapide, sous le verrou) puis écrit anchors.yml : hors du fil du serveur si {@code async}, sinon
     * tout de suite (arrêt du serveur).
     */
    void save(boolean async) {
        if (!readable) return;
        Map<String, Object> root = new LinkedHashMap<>();
        long seq;
        synchronized (this) {
            for (Anchor anchor : anchors.values()) {
                root.put(anchor.id().toString(), entry(anchor, links.get(anchor.id())));
            }
            pending.forEach(root::putIfAbsent);
            seq = ++sequence;
        }
        if (async && plugin.isEnabled()) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> write(root, seq));
        } else {
            write(root, seq);
        }
    }

    private void write(Map<String, Object> root, long seq) {
        synchronized (writeLock) {
            if (seq < written) return;
            written = seq;
            DumperOptions options = new DumperOptions();
            options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
            options.setIndent(2);
            options.setAllowUnicode(true);
            options.setWidth(4096);
            Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()), new Representer(options), options);
            // Fichier temporaire puis remplacement : un arrêt pendant l'écriture ne laisse pas un anchors.yml tronqué
            try {
                plugin.getDataFolder().mkdirs();
                try (Writer writer = Files.newBufferedWriter(temp.toPath(), StandardCharsets.UTF_8)) {
                    yaml.dump(root, writer);
                }
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException | RuntimeException e) {
                changed.set(true);
                log.severe("Impossible d'écrire anchors.yml (" + e.getMessage() + "), nouvel essai à la prochaine sauvegarde.");
            }
        }
    }

    /** Ancres dont le bloc a disparu dans un chunk chargé (rien n'est chargé pour vérifier). */
    List<Anchor> orphans(Predicate<Anchor> skip) {
        List<Anchor> found = new ArrayList<>();
        for (Anchor anchor : anchors.values()) {
            if (!anchor.chunkLoaded() || skip.test(anchor)) continue;
            Block block = anchor.block();
            if (block != null && block.getType() != Material.RESPAWN_ANCHOR) found.add(anchor);
        }
        return found;
    }
}
