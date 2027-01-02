package dev.noizzy.colourteams;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.Material;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scoreboard.Team;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.stream.Collectors;

public final class ColourTeams extends JavaPlugin implements Listener, TabExecutor {
    private final Map<String, TeamData> teams = new LinkedHashMap<>();
    private final Map<UUID, String> membership = new HashMap<>();
    private final Set<UUID> teamChatToggled = new HashSet<>();
    private final Map<String, Inventory> sharedChests = new HashMap<>();
    private final Set<UUID> teamMenus = new HashSet<>();
    private final Set<UUID> adminMenus = new HashSet<>();
    private final Map<UUID, String> pendingRequests = new HashMap<>();
    private final Set<String> sidebarLines = new HashSet<>();
    private Objective teamsSidebar;
    private File dataFile;
    private YamlConfiguration data;

    @Override
    public void onEnable() {
        dataFile = new File(getDataFolder(), "teams.yml");
        migrateLegacyTeamsFile();
        loadTeams();
        Objects.requireNonNull(getCommand("team")).setExecutor(this);
        Objects.requireNonNull(getCommand("team")).setTabCompleter(this);
        Objects.requireNonNull(getCommand("teamchat")).setExecutor(this);
        Objects.requireNonNull(getCommand("teamchat")).setTabCompleter(this);
        Objects.requireNonNull(getCommand("voidcore")).setExecutor(this);
        Objects.requireNonNull(getCommand("voidcore")).setTabCompleter(this);
        new RegionEventManager(this).register();
        new EndWarCommand(this).register();
        new RankInventoryCommand(this).register();
        getServer().getPluginManager().registerEvents(this, this);
        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshPlayer(player);
        }
        getServer().getScheduler().runTaskTimer(this, this::updateTeamsSidebar, 20L, 40L);
        getLogger().info("ColourTeams enabled with " + teams.size() + " team(s).");
    }

    @Override
    public void onDisable() {
        saveTeams();
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.setPlayerListName(null);
        }
    }

    private void migrateLegacyTeamsFile() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().severe("Could not create VoidCore data folder; legacy migration cancelled.");
            return;
        }
        File legacyFile = new File(getDataFolder().getParentFile(), "ColourTeams/teams.yml");
        if (!legacyFile.isFile()) return;

        YamlConfiguration legacy = YamlConfiguration.loadConfiguration(legacyFile);
        ConfigurationSection legacyTeams = legacy.getConfigurationSection("teams");
        if (legacyTeams == null || legacyTeams.getKeys(false).isEmpty()) return;

        if (dataFile.isFile()) {
            YamlConfiguration current = YamlConfiguration.loadConfiguration(dataFile);
            ConfigurationSection currentTeams = current.getConfigurationSection("teams");
            if (currentTeams != null && !currentTeams.getKeys(false).isEmpty()) {
                getLogger().info("Existing VoidCore team data found; legacy migration skipped.");
                return;
            }
            try {
                File backup = new File(getDataFolder(), "teams.yml.before-legacy-migration");
                Files.copy(dataFile.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException exception) {
                getLogger().severe("Could not back up existing teams.yml; migration cancelled: " + exception.getMessage());
                return;
            }
        }

        try {
            Files.copy(legacyFile.toPath(), dataFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            getLogger().info("Migrated " + legacyTeams.getKeys(false).size()
                    + " team(s) from plugins/ColourTeams/teams.yml.");
        } catch (IOException exception) {
            getLogger().severe("Could not migrate legacy team data: " + exception.getMessage());
        }
    }

    private void loadTeams() {
        if (!getDataFolder().exists() && !getDataFolder().mkdirs()) {
            getLogger().warning("Could not create plugin data folder.");
        }
        data = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection section = data.getConfigurationSection("teams");
        if (section == null) return;

        for (String key : section.getKeys(false)) {
            ConfigurationSection teamSection = section.getConfigurationSection(key);
            if (teamSection == null) continue;
            String name = teamSection.getString("name");
            String colour = teamSection.getString("colour");
            if (name == null || colour == null || parseColour(colour) == null) continue;
            TeamData team = new TeamData(name, colour);
            for (String rawUuid : teamSection.getStringList("members")) {
                try {
                    UUID uuid = UUID.fromString(rawUuid);
                    if (!membership.containsKey(uuid)) {
                        team.members.add(uuid);
                        membership.put(uuid, key);
                    }
                } catch (IllegalArgumentException ignored) {
                    getLogger().warning("Skipping invalid player UUID in team " + name);
                }
            }
            String owner = teamSection.getString("owner");
            if (owner != null) {
                try { team.owner = UUID.fromString(owner); } catch (IllegalArgumentException ignored) { }
            }
            if (team.owner == null && !team.members.isEmpty()) team.owner = team.members.iterator().next();
            team.activity.addAll(teamSection.getStringList("activity"));
            team.colourChangeUsed = teamSection.getBoolean("colour-change-used", false);
            teams.put(key, team);
        }
        for (Map.Entry<String, TeamData> entry : teams.entrySet()) {
            getSharedChest(entry.getKey(), entry.getValue());
        }
        removeEmptyTeams();
    }

    private void saveTeams() {
        if (data == null) data = new YamlConfiguration();
        data.set("teams", null);
        for (Map.Entry<String, TeamData> entry : teams.entrySet()) {
            String path = "teams." + entry.getKey();
            TeamData team = entry.getValue();
            data.set(path + ".name", team.name);
            data.set(path + ".colour", team.colour);
            data.set(path + ".owner", team.owner == null ? null : team.owner.toString());
            data.set(path + ".members", team.members.stream().map(UUID::toString).toList());
            data.set(path + ".activity", team.activity);
            data.set(path + ".colour-change-used", team.colourChangeUsed);
            Inventory chest = sharedChests.get(entry.getKey());
            if (chest != null) data.set(path + ".chest", chest.getContents());
        }
        try {
            data.save(dataFile);
        } catch (IOException exception) {
            getLogger().severe("Could not save teams.yml: " + exception.getMessage());
        }
    }

    private void removeEmptyTeams() {
        teams.entrySet().removeIf(entry -> entry.getValue().members.isEmpty());
        sharedChests.keySet().retainAll(teams.keySet());
    }

    private static String keyFor(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private TextColor parseColour(String input) {
        if (input == null) return null;
        String value = input.trim();
        if (value.matches("#[0-9a-fA-F]{6}")) {
            return TextColor.fromHexString(value);
        }
        String normalized = value.toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        Map<String, String> extraColours = Map.ofEntries(
                Map.entry("SILVER", "#C0C0C0"),
                Map.entry("LIGHT_GRAY", "#D3D3D3"),
                Map.entry("DARK_SILVER", "#A9A9A9"),
                Map.entry("ROSE_GOLD", "#B76E79"),
                Map.entry("GOLDEN", "#FFD700"),
                Map.entry("BRONZE", "#CD7F32"),
                Map.entry("COPPER", "#B87333"),
                Map.entry("NAVY", "#000080"),
                Map.entry("TEAL", "#008080"),
                Map.entry("TURQUOISE", "#40E0D0"),
                Map.entry("LIME", "#32CD32"),
                Map.entry("MINT", "#98FF98"),
                Map.entry("CORAL", "#FF7F50"),
                Map.entry("SALMON", "#FA8072"),
                Map.entry("PEACH", "#FFCBA4"),
                Map.entry("LAVENDER", "#E6E6FA"),
                Map.entry("VIOLET", "#8F00FF"),
                Map.entry("INDIGO", "#4B0082"),
                Map.entry("CRIMSON", "#DC143C"),
                Map.entry("MAROON", "#800000"),
                Map.entry("CHOCOLATE", "#7B3F00"),
                Map.entry("BEIGE", "#F5F5DC"),
                Map.entry("IVORY", "#FFFFF0"),
                Map.entry("CHARCOAL", "#36454F"),
                Map.entry("SLATE", "#708090")
        );
        String extraHex = extraColours.get(normalized);
        if (extraHex != null) return TextColor.fromHexString(extraHex);
        try {
            ChatColor legacy = ChatColor.valueOf(normalized);
            if (legacy.isColor()) {
                return TextColor.fromHexString(String.format("#%06X", legacy.asBungee().getColor().getRGB() & 0xFFFFFF));
            }
        } catch (IllegalArgumentException ignored) {
            // Try Adventure's named colours below.
        }
        NamedTextColor named = NamedTextColor.NAMES.value(normalized.toLowerCase(Locale.ROOT));
        if (named != null) return named;
        return null;
    }

    private String canonicalColour(String input) {
        if (input.startsWith("#")) return input.toUpperCase(Locale.ROOT);
        return input.toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
    }

    private TeamData teamOf(UUID uuid) {
        String key = membership.get(uuid);
        return key == null ? null : teams.get(key);
    }

    private void updateTeamsSidebar() {
        Scoreboard scoreboard = Bukkit.getScoreboardManager().getMainScoreboard();
        if (teamsSidebar == null || teamsSidebar.getScoreboard() == null) {
            teamsSidebar = scoreboard.getObjective("voidcore_teams");
            if (teamsSidebar == null) {
                teamsSidebar = scoreboard.registerNewObjective("voidcore_teams", Criteria.DUMMY,
                        Component.text("VOID S1", NamedTextColor.AQUA));
            }
        }
        teamsSidebar.setDisplayName("§bVOID S1");
        teamsSidebar.setDisplaySlot(DisplaySlot.SIDEBAR);

        for (String oldLine : sidebarLines) scoreboard.resetScores(oldLine);
        sidebarLines.clear();

        List<TeamData> sortedTeams = teams.values().stream()
                .sorted(Comparator.comparing(team -> team.name.toLowerCase(Locale.ROOT)))
                .toList();
        int pageSize = 13;
        int pageCount = Math.max(1, (sortedTeams.size() + pageSize - 1) / pageSize);
        int page = (int) ((System.currentTimeMillis() / 5000L) % pageCount);
        int start = page * pageSize;
        int end = Math.min(sortedTeams.size(), start + pageSize);

        if (sortedTeams.isEmpty()) {
            addSidebarLine(scoreboard, "§7No teams created yet", 1);
        } else {
            int score = pageSize;
            for (int i = start; i < end; i++) {
                TeamData team = sortedTeams.get(i);
                String leader = team.owner == null ? "Unknown" : Optional
                        .ofNullable(Bukkit.getOfflinePlayer(team.owner).getName()).orElse("Unknown");
                String line = "§b" + team.name + " §8- §f" + leader;
                addSidebarLine(scoreboard, line, score--);
            }
        }
        addSidebarLine(scoreboard, "§8Teams: " + sortedTeams.size() + "  •  " + (page + 1) + "/" + pageCount, 0);
    }

    private void addSidebarLine(Scoreboard scoreboard, String line, int score) {
        sidebarLines.add(line);
        teamsSidebar.getScore(line).setScore(score);
    }

    private void refreshPlayer(Player player) {
        TeamData teamData = teamOf(player.getUniqueId());
        if (teamData == null) {
            player.setPlayerListName(player.getName());
            return;
        }
        TextColor colour = parseColour(teamData.colour);
        Component prefix = Component.text("[" + teamData.name + "] ", colour);
        player.setPlayerListName(LegacyComponentSerializer.legacySection().serialize(prefix.append(Component.text(player.getName(), colour))));

        Scoreboard scoreboard = Bukkit.getScoreboardManager().getMainScoreboard();
        String scoreboardId = scoreboardId(teamData.name);
        Team scoreboardTeam = scoreboard.getTeam(scoreboardId);
        if (scoreboardTeam == null) scoreboardTeam = scoreboard.registerNewTeam(scoreboardId);
        scoreboardTeam.prefix(prefix);
        scoreboardTeam.color(NamedTextColor.WHITE);
        scoreboardTeam.addEntry(player.getName());
    }

    private String scoreboardId(String teamName) {
        return "ct" + Integer.toUnsignedString(keyFor(teamName).hashCode(), 36);
    }

    private void removeFromScoreboard(Player player) {
        Scoreboard scoreboard = Bukkit.getScoreboardManager().getMainScoreboard();
        for (Team scoreboardTeam : scoreboard.getTeams()) {
            if (scoreboardTeam.getName().startsWith("ct") && scoreboardTeam.hasEntry(player.getName())) {
                scoreboardTeam.removeEntry(player.getName());
            }
        }
    }

    @EventHandler
    public void onPluginListCommand(PlayerCommandPreprocessEvent event) {
        String raw = event.getMessage().trim();
        if (raw.isEmpty()) return;
        String label = raw.substring(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (!label.equals("plugins") && !label.equals("pl")
                && !label.equals("bukkit:plugins") && !label.equals("bukkit:pl")) return;

        event.setCancelled(true);
        Player player = event.getPlayer();
        player.sendMessage(Component.text("Plugins (1): ", NamedTextColor.GRAY)
                .append(Component.text("VoidCore", NamedTextColor.GREEN)));
        player.sendMessage(Component.text("Supported by VoidCore • Developer: ", NamedTextColor.DARK_GRAY)
                .append(Component.text("noizzy_fx", NamedTextColor.AQUA)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        refreshPlayer(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        teamChatToggled.remove(event.getPlayer().getUniqueId());
        removeFromScoreboard(event.getPlayer());
        saveTeams();
    }

    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        TeamData teamData = teamOf(player.getUniqueId());
        if (teamData == null) return;
        TextColor colour = parseColour(teamData.colour);
        Component formatted = Component.text("[" + teamData.name + "] ", colour)
                .append(Component.text(player.getName(), colour))
                .append(Component.text(": ", NamedTextColor.GRAY))
                .append(Component.text(event.getMessage(), NamedTextColor.WHITE));

        // AsyncPlayerChatEvent is cancelled below, so Paper will not log this message.
        // Log it here to keep team members' chat visible in the server console.
        getLogger().info("[Chat] [" + teamData.name + "] " + player.getName() + ": " + event.getMessage());

        if (teamChatToggled.contains(player.getUniqueId())) {
            event.setCancelled(true);
            Bukkit.getScheduler().runTask(this, () -> {
                for (UUID member : List.copyOf(teamData.members)) {
                    Player recipient = Bukkit.getPlayer(member);
                    if (recipient != null) recipient.sendMessage(formatted);
                }
            });
        } else {
            event.setFormat("%s");
            event.setCancelled(true);
            Bukkit.getScheduler().runTask(this, () -> {
                for (Player recipient : Bukkit.getOnlinePlayers()) {
                    recipient.sendMessage(formatted);
                }
            });
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("voidcore")) {
            if (!(sender.hasPermission("voidcore.admin") || sender.hasPermission("colourteams.admin"))) {
                sender.sendMessage("You do not have permission to use the VoidCore admin panel.");
                return true;
            }
            if (!(sender instanceof Player player)) {
                sender.sendMessage("The VoidCore admin panel can only be opened in-game.");
                return true;
            }
            if (args.length > 0) {
                player.sendMessage("Usage: /voidcore");
                return true;
            }
            openAdminMenu(player);
            return true;
        }
        if (command.getName().equalsIgnoreCase("teamchat")) {
            return handleTeamChat(sender, label, args);
        }
        if (!(sender instanceof Player player)) {
            sender.sendMessage("ᴏɴʟʏ ᴘʟᴀʏᴇʀs ᴄᴀɴ ᴜsᴇ ᴛʜɪs ᴄᴏᴍᴍᴀɴᴅ.");
            return true;
        }
        if (args.length == 0) {
            openTeamMenu(player);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "create" -> {
                if (args.length != 3) {
                    sender.sendMessage("ᴜsᴀɢᴇ: /team create <colour|#HEX> <name>");
                    return true;
                }
                TextColor parsed = parseColour(args[1]);
                if (parsed == null) {
                    sender.sendMessage("ᴜɴᴋɴᴏᴡɴ ᴄᴏʟᴏᴜʀ. ᴜsᴇ ᴀ ᴍɪɴᴇᴄʀᴀғᴛ ᴄᴏʟᴏᴜʀ ɴᴀᴍᴇ ᴏʀ #RRGGBB.");
                    return true;
                }
                String teamKey = keyFor(args[2]);
                if (teams.containsKey(teamKey)) {
                    sender.sendMessage("ᴀ ᴛᴇᴀᴍ ᴡɪᴛʜ ᴛʜᴀᴛ ɴᴀᴍᴇ ᴀʟʀᴇᴀᴅʏ ᴇxɪsᴛs.");
                    return true;
                }
                String colourKey = canonicalColour(args[1]);
                boolean used = teams.values().stream().anyMatch(t -> canonicalColour(t.colour).equalsIgnoreCase(colourKey));
                if (used) {
                    sender.sendMessage("ᴛʜᴀᴛ ᴄᴏʟᴏᴜʀ ɪs ᴀʟʀᴇᴀᴅʏ ᴜsᴇᴅ ʙʏ ᴀɴᴏᴛʜᴇʀ ᴛᴇᴀᴍ.");
                    return true;
                }
                TeamData existing = teamOf(player.getUniqueId());
                if (existing != null) {
                    sender.sendMessage("ʟᴇᴀᴠᴇ ʏᴏᴜʀ ᴄᴜʀʀᴇɴᴛ ᴛᴇᴀᴍ ʙᴇғᴏʀᴇ ᴄʀᴇᴀᴛɪɴɢ ᴀɴᴏᴛʜᴇʀ.");
                    return true;
                }
                TeamData created = new TeamData(args[2], args[1]);
                String key = keyFor(args[2]);
                teams.put(key, created);
                created.members.add(player.getUniqueId());
                created.owner = player.getUniqueId();
                membership.put(player.getUniqueId(), key);
                recordActivity(created, player.getName() + " created the team.");
                refreshPlayer(player);
                saveTeams();
                sender.sendMessage(Component.text("Created team " + created.name + ".", parsed));
            }
            case "join" -> {
                if (args.length != 2 && args.length != 3) {
                    sender.sendMessage("Usage: /team join <team> (or /team join <colour> <team>)");
                    return true;
                }
                String teamName = args.length == 2 ? args[1] : args[2];
                String key = keyFor(teamName);
                TeamData target = teams.get(key);
                if (target == null || (args.length == 3 && !canonicalColour(target.colour).equalsIgnoreCase(canonicalColour(args[1])))) {
                    sender.sendMessage("ᴛʜᴀᴛ ᴛᴇᴀᴍ ᴡᴀs ɴᴏᴛ ғᴏᴜɴᴅ. ᴄʜᴇᴄᴋ ɪᴛs ᴄᴏʟᴏᴜʀ ᴀɴᴅ ɴᴀᴍᴇ.");
                    return true;
                }
                if (teamOf(player.getUniqueId()) != null) {
                    sender.sendMessage("ʟᴇᴀᴠᴇ ʏᴏᴜʀ ᴄᴜʀʀᴇɴᴛ ᴛᴇᴀᴍ ғɪʀsᴛ ᴡɪᴛʜ /team leave.");
                    return true;
                }
                if (target.members.contains(player.getUniqueId())) {
                    sender.sendMessage("You are already in that team.");
                    return true;
                }
                if (target.owner == null || Bukkit.getPlayer(target.owner) == null) {
                    sender.sendMessage("The team owner is offline. Try again later.");
                    return true;
                }
                pendingRequests.put(player.getUniqueId(), key);
                Player ownerPlayer = Bukkit.getPlayer(target.owner);
                ownerPlayer.sendMessage(Component.text(player.getName() + " wants to join " + target.name + ". ", parseColour(target.colour)));
                ownerPlayer.sendMessage(Component.text("[ACCEPT]", NamedTextColor.GREEN)
                        .clickEvent(ClickEvent.runCommand("/team accept " + player.getName()))
                        .append(Component.text("  "))
                        .append(Component.text("[REJECT]", NamedTextColor.RED)
                                .clickEvent(ClickEvent.runCommand("/team reject " + player.getName()))));
                sender.sendMessage("Join request sent to " + target.name + "'s owner.");
            }
            case "colour", "color" -> {
                TeamData current = teamOf(player.getUniqueId());
                if (current == null || !player.getUniqueId().equals(current.owner)) {
                    sender.sendMessage("Only the team owner can change the team colour.");
                    return true;
                }
                if (current.colourChangeUsed) {
                    sender.sendMessage("Your team has already used its one-time colour change.");
                    return true;
                }
                if (args.length == 1) {
                    openColourMenu(player);
                    return true;
                }
                if (args.length != 2) {
                    sender.sendMessage("Usage: /team colour <colour|#HEX>");
                    return true;
                }
                TextColor parsed = parseColour(args[1]);
                if (parsed == null) {
                    sender.sendMessage("Unknown colour. Use a Minecraft colour, extra colour, or #RRGGBB.");
                    return true;
                }
                String newColour = canonicalColour(args[1]);
                boolean used = teams.values().stream().filter(t -> t != current)
                        .anyMatch(t -> canonicalColour(t.colour).equalsIgnoreCase(newColour));
                if (used) {
                    sender.sendMessage("That colour is already used by another team.");
                    return true;
                }
                current.colour = args[1];
                current.colourChangeUsed = true;
                for (UUID memberId : List.copyOf(current.members)) {
                    Player member = Bukkit.getPlayer(memberId);
                    if (member != null) refreshPlayer(member);
                }
                recordActivity(current, player.getName() + " changed the team colour to " + args[1] + ".");
                notifyTeam(current, "The team colour was changed to " + args[1] + ".");
                saveTeams();
                player.closeInventory();
                sender.sendMessage(Component.text("Team colour changed. This one-time change has been used.", parsed));
            }
            case "leave" -> {
                TeamData current = teamOf(player.getUniqueId());
                if (current == null) {
                    sender.sendMessage("ʏᴏᴜ ᴀʀᴇ ɴᴏᴛ ɪɴ ᴀ ᴛᴇᴀᴍ.");
                    return true;
                }
                current.members.remove(player.getUniqueId());
                membership.remove(player.getUniqueId());
                if (player.getUniqueId().equals(current.owner) && !current.members.isEmpty()) {
                    current.owner = current.members.iterator().next();
                    Player newOwner = Bukkit.getPlayer(current.owner);
                    if (newOwner != null) newOwner.sendMessage("You are now the owner of team " + current.name + ".");
                }
                recordActivity(current, player.getName() + " left the team.");
                notifyTeam(current, player.getName() + " left the team.");
                teamChatToggled.remove(player.getUniqueId());
                removeFromScoreboard(player);
                player.setPlayerListName(player.getName());
                String oldName = current.name;
                removeEmptyTeams();
                saveTeams();
                sender.sendMessage("ʏᴏᴜ ʟᴇғᴛ " + oldName + ".");
            }
            case "accept", "reject" -> {
                if (args.length != 2) {
                    sender.sendMessage("Usage: /team " + args[0] + " <player>");
                    return true;
                }
                TeamData current = teamOf(player.getUniqueId());
                if (current == null || !player.getUniqueId().equals(current.owner)) {
                    sender.sendMessage("Only the team owner can approve join requests.");
                    return true;
                }
                Player requester = Bukkit.getPlayerExact(args[1]);
                if (requester == null || !keyFor(current.name).equals(pendingRequests.get(requester.getUniqueId()))) {
                    sender.sendMessage("No pending request from that player.");
                    return true;
                }
                pendingRequests.remove(requester.getUniqueId());
                if (args[0].equalsIgnoreCase("reject")) {
                    requester.sendMessage("Your request to join " + current.name + " was rejected.");
                    sender.sendMessage("Join request rejected.");
                    return true;
                }
                if (teamOf(requester.getUniqueId()) != null) {
                    sender.sendMessage("That player has joined another team already.");
                    requester.sendMessage("Your join request could not be accepted because you are already in a team.");
                    return true;
                }
                current.members.add(requester.getUniqueId());
                membership.put(requester.getUniqueId(), keyFor(current.name));
                recordActivity(current, requester.getName() + " joined the team.");
                notifyTeam(current, requester.getName() + " joined the team.");
                refreshPlayer(requester);
                saveTeams();
                requester.sendMessage("Your request to join " + current.name + " was accepted!");
                sender.sendMessage("Accepted " + requester.getName() + "'s request.");
            }
            case "invite" -> {
                if (args.length != 2) {
                    sender.sendMessage("Usage: /team invite <player>");
                    return true;
                }
                TeamData current = teamOf(player.getUniqueId());
                if (current == null) {
                    sender.sendMessage("Join a team before inviting players.");
                    return true;
                }
                Player invited = Bukkit.getPlayerExact(args[1]);
                if (invited == null) {
                    sender.sendMessage("Player is not online.");
                    return true;
                }
                if (teamOf(invited.getUniqueId()) != null) {
                    sender.sendMessage("That player is already in a team.");
                    return true;
                }
                invited.sendMessage(Component.text(player.getName() + " invited you to join " + current.name + ".", parseColour(current.colour)));
                invited.sendMessage(Component.text("Type /team join " + current.name + " to join instantly. No accept command needed.", NamedTextColor.YELLOW));
                recordActivity(current, player.getName() + " invited " + invited.getName() + ".");
                sender.sendMessage("Invite sent to " + invited.getName() + ".");
            }
            case "kick" -> {
                if (args.length != 2) {
                    sender.sendMessage("Usage: /team kick <player>");
                    return true;
                }
                TeamData current = teamOf(player.getUniqueId());
                if (current == null || !player.getUniqueId().equals(current.owner)) {
                    sender.sendMessage("Only the team owner can kick members.");
                    return true;
                }
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null || teamOf(target.getUniqueId()) != current) {
                    sender.sendMessage("That player is not an online member of your team.");
                    return true;
                }
                if (target.getUniqueId().equals(current.owner)) {
                    sender.sendMessage("The team owner cannot be kicked.");
                    return true;
                }
                current.members.remove(target.getUniqueId());
                membership.remove(target.getUniqueId());
                teamChatToggled.remove(target.getUniqueId());
                removeFromScoreboard(target);
                target.setPlayerListName(target.getName());
                target.sendMessage("You were kicked from team " + current.name + ".");
                recordActivity(current, player.getName() + " kicked " + target.getName() + ".");
                notifyTeam(current, target.getName() + " was kicked from the team.");
                refreshPlayer(target);
                saveTeams();
                sender.sendMessage("Kicked " + target.getName() + " from the team.");
            }
            case "disable" -> {
                TeamData current = teamOf(player.getUniqueId());
                if (current == null || !player.getUniqueId().equals(current.owner)) {
                    sender.sendMessage("Only the team owner can delete the team.");
                    return true;
                }
                if (args.length != 2 || !args[1].equalsIgnoreCase("confirm")) {
                    sender.sendMessage(Component.text("This permanently deletes " + current.name + ", removes all members, and deletes its shared chest. ", NamedTextColor.RED)
                            .append(Component.text("[CONFIRM DELETE]", NamedTextColor.YELLOW)
                                    .clickEvent(ClickEvent.runCommand("/team disable confirm"))));
                    return true;
                }
                String deletedKey = membership.get(player.getUniqueId());
                List<UUID> formerMembers = List.copyOf(current.members);
                for (UUID memberId : formerMembers) {
                    membership.remove(memberId);
                    teamChatToggled.remove(memberId);
                    Player member = Bukkit.getPlayer(memberId);
                    if (member != null) {
                        removeFromScoreboard(member);
                        member.setPlayerListName(member.getName());
                        member.sendMessage("Team " + current.name + " has been deleted by its owner.");
                    }
                }
                teams.remove(deletedKey);
                sharedChests.remove(deletedKey);
                pendingRequests.entrySet().removeIf(entry -> entry.getValue().equals(deletedKey));
                saveTeams();
                sender.sendMessage("Team " + current.name + " and its shared chest have been deleted.");
            }
            case "locate" -> {
                TeamData current = teamOf(player.getUniqueId());
                if (current == null) {
                    sender.sendMessage("You must be in a team to locate teammates.");
                    return true;
                }
                sender.sendMessage(Component.text("Online teammates:", parseColour(current.colour)));
                for (UUID memberId : current.members) {
                    Player teammate = Bukkit.getPlayer(memberId);
                    if (teammate == null) continue;
                    String coords = "X: " + teammate.getLocation().getBlockX() + ", Y: "
                            + teammate.getLocation().getBlockY() + ", Z: " + teammate.getLocation().getBlockZ();
                    sender.sendMessage(Component.text(teammate.getName() + " — " + coords,
                            teammate.getUniqueId().equals(player.getUniqueId()) ? NamedTextColor.WHITE : parseColour(current.colour)));
                }
            }
            case "log" -> {
                TeamData current = teamOf(player.getUniqueId());
                if (current == null) {
                    sender.sendMessage("You must be in a team to view its activity log.");
                    return true;
                }
                sender.sendMessage(Component.text("Recent team activity:", parseColour(current.colour)));
                if (current.activity.isEmpty()) sender.sendMessage("No activity recorded yet.");
                else current.activity.stream().skip(Math.max(0, current.activity.size() - 10L)).forEach(sender::sendMessage);
            }
            case "chest" -> {
                if (args.length != 1) {
                    sender.sendMessage("ᴜsᴀɢᴇ: /team chest");
                    return true;
                }
                TeamData current = teamOf(player.getUniqueId());
                if (current == null) {
                    sender.sendMessage("ʏᴏᴜ ᴍᴜsᴛ ᴊᴏɪɴ ᴀ ᴛᴇᴀᴍ ғɪʀsᴛ.");
                    return true;
                }
                String teamKey = membership.get(player.getUniqueId());
                player.openInventory(getSharedChest(teamKey, current));
            }
            case "list" -> {
                if (teams.isEmpty()) {
                    sender.sendMessage("ᴛʜᴇʀᴇ ᴀʀᴇ ɴᴏ ᴛᴇᴀᴍs ʏᴇᴛ.");
                    return true;
                }
                sender.sendMessage(Component.text("ᴛᴇᴀᴍs (" + teams.size() + "):", NamedTextColor.GOLD));
                for (TeamData listed : teams.values()) {
                    sender.sendMessage(Component.text("• " + listed.name + " ", parseColour(listed.colour))
                            .append(Component.text("(" + listed.members.size() + ")", NamedTextColor.GRAY)));
                }
            }
            default -> sendUsage(sender);
        }
        return true;
    }

    private boolean handleTeamChat(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("ᴏɴʟʏ ᴘʟᴀʏᴇʀs ᴄᴀɴ ᴜsᴇ ᴛᴇᴀᴍ ᴄʜᴀᴛ.");
            return true;
        }
        TeamData teamData = teamOf(player.getUniqueId());
        if (teamData == null) {
            sender.sendMessage("ʏᴏᴜ ᴍᴜsᴛ ᴊᴏɪɴ ᴀ ᴛᴇᴀᴍ ғɪʀsᴛ.");
            return true;
        }
        if (args.length == 0 && label.equalsIgnoreCase("tc")) {
            UUID uuid = player.getUniqueId();
            if (teamChatToggled.remove(uuid)) {
                sender.sendMessage("ᴛᴇᴀᴍ ᴄʜᴀᴛ ᴅɪsᴀʙʟᴇᴅ. ʏᴏᴜʀ ᴍᴇssᴀɢᴇs ᴀʀᴇ ᴘᴜʙʟɪᴄ ᴀɢᴀɪɴ.");
            } else {
                teamChatToggled.add(uuid);
                sender.sendMessage("ᴛᴇᴀᴍ ᴄʜᴀᴛ ᴇɴᴀʙʟᴇᴅ. ʏᴏᴜʀ ᴍᴇssᴀɢᴇs ᴡɪʟʟ ᴏɴʟʏ ɢᴏ ᴛᴏ ʏᴏᴜʀ ᴛᴇᴀᴍ.");
            }
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage("ᴜsᴀɢᴇ: /teamchat <message> (ᴏʀ /tc ᴛᴏ ᴛᴏɢɢʟᴇ ᴛᴇᴀᴍ ᴄʜᴀᴛ)");
            return true;
        }
        Component message = Component.text("[" + teamData.name + "] ", parseColour(teamData.colour))
                .append(Component.text(player.getName(), parseColour(teamData.colour)))
                .append(Component.text(": ", NamedTextColor.GRAY))
                .append(Component.text(String.join(" ", args)));
        for (UUID member : List.copyOf(teamData.members)) {
            Player recipient = Bukkit.getPlayer(member);
            if (recipient != null) recipient.sendMessage(message);
        }
        return true;
    }


    private void openAdminMenu(Player player) {
        String yaml = """
                Type: CHEST
                Title: '&0&lVoidCore Admin'
                Layout:
                  - '#########'
                  - '#T P R S#'
                  - '####X####'
                Settings:
                  min_click_delay: 250
                Events:
                  Open:
                    - 'sound: block.beacon.activate;volume=0.5;pitch=1.2'
                Buttons:
                  '#':
                    display:
                      material: BLACK_STAINED_GLASS_PANE
                      name: ' '
                  T:
                    display:
                      material: WHITE_BANNER
                      name: '&b&lTeam Management'
                      lore:
                        - '&7Registered teams: &f%s'
                        - '&eClick to view teams'
                    actions:
                      left:
                        - 'command: team list'
                  P:
                    display:
                      material: PLAYER_HEAD
                      name: '&a&lOnline Players'
                      lore:
                        - '&7Players online: &f%s'
                        - '&eClick to view online players'
                    actions:
                      left:
                        - 'command: list'
                  R:
                    display:
                      material: WRITABLE_BOOK
                      name: '&e&lPending Requests'
                      lore:
                        - '&7Pending requests: &f%s'
                        - '&7Use team owner controls to review requests'
                        - '&eClick for help'
                    actions:
                      left:
                        - 'tell: &ePending requests are delivered directly to team owners.'
                  S:
                    display:
                      material: NETHER_STAR
                      name: '&d&lVoidCore Status'
                      lore:
                        - '&7Plugin: &aEnabled'
                        - '&7Teams: &f%s'
                        - '&7Online: &f%s'
                        - '&7Pending requests: &f%s'
                    actions:
                      left:
                        - 'tell: &bVoidCore is running. &7Use /team and /voidcore to manage the SMP.'
                  X:
                    display:
                      material: BARRIER
                      name: '&c&lClose'
                    actions:
                      left:
                        - 'close'
                """.formatted(teams.size(), Bukkit.getOnlinePlayers().size(),
                pendingRequests.size(), teams.size(), Bukkit.getOnlinePlayers().size(), pendingRequests.size());
        if (openKaMenu(player, yaml, "voidcore:admin")) return;

        Inventory menu = Bukkit.createInventory(null, 27, Component.text("VoidCore Admin"));
        menu.setItem(10, menuItem(Material.WHITE_BANNER, "Team management",
                "Teams: " + teams.size(), "Click to inspect all teams"));
        menu.setItem(12, menuItem(Material.PLAYER_HEAD, "Online players",
                "Online: " + Bukkit.getOnlinePlayers().size(), "Click to inspect online players"));
        menu.setItem(14, menuItem(Material.WRITABLE_BOOK, "Pending join requests",
                "Requests: " + pendingRequests.size(), "Click to inspect pending requests"));
        menu.setItem(16, menuItem(Material.NETHER_STAR, "VoidCore status",
                "Plugin: enabled", "Teams: " + teams.size(),
                "Online players: " + Bukkit.getOnlinePlayers().size(),
                "Pending requests: " + pendingRequests.size()));
        player.openInventory(menu);
        adminMenus.add(player.getUniqueId());
    }

    private boolean openKaMenu(Player player, String yaml, String contextId) {
        if (Bukkit.getPluginManager().getPlugin("KaMenu") == null) return false;
        try {
            Class<?> api = Class.forName("org.katacr.kamenu.api.KaMenuAPI");
            return Boolean.TRUE.equals(api.getMethod("openYaml", Player.class, String.class, String.class)
                    .invoke(null, player, yaml, contextId));
        } catch (ReflectiveOperationException | LinkageError exception) {
            getLogger().warning("Could not open KaMenu menu (" + contextId + "): " + exception.getMessage());
            return false;
        }
    }

    private void openAdminTeams(Player player) {
        Inventory menu = Bukkit.createInventory(null, 54, Component.text("VoidCore Admin: Teams"));
        int slot = 0;
        for (TeamData team : teams.values()) {
            if (slot >= 45) break;
            String ownerName = team.owner == null ? "Unknown" :
                    Optional.ofNullable(Bukkit.getOfflinePlayer(team.owner).getName()).orElse("Unknown");
            menu.setItem(slot++, menuItem(Material.WHITE_BANNER, team.name,
                    "Owner: " + ownerName, "Colour: " + team.colour,
                    "Members: " + team.members.size()));
        }
        menu.setItem(49, menuItem(Material.ARROW, "Back to admin menu"));
        player.openInventory(menu);
        adminMenus.add(player.getUniqueId());
    }

    private void openAdminPlayers(Player player) {
        Inventory menu = Bukkit.createInventory(null, 54, Component.text("VoidCore Admin: Players"));
        int slot = 0;
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (slot >= 45) break;
            TeamData team = teamOf(online.getUniqueId());
            menu.setItem(slot++, menuItem(Material.PLAYER_HEAD, online.getName(),
                    team == null ? "Team: None" : "Team: " + team.name,
                    "World: " + online.getWorld().getName()));
        }
        menu.setItem(49, menuItem(Material.ARROW, "Back to admin menu"));
        player.openInventory(menu);
        adminMenus.add(player.getUniqueId());
    }

    private void openAdminRequests(Player player) {
        Inventory menu = Bukkit.createInventory(null, 54, Component.text("VoidCore Admin: Requests"));
        int slot = 0;
        for (Map.Entry<UUID, String> request : pendingRequests.entrySet()) {
            if (slot >= 45) break;
            OfflinePlayer requester = Bukkit.getOfflinePlayer(request.getKey());
            TeamData team = teams.get(request.getValue());
            String requesterName = Optional.ofNullable(requester.getName()).orElse(request.getKey().toString());
            menu.setItem(slot++, menuItem(Material.PAPER, requesterName,
                    "Requested team: " + (team == null ? "Unknown" : team.name)));
        }
        menu.setItem(49, menuItem(Material.ARROW, "Back to admin menu"));
        player.openInventory(menu);
        adminMenus.add(player.getUniqueId());
    }

    private void openTeamMenu(Player player) {
        TeamData current = teamOf(player.getUniqueId());
        String teamList = teams.values().stream()
                .map(team -> "\"" + team.name.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(Collectors.joining(",", "[", "]"));
        String yaml = """
                Type: CHEST
                Title: '&0&lVoidCore &8| &bTeams'
                Settings:
                  min_click_delay: 250
                Layout:
                  - '#########'
                  - '#C###I###'
                  - '#########'
                  - '#TTTTTTT#'
                  - '#TTTTTTT#'
                  - '##L#K#H##'
                Buttons:
                  '#':
                    display:
                      material: BLACK_STAINED_GLASS_PANE
                      name: ' '
                  C:
                    display:
                      material: NETHER_STAR
                      name: '&b&lCreate a Team'
                      lore:
                        - '&7Create your own coloured team'
                        - '&eUse /team create <colour> <name>'
                    actions:
                      left:
                        - 'tell: &eExample: /team create aqua Phoenix'
                  I:
                    display:
                      material: BOOK
                      name: '&e&lTeam Directory'
                      lore:
                        - '&7Choose a team below to request to join'
                  T:
                    type: repeat
                    source: '%s'
                    item:
                      display:
                        material: WHITE_BANNER
                        name: '&b{item.value}'
                        lore:
                          - '&7Click to request to join'
                      actions:
                        left:
                          - 'command: team join {item.value}'
                  L:
                    display:
                      material: BARRIER
                      name: '&c&lLeave Team'
                      lore:
                        - '&7Leave your current team'
                    actions:
                      left:
                        - 'command: team leave'
                  K:
                    display:
                      material: CHEST
                      name: '&6&lTeam Chest'
                      lore:
                        - '&7Open your shared team storage'
                    actions:
                      left:
                        - 'command: team chest'
                  H:
                    display:
                      material: PAINTING
                      name: '&d&lChange Team Colour'
                      lore:
                        - '&7One-time change, team owner only'
                    actions:
                      left:
                        - 'command: team colour'
                """.formatted(teamList);
        if (openKaMenu(player, yaml, "voidcore:teams")) return;

        Inventory menu = Bukkit.createInventory(null, 54, Component.text("ᴄᴏʟᴏᴜʀᴛᴇᴀᴍs"));
        menu.setItem(0, menuItem(Material.NETHER_STAR, "ᴄʀᴇᴀᴛᴇ ᴀ ᴛᴇᴀᴍ", "Use /team create <colour> <name>"));
        menu.setItem(4, menuItem(Material.BOOK, "ᴀᴠᴀɪʟᴀʙʟᴇ ᴛᴇᴀᴍs", "Click a team to request to join"));
        if (current != null) {
            menu.setItem(45, menuItem(Material.BARRIER, "ʟᴇᴀᴠᴇ ᴛᴇᴀᴍ", "Click to leave your current team"));
            menu.setItem(46, menuItem(Material.PAINTING, "ᴄʜᴀɴɢᴇ ᴛᴇᴀᴍ ᴄᴏʟᴏᴜʀ",
                    current.colourChangeUsed ? "One-time change already used" : "Owner only — one-time change"));
            menu.setItem(49, menuItem(Material.CHEST, "ᴛᴇᴀᴍ ᴄʜᴇsᴛ", "Click to open shared storage"));
            menu.setItem(53, menuItem(Material.PAPER, "ɪɴᴠɪᴛᴇ ᴘʟᴀʏᴇʀ", "Use /team invite <player>"));
        }
        int slot = 9;
        for (TeamData team : teams.values()) {
            if (slot >= 45) break;
            menu.setItem(slot++, menuItem(Material.WHITE_BANNER, team.name, "Colour: " + team.colour, "Members: " + team.members.size(), "Click to request to join"));
        }
        teamMenus.add(player.getUniqueId());
        player.openInventory(menu);
    }

    private ItemStack menuItem(Material material, String name, String... lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            meta.setLore(Arrays.asList(lore));
            item.setItemMeta(meta);
        }
        return item;
    }

    private void openColourMenu(Player player) {
        TeamData current = teamOf(player.getUniqueId());
        if (current == null || !player.getUniqueId().equals(current.owner)) {
            player.sendMessage("Only the team owner can change the team colour.");
            return;
        }
        if (current.colourChangeUsed) {
            player.sendMessage("Your team has already used its one-time colour change.");
            return;
        }
        Inventory menu = Bukkit.createInventory(null, 54, Component.text("ᴄʜᴀɴɢᴇ ᴛᴇᴀᴍ ᴄᴏʟᴏᴜʀ"));
        List<String> colours = List.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red",
                "dark_purple", "gold", "gray", "dark_gray", "blue", "green", "aqua", "red",
                "light_purple", "yellow", "white", "silver", "light_gray", "dark_silver", "rose_gold",
                "golden", "bronze", "copper", "navy", "teal", "turquoise", "lime", "mint", "coral",
                "salmon", "peach", "lavender", "violet", "indigo", "crimson", "maroon", "chocolate",
                "beige", "ivory", "charcoal", "slate");
        int slot = 0;
        for (String colour : colours) {
            ItemStack item = new ItemStack(Material.WHITE_WOOL);
            ItemMeta meta = item.getItemMeta();
            if (meta != null) {
                meta.setDisplayName(colour);
                meta.setLore(List.of("Click to use this colour once"));
                item.setItemMeta(meta);
            }
            menu.setItem(slot++, item);
        }
        teamMenus.add(player.getUniqueId());
        player.openInventory(menu);
    }

    @EventHandler
    public void onTeamMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        boolean mainMenu = event.getView().title().equals(Component.text("ᴄᴏʟᴏᴜʀᴛᴇᴀᴍs"));
        boolean colourMenu = event.getView().title().equals(Component.text("ᴄʜᴀɴɢᴇ ᴛᴇᴀᴍ ᴄᴏʟᴏᴜʀ"));
        if (!mainMenu && !colourMenu) return;
        // Always lock the custom menu, even if its tracking set was cleared by
        // another inventory closing event (for example when opened from KaMenu).
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;
        int slot = event.getRawSlot();
        if (colourMenu) {
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null || !clicked.hasItemMeta()) return;
            String colour = clicked.getItemMeta().getDisplayName();
            if (colour == null || colour.isBlank()) return;
            player.closeInventory();
            player.performCommand("team colour " + colour);
            return;
        }
        if (!teamMenus.contains(player.getUniqueId())) return;
        if (slot == 45) {
            player.closeInventory();
            player.performCommand("team leave");
            return;
        }
        if (slot == 46) {
            player.closeInventory();
            player.performCommand("team colour");
            return;
        }
        if (slot == 49) {
            player.closeInventory();
            player.performCommand("team chest");
            return;
        }
        if (slot >= 9 && slot < 45) {
            ItemStack clicked = event.getCurrentItem();
            if (clicked == null || !clicked.hasItemMeta()) return;
            String teamName = clicked.getItemMeta().getDisplayName();
            if (teams.containsKey(keyFor(teamName))) {
                player.closeInventory();
                player.performCommand("team join " + teamName);
            }
        }
    }

    @EventHandler
    public void onAdminMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !adminMenus.contains(player.getUniqueId())) return;
        String title = event.getView().title().toString();
        if (!title.contains("VoidCore Admin")) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;

        int slot = event.getRawSlot();
        if (title.equals(Component.text("VoidCore Admin").toString())) {
            if (slot == 10) openAdminTeams(player);
            else if (slot == 12) openAdminPlayers(player);
            else if (slot == 14) openAdminRequests(player);
        } else if (slot == 49) {
            openAdminMenu(player);
        }
    }

    @EventHandler
    public void onTeamMenuClose(org.bukkit.event.inventory.InventoryCloseEvent event) {
        if (event.getPlayer() instanceof Player player) {
            teamMenus.remove(player.getUniqueId());
            adminMenus.remove(player.getUniqueId());
        }
    }

    private Inventory getSharedChest(String teamKey, TeamData team) {
        Inventory existing = sharedChests.get(teamKey);
        if (existing != null) return existing;

        Inventory chest = Bukkit.createInventory(null, 54,
                Component.text("ᴛᴇᴀᴍ ᴄʜᴇsᴛ: " + team.name));
        List<?> saved = data.getList("teams." + teamKey + ".chest");
        if (saved != null) {
            for (int slot = 0; slot < Math.min(saved.size(), chest.getSize()); slot++) {
                Object item = saved.get(slot);
                if (item instanceof ItemStack stack) chest.setItem(slot, stack);
            }
        }
        sharedChests.put(teamKey, chest);
        return chest;
    }

    @EventHandler
    public void onSharedChestClose(org.bukkit.event.inventory.InventoryCloseEvent event) {
        if (sharedChests.containsValue(event.getInventory())) {
            saveTeams();
        }
    }

    private void sendUsage(CommandSender sender) {
        sender.sendMessage("ᴛᴇᴀᴍ ᴄᴏᴍᴍᴀɴᴅs:");
        sender.sendMessage("/team create <colour|#HEX> <name>");
        sender.sendMessage("/team join <colour|#HEX> <name>");
        sender.sendMessage("/team leave");
        sender.sendMessage("/team chest");
        sender.sendMessage("/team invite <player>");
        sender.sendMessage("/team accept <player> /team reject <player>");
        sender.sendMessage("/team kick <player>");
        sender.sendMessage("/team colour (owner only; one-time change)");
        sender.sendMessage("/team locate");
        sender.sendMessage("/team log");
        sender.sendMessage("/team disable (owner only; confirm to delete)");
        sender.sendMessage("/team list");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("teamchat")) return Collections.emptyList();
        if (args.length == 1) {
            return filter(List.of("create", "join", "leave", "list", "chest", "invite", "accept", "reject", "kick", "colour", "locate", "log", "disable"), args[0]);
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("colour") || args[0].equalsIgnoreCase("color"))) {
            return filter(List.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple",
                    "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow",
                    "white", "silver", "light_gray", "dark_silver", "rose_gold", "golden", "bronze", "copper",
                    "navy", "teal", "turquoise", "lime", "mint", "coral", "salmon", "peach", "lavender",
                    "violet", "indigo", "crimson", "maroon", "chocolate", "beige", "ivory", "charcoal", "slate"), args[1]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("join")) {
            return filter(teams.values().stream().map(t -> t.name).toList(), args[1]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("create")) {
            return filter(List.of("black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple",
                    "gold", "gray", "dark_gray", "blue", "green", "aqua", "red", "light_purple",
                    "yellow", "white", "silver", "light_gray", "dark_silver", "rose_gold", "golden",
                    "bronze", "copper", "navy", "teal", "turquoise", "lime", "mint", "coral",
                    "salmon", "peach", "lavender", "violet", "indigo", "crimson", "maroon",
                    "chocolate", "beige", "ivory", "charcoal", "slate", "#FF55FF"), args[1]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("invite")) {
            return filter(Bukkit.getOnlinePlayers().stream().filter(p -> teamOf(p.getUniqueId()) == null)
                    .map(Player::getName).toList(), args[1]);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("kick")) {
            TeamData current = sender instanceof Player p ? teamOf(p.getUniqueId()) : null;
            return current == null ? Collections.emptyList() : filter(current.members.stream()
                    .filter(id -> !id.equals(current.owner)).map(Bukkit::getPlayer).filter(Objects::nonNull)
                    .map(Player::getName).toList(), args[1]);
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("accept") || args[0].equalsIgnoreCase("reject"))) {
            return filter(pendingRequests.entrySet().stream().filter(e -> sender instanceof Player p
                    && Objects.equals(e.getValue(), membership.get(p.getUniqueId())))
                    .map(e -> Bukkit.getPlayer(e.getKey())).filter(Objects::nonNull).map(Player::getName).toList(), args[1]);
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("join")) {
            return filter(teams.values().stream()
                    .filter(t -> canonicalColour(t.colour).equalsIgnoreCase(canonicalColour(args[1])))
                    .map(t -> t.name).toList(), args[2]);
        }
        return Collections.emptyList();
    }

    private void recordActivity(TeamData team, String message) {
        team.activity.add("[" + java.time.LocalTime.now().withNano(0) + "] " + message);
        while (team.activity.size() > 20) team.activity.remove(0);
    }

    private void notifyTeam(TeamData team, String message) {
        for (UUID memberId : List.copyOf(team.members)) {
            Player member = Bukkit.getPlayer(memberId);
            if (member != null) member.sendMessage(Component.text("[Team] " + message, NamedTextColor.YELLOW));
        }
    }

    private List<String> filter(List<String> values, String input) {
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT)
                .startsWith(input.toLowerCase(Locale.ROOT))).collect(Collectors.toList());
    }

    private static final class TeamData {
        private final String name;
        private String colour;
        private boolean colourChangeUsed;
        private UUID owner;
        private final Set<UUID> members = new LinkedHashSet<>();
        private final List<String> activity = new ArrayList<>();

        private TeamData(String name, String colour) {
            this.name = name;
            this.colour = colour;
        }
    }
}
