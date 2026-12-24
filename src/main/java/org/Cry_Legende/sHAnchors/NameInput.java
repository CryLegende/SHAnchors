package org.Cry_Legende.sHAnchors;

import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.Cry_Legende.socle.Couleurs;
import org.Cry_Legende.socle.DialogBlindness;
import org.Cry_Legende.socle.ViaSupport;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * Saisie du nom d'une ancre : dialogue natif (clients 1.21.6 et plus), sinon dans le chat.
 * <p>
 * Un client peut envoyer n'importe quel clic personnalisé quand il veut : chaque fenêtre reçoit un jeton aléatoire, glissé
 * dans la clé de ses boutons ({@code shanchors:nom/<jeton>/<action>}), et une seule saisie est attendue par joueur. Un clic
 * ne compte que si le jeton correspond, une seule fois et avant l'expiration. Le nom est ensuite appliqué après avoir
 * revérifié l'ancre (toujours là) et les droits du joueur dessus.
 */
final class NameInput implements Listener {

    private static final String NAMESPACE = "shanchors";
    private static final String KIND = "nom";
    private static final String FIELD = "nom";
    private static final String VALIDATE = "valider";
    private static final String CANCEL = "annuler";
    private static final int WIDTH = 300;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Saisie attendue d'un joueur : pour quelle ancre, par quel chemin, jusqu'à quand. */
    private record Pending(UUID anchor, String token, long expiresAt, boolean chat) {
    }

    private final SHAnchors plugin;
    private final AnchorStore store;
    private final AnchorMenus menus;
    private final DialogBlindness blindness;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    NameInput(SHAnchors plugin, AnchorStore store, AnchorMenus menus, DialogBlindness blindness) {
        this.plugin = plugin;
        this.store = store;
        this.menus = menus;
        this.blindness = blindness;
        menus.setNameInput(this);
    }

    /** Bouton « Nom » du menu : la fenêtre de saisie, ou la saisie dans le chat pour un client sans dialogues. */
    void start(Player player, Anchor anchor) {
        player.closeInventory();
        if (supported(player)) {
            Pending ticket = issue(player, anchor, false);
            Dialog dialog;
            try {
                dialog = build(ticket.token(), anchor);
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Fenêtre du nom impossible pour " + player.getName() + " : " + e, e);
                chat(player, anchor);
                return;
            }
            // au tick suivant : le temps que le menu se ferme chez le joueur
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (pending.get(player.getUniqueId()) != ticket || !SHAnchors.present(player)) return;
                try {
                    blindness.show(player, dialog);
                } catch (RuntimeException e) {
                    plugin.getLogger().log(Level.WARNING, "Affichage de la fenêtre du nom impossible pour " + player.getName() + " : " + e, e);
                    chat(player, anchor);
                }
            });
            return;
        }
        chat(player, anchor);
    }

    private void chat(Player player, Anchor anchor) {
        issue(player, anchor, true);
        plugin.send(player, "rename-chat", "%mot%", String.valueOf(plugin.config().getString("names.cancel-word")));
    }

    /** Dialogues activés et client assez récent. Sans ViaVersion, tous les clients ont la version du serveur. */
    private boolean supported(Player player) {
        if (!plugin.config().getBoolean("dialogs.enabled", true)) return false;
        try {
            if (!plugin.getServer().getPluginManager().isPluginEnabled("ViaVersion")) return true;
            return ViaSupport.protocol(player) >= plugin.config().getInt("dialogs.min-protocol", 771);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private Pending issue(Player player, Anchor anchor, boolean chat) {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        long ttl = 1000L * Math.max(10L, plugin.config().getLong("dialogs.expiration", 600L));
        Pending ticket = new Pending(anchor.id(), HexFormat.of().formatHex(bytes), System.currentTimeMillis() + ttl, chat);
        pending.put(player.getUniqueId(), ticket);
        return ticket;
    }

    private Dialog build(String token, Anchor anchor) {
        List<DialogBody> body = new ArrayList<>();
        // titre vide : l'icône d'avertissement du client reste seule sur sa ligne, le titre est en tête du corps
        for (String line : plugin.rawList("dialog-title")) body.add(DialogBody.plainMessage(text(line, anchor), WIDTH));
        for (String line : plugin.rawList("dialog-text")) body.add(DialogBody.plainMessage(text(line, anchor), WIDTH));
        int max = plugin.maxNameLength();
        TextDialogInput.Builder input = DialogInput.text(FIELD, text(plugin.raw("dialog-field"), anchor)).width(WIDTH).maxLength(max);
        String current = anchor.name();
        // le client refuse (et déconnecte) un texte initial plus long que la limite
        if (current != null) input.initial(current.length() > max ? current.substring(0, max) : current);
        DialogBase base = DialogBlindness.stayOpen(DialogBase.builder(Component.empty()))
            .canCloseWithEscape(true)
            .body(body)
            .inputs(List.of(input.build()))
            .build();
        ActionButton yes = ActionButton.builder(text(plugin.raw("dialog-validate"), anchor))
            .action(DialogAction.customClick(key(token, VALIDATE), null)).build();
        ActionButton no = ActionButton.builder(text(plugin.raw("dialog-cancel"), anchor))
            .action(DialogAction.customClick(key(token, CANCEL), null)).build();
        return Dialog.create(factory -> factory.empty().base(base).type(DialogType.confirmation(yes, no)));
    }

    private Component text(String line, Anchor anchor) {
        return Couleurs.composant(SHAnchors.fill(line == null ? "" : line, "%nom%", plugin.label(anchor)));
    }

    private static Key key(String token, String action) {
        return Key.key(NAMESPACE, KIND + "/" + token + "/" + action);
    }

    // ------------------------------------------------------------------ réponses

    @EventHandler
    public void onClick(PlayerCustomClickEvent event) {
        Key id = event.getIdentifier();
        if (!NAMESPACE.equals(id.namespace()) || !(event.getCommonConnection() instanceof PlayerGameConnection game)) return;
        String[] parts = id.value().split("/", -1);
        if (parts.length != 3 || !KIND.equals(parts[0])) return;
        String text = null;
        try {
            DialogResponseView view = event.getDialogResponseView();
            text = view == null ? null : view.getText(FIELD);
        } catch (RuntimeException ignored) {
            // réponse illisible : traitée comme un champ vide
        }
        Player player = game.getPlayer();
        String typed = text;
        plugin.getServer().getScheduler().runTask(plugin, () -> answer(player, parts[1], parts[2], typed));
    }

    private void answer(Player player, String token, String action, String typed) {
        if (!SHAnchors.present(player)) return;
        Pending ticket = pending.get(player.getUniqueId());
        if (ticket == null || ticket.chat()
            || !MessageDigest.isEqual(ticket.token().getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))
            || !pending.remove(player.getUniqueId(), ticket)) {
            // pas de saisie attendue, ou fenêtre ancienne : clic ignoré
            return;
        }
        if (System.currentTimeMillis() > ticket.expiresAt()) {
            plugin.send(player, "rename-expired");
            return;
        }
        if (VALIDATE.equals(action)) {
            apply(player, ticket.anchor(), typed);
        } else {
            reopen(player, ticket.anchor());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        Player player = event.getPlayer();
        Pending ticket = pending.get(player.getUniqueId());
        if (ticket == null || !ticket.chat() || !pending.remove(player.getUniqueId(), ticket)) return;
        event.setCancelled(true);
        String typed = PlainTextComponentSerializer.plainText().serialize(event.message()).strip();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!SHAnchors.present(player)) return;
            if (System.currentTimeMillis() > ticket.expiresAt()) {
                plugin.send(player, "rename-expired");
            } else if (typed.equalsIgnoreCase(String.valueOf(plugin.config().getString("names.cancel-word")))) {
                plugin.send(player, "rename-cancelled");
            } else {
                apply(player, ticket.anchor(), typed);
            }
        });
    }

    /** Nom validé : nettoyé, appliqué si l'ancre existe encore et que le joueur la gère toujours, puis retour au menu. */
    private void apply(Player player, UUID id, String typed) {
        Anchor anchor = store.get(id);
        if (anchor == null) {
            plugin.send(player, "anchor-gone");
            return;
        }
        if (!plugin.canManage(player, anchor)) return;
        String name = plugin.cleanName(typed);
        anchor.setName(name.isEmpty() ? null : name);
        store.changed();
        plugin.send(player, name.isEmpty() ? "anchor-name-removed" : "anchor-renamed", "%nom%", plugin.label(anchor));
        plugin.playSound(player, "renamed");
        menus.openMain(player, anchor);
    }

    private void reopen(Player player, UUID id) {
        Anchor anchor = store.get(id);
        if (anchor != null && plugin.canManage(player, anchor)) menus.openMain(player, anchor);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pending.remove(event.getPlayer().getUniqueId());
    }
}
