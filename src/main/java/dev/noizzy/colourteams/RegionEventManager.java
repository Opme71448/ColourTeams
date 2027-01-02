package dev.noizzy.colourteams;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Enemy;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;

public final class RegionEventManager implements Listener, TabExecutor {
    private final JavaPlugin plugin;
    private final NamespacedKey wandKey;
    private final Map<UUID, Location> first = new HashMap<>();
    private final Map<UUID, Location> second = new HashMap<>();
    private final Map<UUID, Location> returnLocations = new LinkedHashMap<>();
    private final File file;
    private YamlConfiguration config;
    private Location regionA;
    private Location regionB;
    private Location eventSpawn;
    private boolean eventActive;

    public RegionEventManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.wandKey = new NamespacedKey(plugin, "region_wand");
        this.file = new File(plugin.getDataFolder(), "regions-events.yml");
        load();
    }

    public void register() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Objects.requireNonNull(plugin.getCommand("wand")).setExecutor(this);
        Objects.requireNonNull(plugin.getCommand("event")).setExecutor(this);
        Objects.requireNonNull(plugin.getCommand("event")).setTabCompleter(this);
        Objects.requireNonNull(plugin.getCommand("tspawn")).setExecutor(this);
    }

    private boolean isAdmin(CommandSender sender) {
        return sender.hasPermission("voidcore.admin") || sender.hasPermission("colourteams.admin");
    }

    private boolean inside(Location location) {
        if (regionA == null || regionB == null || location.getWorld() == null
                || !location.getWorld().equals(regionA.getWorld()) || !location.getWorld().equals(regionB.getWorld())) return false;
        return location.getBlockX() >= Math.min(regionA.getBlockX(), regionB.getBlockX())
                && location.getBlockX() <= Math.max(regionA.getBlockX(), regionB.getBlockX())
                && location.getBlockY() >= Math.min(regionA.getBlockY(), regionB.getBlockY())
                && location.getBlockY() <= Math.max(regionA.getBlockY(), regionB.getBlockY())
                && location.getBlockZ() >= Math.min(regionA.getBlockZ(), regionB.getBlockZ())
                && location.getBlockZ() <= Math.max(regionA.getBlockZ(), regionB.getBlockZ());
    }

    private ItemStack createWand() {
        ItemStack item = new ItemStack(Material.BLAZE_ROD);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName("§b§lVoidCore Region Wand");
        meta.setLore(List.of("§7Left-click: set position 1", "§7Right-click: set position 2"));
        meta.getPersistentDataContainer().set(wandKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isWand(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(wandKey, PersistentDataType.BYTE);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("wand")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
            if (!isAdmin(player)) { player.sendMessage("§cYou need VoidCore admin permission."); return true; }
            player.getInventory().addItem(createWand()).values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
            player.sendMessage("§bVoidCore §8» §fWand given. Left-click position 1, right-click position 2.");
            return true;
        }
        if (name.equals("tspawn")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
            if (!eventActive || eventSpawn == null) { player.sendMessage("§cThere is no active event right now."); return true; }
            if (!returnLocations.containsKey(player.getUniqueId())) returnLocations.put(player.getUniqueId(), player.getLocation().clone());
            save();
            player.teleport(eventSpawn);
            player.sendMessage("§bVoidCore §8» §fYou joined the Community Hall event. Your return location is saved.");
            return true;
        }
        if (!isAdmin(sender)) { sender.sendMessage("§cYou need VoidCore admin permission."); return true; }
        if (args.length == 0) {
            sender.sendMessage("§b/event setspawn §7- save the Community Hall spawn");
            sender.sendMessage("§b/event setregion §7- save the two wand positions as the protected event region");
            sender.sendMessage("§b/event start §7- start the event");
            sender.sendMessage("§b/event end §7- end and return participants");
            sender.sendMessage("§b/event status §7- show event status");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "setspawn" -> {
                if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
                eventSpawn = player.getLocation().clone();
                save();
                player.sendMessage("§aCommunity Hall event spawn saved.");
            }
            case "setregion" -> {
                if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
                Location a = first.get(player.getUniqueId());
                Location b = second.get(player.getUniqueId());
                if (a == null || b == null || !a.getWorld().equals(b.getWorld())) {
                    player.sendMessage("§cSelect both positions with /wand first, in the same world.");
                    return true;
                }
                regionA = a.clone(); regionB = b.clone();
                save();
                player.sendMessage("§aProtected event region saved. Blocks cannot be broken or placed inside it.");
            }
            case "start" -> {
                if (eventSpawn == null || regionA == null || regionB == null) {
                    sender.sendMessage("§cSet the spawn and region first: /event setspawn and /event setregion.");
                    return true;
                }
                if (eventActive) { sender.sendMessage("§eAn event is already active."); return true; }
                eventActive = true;
                save();
                Bukkit.broadcastMessage("§b§lVOID S1 §8» §fCommunity Hall event is now active! Use §b/tspawn §fto join.");
            }
            case "end" -> {
                if (!eventActive && returnLocations.isEmpty()) { sender.sendMessage("§eNo active event or saved participants."); return true; }
                eventActive = false;
                int count = returnLocations.size();
                int returnedOnline = 0;
                for (Map.Entry<UUID, Location> entry : new ArrayList<>(returnLocations.entrySet())) {
                    Player participant = Bukkit.getPlayer(entry.getKey());
                    if (participant != null) {
                        participant.teleport(entry.getValue());
                        returnLocations.remove(entry.getKey());
                        returnedOnline++;
                    }
                }
                save();
                Bukkit.broadcastMessage("§b§lVOID S1 §8» §fCommunity Hall event ended. Online participants have been returned.");
                sender.sendMessage("§aReturned " + returnedOnline + " online participant(s). " + returnLocations.size()
                        + " offline return location(s) will be restored when those players next join.");
            }
            case "status" -> sender.sendMessage("§bEvent: " + (eventActive ? "§aACTIVE" : "§cINACTIVE")
                    + " §7| Saved participants: §f" + returnLocations.size());
            default -> sender.sendMessage("§cUsage: /event <setspawn|setregion|start|end|status>");
        }
        return true;
    }

    @EventHandler
    public void onWandUse(PlayerInteractEvent event) {
        if (!isWand(event.getItem()) || !isAdmin(event.getPlayer())) return;
        Action action = event.getAction();
        if (action != Action.LEFT_CLICK_BLOCK && action != Action.RIGHT_CLICK_BLOCK) return;
        event.setCancelled(true);
        Location selected = event.getClickedBlock().getLocation().clone();
        if (action == Action.LEFT_CLICK_BLOCK) {
            first.put(event.getPlayer().getUniqueId(), selected);
            event.getPlayer().sendMessage("§bVoidCore §8» §fPosition 1: §e" + selected.getBlockX() + ", " + selected.getBlockY() + ", " + selected.getBlockZ());
        } else {
            second.put(event.getPlayer().getUniqueId(), selected);
            event.getPlayer().sendMessage("§bVoidCore §8» §fPosition 2: §e" + selected.getBlockX() + ", " + selected.getBlockY() + ", " + selected.getBlockZ());
        }
    }

    @EventHandler
    public void onProtectedBreak(BlockBreakEvent event) {
        if (!isAdmin(event.getPlayer()) && inside(event.getBlock().getLocation())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§cThis area is protected by VoidCore.");
        }
    }

    @EventHandler
    public void onProtectedPlace(BlockPlaceEvent event) {
        if (!isAdmin(event.getPlayer()) && inside(event.getBlock().getLocation())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§cThis area is protected by VoidCore.");
        }
    }

    // Keep explosions from destroying blocks inside the protected region.
    @EventHandler
    public void onEntityExplosion(EntityExplodeEvent event) {
        event.blockList().removeIf(block -> inside(block.getLocation()));
    }

    @EventHandler
    public void onBlockExplosion(BlockExplodeEvent event) {
        event.blockList().removeIf(block -> inside(block.getLocation()));
    }

    // Prevent hostile mobs from spawning anywhere inside the protected region.\n    @EventHandler\n    public void onHostileMobSpawn(CreatureSpawnEvent event) {\n        if (event.getEntity() instanceof Enemy && inside(event.getLocation())) {\n            event.setCancelled(true);\n        }\n    }\n\n    @EventHandler\n    public void onEventPvp(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) return;
        Player attacker = event.getDamager() instanceof Player p ? p : null;
        if (attacker != null && (inside(victim.getLocation()) || inside(attacker.getLocation()))) event.setCancelled(true);
    }

    @EventHandler
    public void onEventDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && event.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                && inside(player.getLocation())) event.setCancelled(true);
    }

    @EventHandler
    public void onEventBoundary(PlayerMoveEvent event) {
        if (!eventActive || event.getTo() == null || isAdmin(event.getPlayer())) return;
        if (inside(event.getFrom()) && !inside(event.getTo())) {
            Location safe = event.getFrom().clone();
            safe.setYaw(event.getTo().getYaw()); safe.setPitch(event.getTo().getPitch());
            event.setTo(safe);
            event.getPlayer().sendActionBar(net.kyori.adventure.text.Component.text("You cannot leave the active event area."));
        }
    }

    @EventHandler
    public void onParticipantJoin(PlayerJoinEvent event) {
        if (!eventActive) {
            Location previous = returnLocations.remove(event.getPlayer().getUniqueId());
            if (previous != null) {
                Bukkit.getScheduler().runTask(plugin, () -> event.getPlayer().teleport(previous));
                save();
            }
        }
    }

    private void load() {
        config = YamlConfiguration.loadConfiguration(file);
        regionA = readLocation("region.first");
        regionB = readLocation("region.second");
        eventSpawn = readLocation("event.spawn");
        eventActive = config.getBoolean("event.active", false);
        for (String raw : config.getConfigurationSection("return-locations") == null
                ? Collections.<String>emptySet() : config.getConfigurationSection("return-locations").getKeys(false)) {
            try {
                Location location = readLocation("return-locations." + raw);
                if (location != null) returnLocations.put(UUID.fromString(raw), location);
            } catch (IllegalArgumentException ignored) { }
        }
    }

    private Location readLocation(String path) {
        String worldName = config.getString(path + ".world");
        World world = worldName == null ? null : Bukkit.getWorld(worldName);
        if (world == null || !config.contains(path + ".x")) return null;
        return new Location(world, config.getDouble(path + ".x"), config.getDouble(path + ".y"),
                config.getDouble(path + ".z"), (float) config.getDouble(path + ".yaw"),
                (float) config.getDouble(path + ".pitch"));
    }

    private void writeLocation(String path, Location location) {
        if (location == null || location.getWorld() == null) { config.set(path, null); return; }
        config.set(path + ".world", location.getWorld().getName());
        config.set(path + ".x", location.getX()); config.set(path + ".y", location.getY());
        config.set(path + ".z", location.getZ()); config.set(path + ".yaw", location.getYaw());
        config.set(path + ".pitch", location.getPitch());
    }

    private void save() {
        writeLocation("region.first", regionA);
        writeLocation("region.second", regionB);
        writeLocation("event.spawn", eventSpawn);
        config.set("event.active", eventActive);
        config.set("return-locations", null);
        for (Map.Entry<UUID, Location> entry : returnLocations.entrySet()) writeLocation("return-locations." + entry.getKey(), entry.getValue());
        try { config.save(file); }
        catch (IOException exception) { plugin.getLogger().severe("Could not save regions-events.yml: " + exception.getMessage()); }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("event") && args.length == 1)
            return List.of("setspawn", "setregion", "start", "end", "status").stream()
                    .filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        return Collections.emptyList();
    }
}
