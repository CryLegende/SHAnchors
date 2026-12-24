package org.Cry_Legende.sHAnchors;

import org.Cry_Legende.socle.Dons;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** /shanchors give | reload | info : administration, console comprise (sauf info). */
final class AnchorCommand implements TabExecutor {

    static final String GIVE_PERMISSION = "shanchors.admin.give";
    static final String RELOAD_PERMISSION = "shanchors.admin.reload";
    static final String INFO_PERMISSION = "shanchors.admin.info";

    private final SHAnchors plugin;
    private final AnchorStore store;

    AnchorCommand(SHAnchors plugin, AnchorStore store) {
        this.plugin = plugin;
        this.store = store;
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
        plugin.send(sender, "no-permission");
        return false;
    }

    private void usage(CommandSender sender) {
        List<String> commands = allowedCommands(sender);
        if (commands.isEmpty()) {
            plugin.send(sender, "no-permission");
            return;
        }
        plugin.send(sender, "admin-usage", "%commands%", String.join("|", commands));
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
            plugin.send(sender, "specify-player");
            return;
        }
        // pseudo entier : « Lea » ne doit pas donner l'ancre à « Lea2010 »
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            plugin.send(sender, "player-not-found");
            return;
        }
        int amount = 1;
        if (args.length >= 3) {
            try {
                amount = Integer.parseInt(args[2]);
            } catch (NumberFormatException e) {
                amount = 0;
            }
            if (amount < 1 || amount > 2304) {
                plugin.send(sender, "invalid-amount");
                return;
            }
        }
        Dons.donner(target, plugin.anchorItem(amount));
        plugin.send(sender, "anchor-given", "%player%", target.getName(), "%amount%", String.valueOf(amount));
    }

    private void reload(CommandSender sender) {
        if (!allowed(sender, RELOAD_PERMISSION)) return;
        String error = plugin.reloadFiles();
        if (error != null) {
            plugin.getLogger().warning(error + ". Rechargement annulé, ancienne configuration conservée.");
            plugin.send(sender, "reload-error", "%error%", error);
            return;
        }
        plugin.send(sender, "reload-done");
    }

    /** Ancre regardée par le joueur : nom, position, accès, orientation et liaison. */
    private void info(CommandSender sender) {
        if (!allowed(sender, INFO_PERMISSION)) return;
        if (!(sender instanceof Player player)) {
            plugin.send(sender, "player-only");
            return;
        }
        Block block = player.getTargetBlockExact(5);
        Anchor anchor = block == null ? null : store.at(block);
        if (anchor == null) {
            plugin.send(player, "info-none");
            return;
        }
        plugin.send(player, "info-header", "%nom%", plugin.label(anchor));
        plugin.send(player, "info-position", place(anchor));
        plugin.send(player, anchor.isIslandOnly() ? "info-access-island" : "info-access-public");
        plugin.send(player, "info-orientation", "%orientation%",
            plugin.config().getString("gui.orientation-item.states." + anchor.orientation().name(), anchor.orientation().name()));
        UUID partnerId = store.partner(anchor.id());
        Anchor partner = store.get(partnerId);
        if (partnerId == null) {
            plugin.send(player, "info-link-none");
        } else if (partner != null) {
            String[] where = place(partner);
            String[] all = new String[where.length + 2];
            System.arraycopy(where, 0, all, 0, where.length);
            all[where.length] = "%nom%";
            all[where.length + 1] = plugin.label(partner);
            plugin.send(player, "info-link", all);
        } else if (store.isPending(partnerId)) {
            plugin.send(player, "info-link-pending");
        } else {
            plugin.send(player, "info-link-unknown");
        }
    }

    private static String[] place(Anchor anchor) {
        World world = anchor.world();
        return new String[]{"%world%", world == null ? anchor.worldKey() : world.getName(),
            "%x%", String.valueOf(anchor.x()), "%y%", String.valueOf(anchor.y()), "%z%", String.valueOf(anchor.z())};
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
