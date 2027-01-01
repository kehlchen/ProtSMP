package dev.kehlchen.protsmp;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashSet;
import java.util.Set;

public final class ProtSMP extends JavaPlugin implements Listener, CommandExecutor {
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private NamespacedKey placedBlocksKey;
    private Connection database;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        placedBlocksKey = new NamespacedKey(this, "player_placed_blocks");
        if (!openDatabase()) {
            getLogger().severe("Could not open the audit database; disabling ProtSMP.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("protsmp") != null) {
            getCommand("protsmp").setExecutor(this);
        }
        getLogger().info("ProtSMP enabled. Build protection and block audit history are active.");
    }

    @Override
    public void onDisable() {
        if (database != null) {
            try {
                database.close();
            } catch (SQLException exception) {
                getLogger().severe("Could not close the audit database: " + exception.getMessage());
            }
        }
    }

    private boolean openDatabase() {
        try {
            File folder = getDataFolder();
            if (!folder.exists() && !folder.mkdirs()) {
                getLogger().severe("Could not create plugin data directory.");
                return false;
            }
            database = DriverManager.getConnection("jdbc:sqlite:" +
                    new File(folder, "history.db").getAbsolutePath());
            try (Statement statement = database.createStatement()) {
                statement.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS block_history (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            world TEXT NOT NULL,
                            x INTEGER NOT NULL,
                            y INTEGER NOT NULL,
                            z INTEGER NOT NULL,
                            action TEXT NOT NULL,
                            material TEXT NOT NULL,
                            actor TEXT,
                            created_at INTEGER NOT NULL
                        )
                        """);
                statement.executeUpdate("""
                        CREATE INDEX IF NOT EXISTS idx_history_location
                        ON block_history(world, x, y, z, created_at)
                        """);
            }
            return true;
        } catch (SQLException exception) {
            getLogger().severe("Could not initialize SQLite history: " + exception.getMessage());
            return false;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        Set<String> entries = readPlacedBlocks(block.getChunk());
        entries.add(localKey(block));
        writePlacedBlocks(block.getChunk(), entries);
        record(block, "PLACE", block.getType(), event.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        Material previousType = block.getType();
        Set<String> entries = readPlacedBlocks(block.getChunk());
        if (entries.remove(localKey(block))) writePlacedBlocks(block.getChunk(), entries);
        record(block, "BREAK", previousType, event.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        Entity source = event.getEntity();

        if (source instanceof EnderCrystal
                && getConfig().getBoolean("explosions.disable-end-crystal-explosions", true)) {
            event.setCancelled(true);
            logPrevented("End crystal explosion", source.getLocation().getBlock());
            return;
        }

        if (!(source instanceof TNTPrimed)) {
            if (getConfig().getBoolean("explosions.disable-other-explosions", true)) {
                event.setCancelled(true);
                logPrevented("Non-TNT entity explosion (" + source.getType() + ")",
                        source.getLocation().getBlock());
            }
            return;
        }

        if (getConfig().getBoolean("explosions.tnt-natural-blocks-only", true)) {
            int before = event.blockList().size();
            event.blockList().removeIf(block -> {
                if (isPlayerPlaced(block)) return true;
                record(block, "EXPLOSION:TNT", block.getType(), null);
                return false;
            });
            int prevented = before - event.blockList().size();
            if (prevented > 0) logPrevented("TNT destruction of " + prevented
                    + " player-placed block(s)", source.getLocation().getBlock());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (event.getBlock().getType() == Material.RESPAWN_ANCHOR
                && getConfig().getBoolean("explosions.disable-respawn-anchor-explosions", true)) {
            event.setCancelled(true);
            logPrevented("Respawn anchor explosion", event.getBlock());
            return;
        }

        if (getConfig().getBoolean("explosions.disable-other-explosions", true)) {
            event.setCancelled(true);
            logPrevented("Non-TNT block explosion (" + event.getBlock().getType() + ")",
                    event.getBlock());
            return;
        }
        event.blockList().removeIf(block -> {
            if (isPlayerPlaced(block)) {
                logPrevented("Explosion blocked from destroying a player-placed block", block);
                return true;
            }
            record(block, "EXPLOSION:" + event.getBlock().getType(),
                    block.getType(), null);
            return false;
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (getConfig().getBoolean("environment.protect-player-blocks-from-fire", true)
                && isPlayerPlaced(event.getBlock())) {
            event.setCancelled(true);
            logPrevented("Fire burning a player-placed block", event.getBlock());
            return;
        }
        record(event.getBlock(), "BURN", event.getBlock().getType(), null);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockIgnite(BlockIgniteEvent event) {
        if (getConfig().getBoolean("environment.protect-player-blocks-from-fire", true)
                && isPlayerPlaced(event.getBlock())) {
            event.setCancelled(true);
            logPrevented("Fire ignition on a player-placed block", event.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLiquidFlow(BlockFromToEvent event) {
        if (!getConfig().getBoolean("environment.prevent-lava-casts", true)
                || event.getBlock().getType() != Material.LAVA) return;

        Block source = event.getBlock();
        Block target = event.getToBlock();
        boolean touchesBuild = isPlayerPlaced(source) || isPlayerPlaced(target)
                || isPlayerPlaced(target.getRelative(0, -1, 0));
        if (touchesBuild) {
            event.setCancelled(true);
            logPrevented("Lava flow/cast near a player-placed block", target);
        }
    }

    private boolean openDatabaseForQuery() {
        return database != null;
    }

    private void record(Block block, String action, Material material, String actor) {
        if (database == null) return;
        String sql = "INSERT INTO block_history(world,x,y,z,action,material,actor,created_at) " +
                "VALUES(?,?,?,?,?,?,?,?)";
        try (PreparedStatement statement = database.prepareStatement(sql)) {
            statement.setString(1, block.getWorld().getName());
            statement.setInt(2, block.getX());
            statement.setInt(3, block.getY());
            statement.setInt(4, block.getZ());
            statement.setString(5, action);
            statement.setString(6, material.name());
            statement.setString(7, actor);
            statement.setLong(8, Instant.now().getEpochSecond());
            statement.executeUpdate();
        } catch (SQLException exception) {
            getLogger().warning("Failed to record block history: " + exception.getMessage());
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || !args[0].equalsIgnoreCase("lookup")) {
            sender.sendMessage("§eUsage: /protsmp lookup [radius] or /protsmp lookup <x> <y> <z> [radius]");
            return true;
        }
        if (!sender.hasPermission("protsmp.lookup")) {
            sender.sendMessage("§cYou do not have permission to inspect block history.");
            return true;
        }

        Location center;
        int radius = 5;
        try {
            if (args.length == 1 || args.length == 2) {
                if (!(sender instanceof org.bukkit.entity.Player player)) {
                    sender.sendMessage("§cConsole usage: /protsmp lookup <x> <y> <z> [radius]");
                    return true;
                }
                center = player.getLocation();
                if (args.length == 2) radius = Integer.parseInt(args[1]);
            } else if (args.length == 4 || args.length == 5) {
                if (!(sender instanceof org.bukkit.entity.Player player)) {
                    sender.sendMessage("§cConsole lookup requires a world context; use in-game coordinates.");
                    return true;
                }
                center = player.getLocation().clone();
                center.setX(Integer.parseInt(args[1]));
                center.setY(Integer.parseInt(args[2]));
                center.setZ(Integer.parseInt(args[3]));
                if (args.length == 5) radius = Integer.parseInt(args[4]);
            } else {
                sender.sendMessage("§cInvalid arguments. See /protsmp lookup.");
                return true;
            }
        } catch (NumberFormatException exception) {
            sender.sendMessage("§cCoordinates and radius must be whole numbers.");
            return true;
        }

        if (radius < 1 || radius > 32) {
            sender.sendMessage("§cRadius must be between 1 and 32 blocks.");
            return true;
        }
        showHistory(sender, center, radius);
        return true;
    }

    private void showHistory(CommandSender sender, Location center, int radius) {
        if (!openDatabaseForQuery()) {
            sender.sendMessage("§cHistory database is unavailable.");
            return;
        }
        String sql = """
                SELECT x,y,z,action,material,actor,created_at
                FROM block_history
                WHERE world=? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ?
                  AND z BETWEEN ? AND ?
                ORDER BY created_at DESC, id DESC
                LIMIT 20
                """;
        int found = 0;
        try (PreparedStatement statement = database.prepareStatement(sql)) {
            statement.setString(1, center.getWorld().getName());
            statement.setInt(2, center.getBlockX() - radius);
            statement.setInt(3, center.getBlockX() + radius);
            statement.setInt(4, center.getBlockY() - radius);
            statement.setInt(5, center.getBlockY() + radius);
            statement.setInt(6, center.getBlockZ() - radius);
            statement.setInt(7, center.getBlockZ() + radius);
            try (ResultSet results = statement.executeQuery()) {
                while (results.next()) {
                    found++;
                    String actor = results.getString("actor");
                    if (actor == null) actor = "Environment";
                    sender.sendMessage("§7[" + TIME_FORMAT.format(
                            Instant.ofEpochSecond(results.getLong("created_at"))) + "] §f"
                            + results.getString("action") + " §e" + results.getString("material")
                            + " §7at §f" + results.getInt("x") + " "
                            + results.getInt("y") + " " + results.getInt("z")
                            + " §7by §b" + actor);
                }
            }
        } catch (SQLException exception) {
            sender.sendMessage("§cCould not query block history.");
            getLogger().warning("History lookup failed: " + exception.getMessage());
            return;
        }
        if (found == 0) sender.sendMessage("§7No recorded block changes found in that area.");
        else sender.sendMessage("§aShowing " + found + " recent history entries.");
    }

    private boolean isPlayerPlaced(Block block) {
        return readPlacedBlocks(block.getChunk()).contains(localKey(block));
    }

    private Set<String> readPlacedBlocks(Chunk chunk) {
        String stored = chunk.getPersistentDataContainer()
                .get(placedBlocksKey, PersistentDataType.STRING);
        Set<String> result = new LinkedHashSet<>();
        if (stored != null && !stored.isBlank()) {
            for (String entry : stored.split(";")) {
                if (!entry.isBlank()) result.add(entry);
            }
        }
        return result;
    }

    private void writePlacedBlocks(Chunk chunk, Set<String> entries) {
        if (entries.isEmpty()) {
            chunk.getPersistentDataContainer().remove(placedBlocksKey);
        } else {
            chunk.getPersistentDataContainer().set(placedBlocksKey, PersistentDataType.STRING,
                    String.join(";", entries));
        }
    }

    private String localKey(Block block) {
        return (block.getX() & 15) + "," + block.getY() + "," + (block.getZ() & 15);
    }

    private void logPrevented(String reason, Block block) {
        if (!getConfig().getBoolean("logging.prevented-actions", true)) return;
        getLogger().info("Prevented " + reason + " at " + block.getWorld().getName()
                + " " + block.getX() + " " + block.getY() + " " + block.getZ() + ".");
    }
}
