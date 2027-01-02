package dev.noizzy.colourteams;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

public final class EndWarCommand implements TabExecutor, Listener {
    private static final int COUNTDOWN_SECONDS = 60;

    private final JavaPlugin plugin;
    private BukkitTask countdownTask;
    private int secondsRemaining;
    private boolean warActive;
    private final java.util.Map<java.util.UUID, Location> returnLocations = new java.util.LinkedHashMap<>();

    public EndWarCommand(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    public void register() {
        Objects.requireNonNull(plugin.getCommand("endwar")).setExecutor(this);
        Objects.requireNonNull(plugin.getCommand("endwar")).setTabCompleter(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    private boolean isAdmin(CommandSender sender) {
        return sender.hasPermission("voidcore.admin") || sender.hasPermission("colourteams.admin");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!isAdmin(sender)) {
            sender.sendMessage("§cYou need VoidCore admin permission.");
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("cancel")) {
            if (countdownTask == null) {
                sender.sendMessage("§eThere is no End War countdown running.");
                return true;
            }
            countdownTask.cancel();
            countdownTask = null;
            Bukkit.broadcastMessage("§b§lVOID S1 §8» §cThe End War countdown has been cancelled by an admin.");
            return true;
        }

        if (args.length != 0) {
            sender.sendMessage("§cUsage: /endwar or /endwar cancel");
            return true;
        }

        if (countdownTask != null) {
            sender.sendMessage("§eThe End War countdown is already running. Use /endwar cancel to stop it.");
            return true;
        }

        World endWorld = Bukkit.getWorlds().stream()
                .filter(world -> world.getEnvironment() == World.Environment.THE_END)
                .findFirst()
                .orElse(null);
        if (endWorld == null) {
            sender.sendMessage("§cThe End dimension is not loaded. Load or enable it before starting End War.");
            return true;
        }

        secondsRemaining = COUNTDOWN_SECONDS;
        Bukkit.broadcastMessage("§5§lEND WAR §8» §fEveryone will be teleported to the End in §d60 seconds§f!");
        Bukkit.broadcastMessage("§7An admin can cancel this with §f/endwar cancel§7.");

        countdownTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (secondsRemaining <= 0) {
                countdownTask.cancel();
                countdownTask = null;

                World destinationWorld = Bukkit.getWorlds().stream()
                        .filter(world -> world.getEnvironment() == World.Environment.THE_END)
                        .findFirst()
                        .orElse(null);
                if (destinationWorld == null) {
                    Bukkit.broadcastMessage("§cEnd War cancelled: the End dimension is no longer available.");
                    return;
                }

                Location destination = destinationWorld.getSpawnLocation();
                int teleported = 0;
                returnLocations.clear();
                for (Player player : Bukkit.getOnlinePlayers()) {
                    returnLocations.put(player.getUniqueId(), player.getLocation().clone());
                    if (player.teleport(destination)) {
                        teleported++;
                    } else {
                        returnLocations.remove(player.getUniqueId());
                    }
                }
                warActive = true;
                Bukkit.broadcastMessage("§5§lEND WAR §8» §fEnd War has begun! Teleported §d"
                        + teleported + " §fplayer(s) to the End.");
                return;
            }

            Component actionBar = Component.text("END WAR starts in ", NamedTextColor.DARK_PURPLE)
                    .append(Component.text(secondsRemaining + "s", NamedTextColor.LIGHT_PURPLE));
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.sendActionBar(actionBar);
            }

            if (secondsRemaining == 30 || secondsRemaining == 20 || secondsRemaining <= 10) {
                Bukkit.broadcastMessage("§5§lEND WAR §8» §fTeleporting everyone in §d"
                        + secondsRemaining + " second(s)§f!");
            }
            secondsRemaining--;
        }, 0L, 20L);

        return true;
    }


    @EventHandler
    public void onPortalEnter(PlayerPortalEvent event) {
        if (!warActive) return;
        event.setCancelled(true);
        endWarAndReturn("§cA player entered a portal. End War has ended; everyone is being returned.");
    }

    private void endWarAndReturn(String announcement) {
        if (!warActive) return;
        warActive = false;
        int returned = 0;
        for (java.util.Map.Entry<java.util.UUID, Location> entry : new java.util.ArrayList<>(returnLocations.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.teleport(entry.getValue())) returned++;
        }
        returnLocations.clear();
        Bukkit.broadcastMessage("§5§lEND WAR §8» " + announcement);
        Bukkit.broadcastMessage("§aAll online participants returned to their saved locations. No inventory changes were made.");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && isAdmin(sender) && "cancel".startsWith(args[0].toLowerCase(Locale.ROOT))) {
            return List.of("cancel");
        }
        return Collections.emptyList();
    }
}
