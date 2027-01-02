package dev.noizzy.colourteams;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.permissions.PermissionAttachment;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class RankInventoryCommand implements Listener, TabExecutor {
    private final JavaPlugin plugin;
    private final File ranksFile;
    private final File backupsFile;
    private YamlConfiguration ranks;
    private YamlConfiguration backups;
    private final Map<UUID, PermissionAttachment> adminAttachments = new HashMap<>();

    public RankInventoryCommand(JavaPlugin plugin) {
        this.plugin = plugin;
        this.ranksFile = new File(plugin.getDataFolder(), "ranks.yml");
        this.backupsFile = new File(plugin.getDataFolder(), "invback.yml");
        this.ranks = YamlConfiguration.loadConfiguration(ranksFile);
        this.backups = YamlConfiguration.loadConfiguration(backupsFile);
    }

    public void register() {
        Objects.requireNonNull(plugin.getCommand("rank")).setExecutor(this);
        Objects.requireNonNull(plugin.getCommand("rank")).setTabCompleter(this);
        Objects.requireNonNull(plugin.getCommand("invback")).setExecutor(this);
        Objects.requireNonNull(plugin.getCommand("invback")).setTabCompleter(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (Player player : Bukkit.getOnlinePlayers()) applyRank(player);
    }

    private boolean isAdmin(CommandSender sender) {
        return sender.hasPermission("voidcore.admin") || sender.hasPermission("colourteams.admin");
    }

    private String getRank(UUID uuid) {
        return ranks.getString("players." + uuid, "normal").toLowerCase(Locale.ROOT);
    }

    private String rankPrefix(String rank) {
        return switch (rank) {
            case "admin" -> ChatColor.RED + "[ADMIN] " + ChatColor.RESET;
            case "king" -> ChatColor.GOLD + "" + ChatColor.BOLD + "[KING] " + ChatColor.RESET;
            default -> ChatColor.GRAY + "[NORMAL] " + ChatColor.RESET;
        };
    }

    private void applyRank(Player player) {
        String rank = getRank(player.getUniqueId());
        player.setDisplayName(rankPrefix(rank) + player.getName());
        if (rank.equals("admin")) {
            PermissionAttachment attachment = adminAttachments.computeIfAbsent(player.getUniqueId(),
                    ignored -> player.addAttachment(plugin));
            attachment.setPermission("voidcore.admin", true);
        } else {
            PermissionAttachment attachment = adminAttachments.remove(player.getUniqueId());
            if (attachment != null) player.removeAttachment(attachment);
        }
    }

    private void saveRanks() {
        try { ranks.save(ranksFile); }
        catch (IOException exception) { plugin.getLogger().severe("Could not save ranks.yml: " + exception.getMessage()); }
    }

    private void saveBackups() {
        try { backups.save(backupsFile); }
        catch (IOException exception) { plugin.getLogger().severe("Could not save invback.yml: " + exception.getMessage()); }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        applyRank(event.getPlayer());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        String path = "players." + player.getUniqueId();
        backups.set(path + ".inventory", player.getInventory().getContents());
        backups.set(path + ".armor", player.getInventory().getArmorContents());
        backups.set(path + ".offhand", player.getInventory().getItemInOffHand());
        backups.set(path + ".level", player.getLevel());
        backups.set(path + ".exp", player.getExp());
        backups.set(path + ".total-exp", player.getTotalExperience());
        backups.set(path + ".timestamp", System.currentTimeMillis());
        backups.set(path + ".available", true);
        saveBackups();
        player.sendMessage(ChatColor.YELLOW + "Your pre-death inventory was backed up. Use /invback to restore it.");
    }

    private org.bukkit.inventory.ItemStack[] readItems(String path) {
        List<?> raw = backups.getList(path, Collections.emptyList());
        return raw.stream()
                .filter(org.bukkit.inventory.ItemStack.class::isInstance)
                .map(org.bukkit.inventory.ItemStack.class::cast)
                .toArray(org.bukkit.inventory.ItemStack[]::new);
    }

    private boolean restoreInventory(CommandSender sender, Player target) {
        String path = "players." + target.getUniqueId();
        if (!backups.getBoolean(path + ".available", false)) {
            sender.sendMessage(ChatColor.RED + "No unused inventory backup was found for " + target.getName() + ".");
            return true;
        }
        if (!target.getInventory().isEmpty()) {
            sender.sendMessage(ChatColor.RED + target.getName() + "'s inventory is not empty. Clear or move the current items first.");
            return true;
        }
        target.getInventory().setContents(readItems(path + ".inventory"));
        target.getInventory().setArmorContents(readItems(path + ".armor"));
        Object offhand = backups.get(path + ".offhand");
        if (offhand instanceof org.bukkit.inventory.ItemStack item) target.getInventory().setItemInOffHand(item);
        target.setLevel(backups.getInt(path + ".level"));
        target.setExp((float) backups.getDouble(path + ".exp"));
        target.setTotalExperience(backups.getInt(path + ".total-exp"));
        target.updateInventory();
        backups.set(path + ".available", false);
        saveBackups();
        target.sendMessage(ChatColor.GREEN + "Your saved pre-death inventory has been restored.");
        if (!sender.equals(target)) sender.sendMessage(ChatColor.GREEN + "Restored " + target.getName() + "'s inventory.");
        return true;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("rank")) {
            if (args.length == 0) {
                if (sender instanceof Player player) {
                    sender.sendMessage(ChatColor.GOLD + "Your rank: " + getRank(player.getUniqueId()).toUpperCase(Locale.ROOT));
                } else sender.sendMessage("Usage: /rank set <player> <normal|admin|king>");
                return true;
            }
            if (args[0].equalsIgnoreCase("set")) {
                if (!isAdmin(sender)) {
                    sender.sendMessage(ChatColor.RED + "You need VoidCore admin permission.");
                    return true;
                }
                if (args.length != 3) {
                    sender.sendMessage(ChatColor.RED + "Usage: /rank set <player> <normal|admin|king>");
                    return true;
                }
                String rank = args[2].toLowerCase(Locale.ROOT);
                if (!List.of("normal", "admin", "king").contains(rank)) {
                    sender.sendMessage(ChatColor.RED + "Ranks: normal, admin, king.");
                    return true;
                }
                Player online = Bukkit.getPlayerExact(args[1]);
                OfflinePlayer target = online != null ? online : Bukkit.getOfflinePlayer(args[1]);
                if (target.getName() == null && !target.hasPlayedBefore()) {
                    sender.sendMessage(ChatColor.RED + "Player not found. They must have joined the server before.");
                    return true;
                }
                ranks.set("players." + target.getUniqueId(), rank);
                saveRanks();
                if (online != null) applyRank(online);
                sender.sendMessage(ChatColor.GREEN + "Set " + target.getName() + "'s rank to " + rank.toUpperCase(Locale.ROOT) + ".");
                if (online != null) online.sendMessage(ChatColor.GOLD + "Your rank is now " + rank.toUpperCase(Locale.ROOT) + ".");
                return true;
            }
            if (args.length == 1) {
                OfflinePlayer target = Bukkit.getOfflinePlayer(args[0]);
                if (target.getName() == null && !target.hasPlayedBefore()) {
                    sender.sendMessage(ChatColor.RED + "Player not found.");
                    return true;
                }
                sender.sendMessage(ChatColor.GOLD + target.getName() + "'s rank: " + getRank(target.getUniqueId()).toUpperCase(Locale.ROOT));
                return true;
            }
            sender.sendMessage(ChatColor.RED + "Usage: /rank [player] or /rank set <player> <normal|admin|king>");
            return true;
        }

        if (command.getName().equalsIgnoreCase("invback")) {
            if (args.length == 0 && sender instanceof Player player) return restoreInventory(sender, player);
            if (args.length == 1 && isAdmin(sender)) {
                OfflinePlayer target = Bukkit.getOfflinePlayer(args[0]);
                Player online = target.getPlayer();
                if (online == null) {
                    sender.sendMessage(ChatColor.RED + "That player must be online for inventory restoration.");
                    return true;
                }
                return restoreInventory(sender, online);
            }
            sender.sendMessage(ChatColor.RED + "Usage: /invback" + (isAdmin(sender) ? " or /invback <player>" : ""));
            return true;
        }
        return false;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("rank")) {
            if (args.length == 1 && isAdmin(sender)) return List.of("set");
            if (args.length == 2 && args[0].equalsIgnoreCase("set")) {
                return Bukkit.getOnlinePlayers().stream().map(Player::getName).filter(n -> n.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT))).toList();
            }
            if (args.length == 3 && args[0].equalsIgnoreCase("set")) return List.of("normal", "admin", "king");
        }
        if (command.getName().equalsIgnoreCase("invback") && args.length == 1 && isAdmin(sender)) {
            return Bukkit.getOnlinePlayers().stream().map(Player::getName).toList();
        }
        return Collections.emptyList();
    }
}
