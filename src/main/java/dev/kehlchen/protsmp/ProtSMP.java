package dev.kehlchen.protsmp;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.Furnace;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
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
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Hanging;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.block.Action;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Inventory;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class ProtSMP extends JavaPlugin implements Listener, CommandExecutor {
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());
    private NamespacedKey placedBlocksKey;
    private Connection writerDatabase;
    private ExecutorService databaseWriter;
    private final Map<UUID, PendingOperation> pendingOperations = new HashMap<>();
    private record Change(int x, int y, int z, String expected, String target,
                          String expectedData, String targetData, String targetTile) {}
    private record PendingOperation(List<Change> changes, boolean restore, long expiresAt) {}
    private record InventoryChange(int x, int y, int z, String before, String after) {}
    private record PendingInventory(String world, List<InventoryChange> changes, long expiresAt) {}
    private final Map<UUID, PendingInventory> pendingInventories = new HashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        placedBlocksKey = new NamespacedKey(this, "player_placed_blocks");
        if (!openDatabase()) {
            getLogger().severe("Could not open the audit database; disabling ProtSMP.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        databaseWriter = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "ProtSMP-Database-Writer");
            thread.setDaemon(true);
            return thread;
        });
        getServer().getPluginManager().registerEvents(this, this);
        if (getCommand("protsmp") != null) getCommand("protsmp").setExecutor(this);
        getLogger().info("ProtSMP enabled. Protection, inspection and history logging are active.");
    }

    @Override
    public void onDisable() {
        if (databaseWriter != null) {
            databaseWriter.shutdown();
            try {
                if (!databaseWriter.awaitTermination(10, TimeUnit.SECONDS)) {
                    databaseWriter.shutdownNow();
                    getLogger().warning("Database writer did not finish within 10 seconds.");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                databaseWriter.shutdownNow();
            }
        }
        if (writerDatabase != null) {
            try { writerDatabase.close(); }
            catch (SQLException exception) { getLogger().severe("Could not close SQLite: " + exception.getMessage()); }
        }
    }

    private boolean openDatabase() {
        try {
            File folder = getDataFolder();
            if (!folder.exists() && !folder.mkdirs()) return false;
            writerDatabase = DriverManager.getConnection("jdbc:sqlite:" + new File(folder, "history.db").getAbsolutePath());
            try (Statement statement = writerDatabase.createStatement()) {
                statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS block_history (
                      id INTEGER PRIMARY KEY AUTOINCREMENT, world TEXT NOT NULL,
                      x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
                      action TEXT NOT NULL, material TEXT NOT NULL, actor TEXT,
                      created_at INTEGER NOT NULL, before_material TEXT, after_material TEXT,
                      before_data TEXT, after_data TEXT, before_tile TEXT, after_tile TEXT
                    )""");
                statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS entity_history (
                      id INTEGER PRIMARY KEY AUTOINCREMENT, world TEXT NOT NULL,
                      x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
                      entity_uuid TEXT NOT NULL, entity_type TEXT NOT NULL,
                      action TEXT NOT NULL, actor TEXT, details TEXT,
                      created_at INTEGER NOT NULL
                    )""");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_entity_location ON entity_history(world,x,y,z,created_at)");
                statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS inventory_history (
                      id INTEGER PRIMARY KEY AUTOINCREMENT, world TEXT NOT NULL,
                      x INTEGER NOT NULL, y INTEGER NOT NULL, z INTEGER NOT NULL,
                      action TEXT NOT NULL, item TEXT NOT NULL, amount INTEGER NOT NULL,
                      actor TEXT NOT NULL, created_at INTEGER NOT NULL,
                      before_contents TEXT, after_contents TEXT
                    )""");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_history_location ON block_history(world,x,y,z,created_at)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_history_actor ON block_history(actor,created_at)");
                statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_inventory_location ON inventory_history(world,x,y,z,created_at)");
            }
            ensureColumn("before_material", "TEXT");
            ensureColumn("after_material", "TEXT");
            ensureColumn("before_data", "TEXT");
            ensureColumn("after_data", "TEXT");
            ensureColumn("before_tile", "TEXT");
            ensureColumn("after_tile", "TEXT");
            ensureInventoryColumn("before_contents", "TEXT");
            ensureInventoryColumn("after_contents", "TEXT");
            return true;
        } catch (SQLException exception) {
            getLogger().severe("Could not initialize SQLite history: " + exception.getMessage());
            return false;
        }
    }

    private void ensureInventoryColumn(String name, String type) throws SQLException {
        boolean exists = false;
        try (Statement statement = writerDatabase.createStatement();
             ResultSet columns = statement.executeQuery("PRAGMA table_info(inventory_history)")) {
            while (columns.next()) if (name.equalsIgnoreCase(columns.getString("name"))) exists = true;
        }
        if (!exists) try (Statement statement = writerDatabase.createStatement()) {
            statement.executeUpdate("ALTER TABLE inventory_history ADD COLUMN " + name + " " + type);
        }
    }

    private void ensureColumn(String name, String type) throws SQLException {
        boolean exists = false;
        try (Statement statement = writerDatabase.createStatement();
             ResultSet columns = statement.executeQuery("PRAGMA table_info(block_history)")) {
            while (columns.next()) if (name.equalsIgnoreCase(columns.getString("name"))) exists = true;
        }
        if (!exists) try (Statement statement = writerDatabase.createStatement()) {
            statement.executeUpdate("ALTER TABLE block_history ADD COLUMN " + name + " " + type);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        Set<String> entries = readPlacedBlocks(block.getChunk());
        entries.add(localKey(block));
        writePlacedBlocks(block.getChunk(), entries);
        recordBlock(block, "PLACE", Material.AIR, block.getType(), null, block.getBlockData().getAsString(),
                null, serializeTile(block.getState()), event.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        Material previous = block.getType();
        String previousData = block.getBlockData().getAsString();
        Set<String> entries = readPlacedBlocks(block.getChunk());
        if (entries.remove(localKey(block))) writePlacedBlocks(block.getChunk(), entries);
        recordBlock(block, "BREAK", previous, Material.AIR, previousData, null,
                serializeTile(block.getState()), null, event.getPlayer().getName());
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
                logPrevented("Non-TNT entity explosion (" + source.getType() + ")", source.getLocation().getBlock());
            }
            return;
        }
        if (getConfig().getBoolean("explosions.tnt-natural-blocks-only", true)) {
            int before = event.blockList().size();
            event.blockList().removeIf(block -> {
                if (isPlayerPlaced(block)) return true;
                String data = block.getBlockData().getAsString();
                recordBlock(block, "EXPLOSION:TNT", block.getType(), Material.AIR, data, null,
                        serializeTile(block.getState()), null, null);
                return false;
            });
            int prevented = before - event.blockList().size();
            if (prevented > 0) logPrevented("TNT destruction of " + prevented + " player-placed block(s)",
                    source.getLocation().getBlock());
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
            logPrevented("Non-TNT block explosion (" + event.getBlock().getType() + ")", event.getBlock());
            return;
        }
        event.blockList().removeIf(block -> {
            if (isPlayerPlaced(block)) {
                logPrevented("Explosion blocked from destroying a player-placed block", block);
                return true;
            }
            recordBlock(block, "EXPLOSION:" + event.getBlock().getType(), block.getType(), Material.AIR,
                    block.getBlockData().getAsString(), null, serializeTile(block.getState()), null, null);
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
        Block block = event.getBlock();
        recordBlock(block, "BURN", block.getType(), Material.AIR, block.getBlockData().getAsString(), null,
                serializeTile(block.getState()), null, null);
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
        if (isPlayerPlaced(source) || isPlayerPlaced(target) || isPlayerPlaced(target.getRelative(0, -1, 0))) {
            event.setCancelled(true);
            logPrevented("Lava flow/cast near a player-placed block", target);
        }
    }

    private String serializeInventory(Inventory inventory) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("contents", Arrays.asList(inventory.getContents()));
        return yaml.saveToString();
    }

    private ItemStack[] deserializeInventory(String serialized, int size) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(serialized));
        List<?> contents = yaml.getList("contents");
        ItemStack[] result = new ItemStack[size];
        if (contents != null) for (int i = 0; i < Math.min(size, contents.size()); i++) {
            Object value = contents.get(i);
            if (value instanceof ItemStack item) result[i] = item.clone();
        }
        return result;
    }

    private String serializeTile(BlockState state) {
        YamlConfiguration yaml = new YamlConfiguration();
        if (state instanceof Furnace furnace) {
            yaml.set("kind", "furnace");
            yaml.set("contents", Arrays.asList(furnace.getInventory().getContents()));
            yaml.set("burn-time", furnace.getBurnTime());
            yaml.set("cook-time", furnace.getCookTime());
            yaml.set("cook-time-total", furnace.getCookTimeTotal());
        } else if (state instanceof Container container) {
            yaml.set("kind", "container");
            yaml.set("contents", Arrays.asList(container.getInventory().getContents()));
        } else if (state instanceof Sign sign) {
            yaml.set("kind", "sign");
            yaml.set("lines", sign.getLines());
        } else if (state instanceof CreatureSpawner spawner) {
            yaml.set("kind", "spawner");
            yaml.set("entity", spawner.getSpawnedType() == null ? null : spawner.getSpawnedType().name());
            yaml.set("delay", spawner.getDelay());
            yaml.set("min-delay", spawner.getMinSpawnDelay());
            yaml.set("max-delay", spawner.getMaxSpawnDelay());
            yaml.set("count", spawner.getSpawnCount());
            yaml.set("range", spawner.getSpawnRange());
            yaml.set("nearby", spawner.getMaxNearbyEntities());
        } else return null;
        return yaml.saveToString();
    }

    private void restoreTile(Block block, String serialized) {
        if (serialized == null || serialized.isBlank()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new StringReader(serialized));
        BlockState state = block.getState();
        String kind = yaml.getString("kind", "");
        if (kind.equals("furnace") && state instanceof Furnace furnace) {
            List<?> contents = yaml.getList("contents");
            ItemStack[] items = new ItemStack[furnace.getInventory().getSize()];
            if (contents != null) for (int i = 0; i < Math.min(items.length, contents.size()); i++) {
                Object value = contents.get(i);
                if (value instanceof ItemStack item) items[i] = item.clone();
            }
            furnace.getInventory().setContents(items);
            furnace.setBurnTime((short) yaml.getInt("burn-time"));
            furnace.setCookTime((short) yaml.getInt("cook-time"));
            furnace.setCookTimeTotal(yaml.getInt("cook-time-total"));
        } else if (kind.equals("container") && state instanceof Container container) {
            List<?> contents = yaml.getList("contents");
            ItemStack[] items = new ItemStack[container.getInventory().getSize()];
            if (contents != null) for (int i = 0; i < Math.min(items.length, contents.size()); i++) {
                Object value = contents.get(i);
                if (value instanceof ItemStack item) items[i] = item.clone();
            }
            container.getInventory().setContents(items);
        } else if (kind.equals("sign") && state instanceof Sign sign) {
            List<String> lines = yaml.getStringList("lines");
            for (int i = 0; i < Math.min(4, lines.size()); i++) sign.setLine(i, lines.get(i));
        } else if (kind.equals("spawner") && state instanceof CreatureSpawner spawner) {
            String entity = yaml.getString("entity");
            if (entity != null) try { spawner.setSpawnedType(org.bukkit.entity.EntityType.valueOf(entity)); }
            catch (IllegalArgumentException ignored) { }
            spawner.setDelay(yaml.getInt("delay"));
            spawner.setMinSpawnDelay(yaml.getInt("min-delay"));
            spawner.setMaxSpawnDelay(yaml.getInt("max-delay"));
            spawner.setSpawnCount(yaml.getInt("count"));
            spawner.setSpawnRange(yaml.getInt("range"));
            spawner.setMaxNearbyEntities(yaml.getInt("nearby"));
        } else return;
        state.update(true, false);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntitySpawn(EntitySpawnEvent event) {
        if (getConfig().getBoolean("history.entity-events", true))
            recordEntity(event.getEntity(), "SPAWN", null, event.getEntity().getType().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDeath(EntityDeathEvent event) {
        if (getConfig().getBoolean("history.entity-events", true)) {
            Player killer = event.getEntity().getKiller();
            recordEntity(event.getEntity(), "DEATH", killer == null ? null : killer.getName(),
                    "drops=" + event.getDrops().size() + ",xp=" + event.getDroppedExp());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityInteract(PlayerInteractEntityEvent event) {
        if (getConfig().getBoolean("history.entity-events", true))
            recordEntity(event.getRightClicked(), "INTERACT", event.getPlayer().getName(), "right-click");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHangingPlace(HangingPlaceEvent event) {
        if (getConfig().getBoolean("history.entity-events", true))
            recordEntity(event.getEntity(), "PLACE", event.getPlayer().getName(), "hanging-entity");
    }

    private void recordEntity(Entity entity, String action, String actor, String details) {
        if (databaseWriter == null) return;
        Location location = entity.getLocation();
        String world = location.getWorld().getName();
        int x = location.getBlockX(), y = location.getBlockY(), z = location.getBlockZ();
        String uuid = entity.getUniqueId().toString();
        String type = entity.getType().name();
        long time = Instant.now().getEpochSecond();
        databaseWriter.execute(() -> {
            try (PreparedStatement statement = writerDatabase.prepareStatement(
                    "INSERT INTO entity_history(world,x,y,z,entity_uuid,entity_type,action,actor,details,created_at) VALUES(?,?,?,?,?,?,?,?,?,?)")) {
                statement.setString(1, world); statement.setInt(2, x); statement.setInt(3, y); statement.setInt(4, z);
                statement.setString(5, uuid); statement.setString(6, type); statement.setString(7, action);
                statement.setString(8, actor); statement.setString(9, details); statement.setLong(10, time);
                statement.executeUpdate();
            } catch (SQLException exception) { getLogger().warning("Entity history write failed: " + exception.getMessage()); }
        });
    }

    private void recordEnvironmentalChange(Block block, String action, Material after, String afterData) {
        recordBlock(block, action, block.getType(), after, block.getBlockData().getAsString(),
                afterData, serializeTile(block.getState()), null, null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent event) {
        recordEnvironmentalChange(event.getBlock(), "FORM", event.getNewState().getType(),
                event.getNewState().getBlockData().getAsString());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        recordEnvironmentalChange(event.getBlock(), "FADE", event.getNewState().getType(),
                event.getNewState().getBlockData().getAsString());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockGrow(BlockGrowEvent event) {
        recordEnvironmentalChange(event.getBlock(), "GROW", event.getNewState().getType(),
                event.getNewState().getBlockData().getAsString());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockSpread(BlockSpreadEvent event) {
        recordEnvironmentalChange(event.getBlock(), "SPREAD", event.getNewState().getType(),
                event.getNewState().getBlockData().getAsString());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        Block block = event.getBlock();
        recordBlock(block, "ENTITY_CHANGE:" + event.getEntity().getType().name(), block.getType(), event.getTo(),
                block.getBlockData().getAsString(), event.getTo().createBlockData().getAsString(),
                serializeTile(block.getState()), null, null);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        if (event.getEntity() instanceof ItemFrame frame) {
            Block block = frame.getLocation().getBlock();
            recordBlock(block, "ITEM_FRAME_BREAK", block.getType(), block.getType(),
                    block.getBlockData().getAsString(), block.getBlockData().getAsString(),
                    null, null, event.getRemover().getName() + ":ITEM_FRAME");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSignChange(SignChangeEvent event) {
        if (!getConfig().getBoolean("history.sign-edits", true)) return;
        Block block = event.getBlock();
        YamlConfiguration after = new YamlConfiguration();
        after.set("kind", "sign");
        after.set("lines", event.getLines());
        recordBlock(block, "SIGN_EDIT", block.getType(), block.getType(),
                block.getBlockData().getAsString(), block.getBlockData().getAsString(),
                serializeTile(block.getState()), after.saveToString(), event.getPlayer().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!getConfig().getBoolean("history.inventory-events", true)) return;
        if (!(event.getWhoClicked() instanceof Player player) || event.getClickedInventory() == null
                || event.getClickedInventory() != event.getView().getTopInventory()) return;
        Location location = event.getView().getTopInventory().getLocation();
        if (location == null || location.getBlock() == null) return;
        ItemStack item = event.getCurrentItem();
        String itemType = item == null || item.getType().isAir() ? "UNKNOWN" : item.getType().name();
        int amount = item == null ? 0 : item.getAmount();
        Inventory inventory = event.getView().getTopInventory();
        String before = serializeInventory(inventory);
        getServer().getScheduler().runTask(this, () -> {
            String after = serializeInventory(inventory);
            if (!before.equals(after)) recordInventory(location.getBlock(),
                    "CLICK:" + event.getAction().name(), itemType, amount, player.getName(), before, after);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!getConfig().getBoolean("history.inventory-events", true)) return;
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Location location = event.getView().getTopInventory().getLocation();
        if (location == null || location.getBlock() == null) return;
        ItemStack item = event.getOldCursor();
        Inventory inventory = event.getView().getTopInventory();
        String before = serializeInventory(inventory);
        getServer().getScheduler().runTask(this, () -> {
            String after = serializeInventory(inventory);
            if (!before.equals(after)) recordInventory(location.getBlock(), "DRAG",
                    item == null ? "UNKNOWN" : item.getType().name(), item == null ? 0 : item.getAmount(),
                    player.getName(), before, after);
        });
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInspectInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getClickedBlock() == null) return;
        Player player = event.getPlayer();
        if (!player.hasPermission("protsmp.inspect") || !player.hasMetadata("protsmp.inspect")) return;
        event.setCancelled(true);
        showBlockHistory(player, event.getClickedBlock());
    }

    private void recordBlock(Block block, String action, Material before, Material after,
                             String beforeData, String afterData, String beforeTile, String afterTile, String actor) {
        if (databaseWriter == null) return;
        String world = block.getWorld().getName();
        int x = block.getX(), y = block.getY(), z = block.getZ();
        long time = Instant.now().getEpochSecond();
        databaseWriter.execute(() -> {
            String sql = "INSERT INTO block_history(world,x,y,z,action,material,actor,created_at,before_material,after_material,before_data,after_data,before_tile,after_tile) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
            try (PreparedStatement statement = writerDatabase.prepareStatement(sql)) {
                statement.setString(1, world); statement.setInt(2, x); statement.setInt(3, y); statement.setInt(4, z);
                statement.setString(5, action); statement.setString(6, before.name()); statement.setString(7, actor);
                statement.setLong(8, time); statement.setString(9, before.name()); statement.setString(10, after.name());
                statement.setString(11, beforeData); statement.setString(12, afterData);
                statement.setString(13, beforeTile); statement.setString(14, afterTile);
                statement.executeUpdate();
            } catch (SQLException exception) { getLogger().warning("History write failed: " + exception.getMessage()); }
        });
    }

    private void recordInventory(Block block, String action, String item, int amount, String actor,
                                  String beforeContents, String afterContents) {
        if (databaseWriter == null) return;
        String world = block.getWorld().getName();
        int x = block.getX(), y = block.getY(), z = block.getZ();
        long time = Instant.now().getEpochSecond();
        databaseWriter.execute(() -> {
            try (PreparedStatement statement = writerDatabase.prepareStatement(
                    "INSERT INTO inventory_history(world,x,y,z,action,item,amount,actor,created_at,before_contents,after_contents) VALUES(?,?,?,?,?,?,?,?,?,?,?)")) {
                statement.setString(1, world); statement.setInt(2, x); statement.setInt(3, y); statement.setInt(4, z);
                statement.setString(5, action); statement.setString(6, item); statement.setInt(7, amount);
                statement.setString(8, actor); statement.setLong(9, time);
                statement.setString(10, beforeContents); statement.setString(11, afterContents);
                statement.executeUpdate();
            } catch (SQLException exception) { getLogger().warning("Inventory history write failed: " + exception.getMessage()); }
        });
    }

    private Connection openReadConnection() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + new File(getDataFolder(), "history.db").getAbsolutePath());
    }

    private record Filter(String actor, String action, long since, int limit) {}

    private Filter parseFilter(String[] args, int start, int defaultLimit) {
        String actor = null, action = null;
        long since = 0;
        int limit = defaultLimit;
        for (int i = start; i < args.length; i++) {
            String[] pair = args[i].split("=", 2);
            if (pair.length != 2) throw new IllegalArgumentException("Expected key=value filters.");
            switch (pair[0].toLowerCase(Locale.ROOT)) {
                case "player" -> actor = pair[1];
                case "action" -> action = pair[1].toUpperCase(Locale.ROOT);
                case "since" -> since = Instant.now().minusSeconds(parseDuration(pair[1])).getEpochSecond();
                case "limit" -> limit = Integer.parseInt(pair[1]);
                default -> throw new IllegalArgumentException("Unknown filter: " + pair[0]);
            }
        }
        if (limit < 1 || limit > 1000) throw new IllegalArgumentException("Limit must be 1-1000.");
        return new Filter(actor, action, since, limit);
    }

    private long parseDuration(String input) {
        String value = input.toLowerCase(Locale.ROOT);
        long multiplier = 1;
        if (value.endsWith("m")) multiplier = 60;
        else if (value.endsWith("h")) multiplier = 3600;
        else if (value.endsWith("d")) multiplier = 86400;
        else throw new IllegalArgumentException("Duration must use m, h or d (for example 30m, 2h, 7d).");
        return Math.multiplyExact(Long.parseLong(value.substring(0, value.length() - 1)), multiplier);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) { sendUsage(sender); return true; }
        if (args[0].equalsIgnoreCase("inspect")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
            if (!player.hasPermission("protsmp.inspect")) { sender.sendMessage("§cNo permission."); return true; }
            if (player.hasMetadata("protsmp.inspect")) {
                player.removeMetadata("protsmp.inspect", this);
                player.sendMessage("§eInspect mode disabled.");
            } else {
                player.setMetadata("protsmp.inspect", new org.bukkit.metadata.FixedMetadataValue(this, true));
                player.sendMessage("§aInspect mode enabled. Right-click a block to view its history.");
            }
            return true;
        }
        if (args[0].equalsIgnoreCase("lookup")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Lookup is currently player-only."); return true; }
            if (!sender.hasPermission("protsmp.lookup")) { sender.sendMessage("§cNo permission."); return true; }
            int radius = 5, filterStart = 1;
            try {
                if (args.length > 1 && !args[1].contains("=")) { radius = Integer.parseInt(args[1]); filterStart = 2; }
                if (radius < 1 || radius > 32) throw new IllegalArgumentException("Radius must be 1-32.");
                showHistory(sender, player.getLocation(), radius, parseFilter(args, filterStart, 20));
            } catch (IllegalArgumentException exception) { sender.sendMessage("§c" + exception.getMessage()); }
            return true;
        }
        if (args[0].equalsIgnoreCase("confirm")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
            PendingOperation pending = pendingOperations.remove(player.getUniqueId());
            if (pending != null && pending.expiresAt() >= System.currentTimeMillis()) {
                executeChanges(player, pending);
                return true;
            }
            PendingInventory inventoryPending = pendingInventories.remove(player.getUniqueId());
            if (inventoryPending != null && inventoryPending.expiresAt() >= System.currentTimeMillis()) {
                executeInventoryRollback(player, inventoryPending);
                return true;
            }
            sender.sendMessage("§cNo pending operation. Prepare a rollback or restore first.");
            return true;
        }
        if (args[0].equalsIgnoreCase("cancel")) {
            if (sender instanceof Player player) {
                boolean hadPending = pendingOperations.remove(player.getUniqueId()) != null;
                hadPending |= pendingInventories.remove(player.getUniqueId()) != null;
                sender.sendMessage(hadPending ? "§ePending operation cancelled." : "§7No pending operation.");
            } else sender.sendMessage("§cPlayers only.");
            return true;
        }
        if (args[0].equalsIgnoreCase("rollback") || args[0].equalsIgnoreCase("restore")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Players only."); return true; }
            if (!sender.hasPermission("protsmp.rollback")) { sender.sendMessage("§cNo permission."); return true; }
            int radius = 5, filterStart = 1;
            try {
                if (args.length > 1 && !args[1].contains("=")) { radius = Integer.parseInt(args[1]); filterStart = 2; }
                if (radius < 1 || radius > 32) throw new IllegalArgumentException("Radius must be 1-32.");
                Filter filter = parseFilter(args, filterStart, 100);
                applyHistory(player, radius, filter, args[0].equalsIgnoreCase("restore"));
            } catch (IllegalArgumentException exception) { sender.sendMessage("§c" + exception.getMessage()); }
            return true;
        }
        if (args[0].equalsIgnoreCase("entities")) {
            if (!(sender instanceof Player player) || !sender.hasPermission("protsmp.lookup")) {
                sender.sendMessage("§cPlayers with lookup permission only."); return true;
            }
            int radius = args.length > 1 ? Integer.parseInt(args[1]) : 5;
            showEntityHistory(sender, player.getLocation(), radius);
            return true;
        }
        if (args[0].equalsIgnoreCase("inventoryrollback")) {
            if (!(sender instanceof Player player) || !sender.hasPermission("protsmp.rollback")) {
                sender.sendMessage("§cPlayers with rollback permission only."); return true;
            }
            int radius = args.length > 1 ? Integer.parseInt(args[1]) : 5;
            if (radius < 1 || radius > 32) { sender.sendMessage("§cRadius must be 1-32."); return true; }
            prepareInventoryRollback(player, radius);
            return true;
        }
        if (args[0].equalsIgnoreCase("inventory")) {
            if (!(sender instanceof Player player) || !sender.hasPermission("protsmp.lookup")) {
                sender.sendMessage("§cPlayers with lookup permission only."); return true;
            }
            int radius = args.length > 1 ? Integer.parseInt(args[1]) : 5;
            showInventoryHistory(sender, player.getLocation(), radius);
            return true;
        }
        sendUsage(sender);
        return true;
    }

    private void sendUsage(CommandSender sender) {
        sender.sendMessage("§e/protsmp inspect");
        sender.sendMessage("§e/protsmp lookup [radius] [player=name] [action=PLACE] [since=2h] [limit=20]");
        sender.sendMessage("§e/protsmp rollback|restore [radius] [player=name] [action=BREAK] [since=2d] [limit=100]");
        sender.sendMessage("§e/protsmp confirm | cancel");
        sender.sendMessage("§e/protsmp inventory [radius]");
        sender.sendMessage("§e/protsmp entities [radius]");
        sender.sendMessage("§e/protsmp inventoryrollback [radius]");
    }

    private void showHistory(CommandSender sender, Location center, int radius, Filter filter) {
        StringBuilder sql = new StringBuilder("SELECT x,y,z,action,material,actor,created_at FROM block_history WHERE world=? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND z BETWEEN ? AND ? AND created_at>=?");
        if (filter.actor != null) sql.append(" AND actor LIKE ?");
        if (filter.action != null) sql.append(" AND action LIKE ?");
        sql.append(" ORDER BY created_at DESC,id DESC LIMIT ?");
        try (Connection connection = openReadConnection(); PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            int i = bindArea(statement, center, radius);
            statement.setLong(i++, filter.since);
            if (filter.actor != null) statement.setString(i++, filter.actor);
            if (filter.action != null) statement.setString(i++, "%" + filter.action + "%");
            statement.setInt(i, filter.limit);
            try (ResultSet rows = statement.executeQuery()) {
                int count = 0;
                while (rows.next()) {
                    count++;
                    String actor = rows.getString("actor");
                    sender.sendMessage("§7[" + TIME_FORMAT.format(Instant.ofEpochSecond(rows.getLong("created_at"))) + "] §f"
                            + rows.getString("action") + " §e" + rows.getString("material") + " §7at §f"
                            + rows.getInt("x") + " " + rows.getInt("y") + " " + rows.getInt("z")
                            + " §7by §b" + (actor == null ? "Environment" : actor));
                }
                sender.sendMessage("§a" + count + " history entr(y/ies).");
            }
        } catch (SQLException exception) { sender.sendMessage("§cHistory query failed."); getLogger().warning(exception.getMessage()); }
    }

    private int bindArea(PreparedStatement statement, Location center, int radius) throws SQLException {
        statement.setString(1, center.getWorld().getName());
        statement.setInt(2, center.getBlockX() - radius); statement.setInt(3, center.getBlockX() + radius);
        statement.setInt(4, center.getBlockY() - radius); statement.setInt(5, center.getBlockY() + radius);
        statement.setInt(6, center.getBlockZ() - radius); statement.setInt(7, center.getBlockZ() + radius);
        return 8;
    }

    private void showBlockHistory(Player player, Block block) {
        try (Connection connection = openReadConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT action,material,actor,created_at FROM block_history WHERE world=? AND x=? AND y=? AND z=? ORDER BY created_at DESC,id DESC LIMIT 10")) {
            statement.setString(1, block.getWorld().getName()); statement.setInt(2, block.getX());
            statement.setInt(3, block.getY()); statement.setInt(4, block.getZ());
            try (ResultSet rows = statement.executeQuery()) {
                player.sendMessage("§6History: §f" + block.getType() + " §7at " + block.getX() + " " + block.getY() + " " + block.getZ());
                int count = 0;
                while (rows.next()) {
                    count++;
                    String actor = rows.getString("actor");
                    player.sendMessage("§7" + TIME_FORMAT.format(Instant.ofEpochSecond(rows.getLong("created_at")))
                            + " §f" + rows.getString("action") + " §e" + rows.getString("material")
                            + " §7by §b" + (actor == null ? "Environment" : actor));
                }
                if (count == 0) player.sendMessage("§7No history recorded.");
            }
        } catch (SQLException exception) { player.sendMessage("§cCould not read block history."); }
    }

    private void applyHistory(Player player, int radius, Filter filter, boolean restore) {
        StringBuilder sql = new StringBuilder("SELECT x,y,z,before_material,after_material,before_data,after_data,before_tile,after_tile FROM block_history WHERE world=? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND z BETWEEN ? AND ? AND created_at>=? AND before_material IS NOT NULL AND after_material IS NOT NULL");
        if (filter.actor != null) sql.append(" AND actor LIKE ?");
        if (filter.action != null) sql.append(" AND action LIKE ?");
        sql.append(restore ? " ORDER BY created_at ASC,id ASC LIMIT ?" : " ORDER BY created_at DESC,id DESC LIMIT ?");
        List<Change> changes = new ArrayList<>();
        try (Connection connection = openReadConnection(); PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            int i = bindArea(statement, player.getLocation(), radius);
            statement.setLong(i++, filter.since);
            if (filter.actor != null) statement.setString(i++, filter.actor);
            if (filter.action != null) statement.setString(i++, "%" + filter.action + "%");
            statement.setInt(i, filter.limit);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) changes.add(new Change(rows.getInt("x"), rows.getInt("y"), rows.getInt("z"),
                        rows.getString(restore ? "before_material" : "after_material"),
                        rows.getString(restore ? "after_material" : "before_material"),
                        rows.getString(restore ? "before_data" : "after_data"),
                        rows.getString(restore ? "after_data" : "before_data"),
                        rows.getString(restore ? "after_tile" : "before_tile")));
            }
        } catch (SQLException exception) { player.sendMessage("§cCould not prepare operation."); return; }
        if (changes.isEmpty()) { player.sendMessage("§7No matching changes found."); return; }
        pendingOperations.put(player.getUniqueId(), new PendingOperation(changes, restore,
                System.currentTimeMillis() + 30_000));
        player.sendMessage("§ePreview: " + changes.size() + " block change(s) will be "
                + (restore ? "restored" : "rolled back") + ".");
        player.sendMessage("§cType /protsmp confirm within 30 seconds, or /protsmp cancel.");
    }

    private void executeChanges(Player player, PendingOperation pending) {
        int changed = 0, skipped = 0;
        for (Change change : pending.changes()) {
            Block block = player.getWorld().getBlockAt(change.x(), change.y(), change.z());
            Material expected;
            Material target;
            try {
                expected = Material.valueOf(change.expected());
                target = Material.valueOf(change.target());
            } catch (IllegalArgumentException exception) { skipped++; continue; }
            if (block.getType() != expected) { skipped++; continue; }
            String currentData = block.getBlockData().getAsString();
            if (change.expectedData() != null && !change.expectedData().isBlank()
                    && !currentData.equals(change.expectedData())) { skipped++; continue; }
            String oldTile = serializeTile(block.getState());
            block.setType(target, false);
            if (change.targetData() != null && !change.targetData().isBlank() && target.isBlock()) {
                try { block.setBlockData(getServer().createBlockData(change.targetData()), false); }
                catch (IllegalArgumentException ignored) { }
            }
            restoreTile(block, change.targetTile());
            Set<String> entries = readPlacedBlocks(block.getChunk());
            if (target.isAir()) entries.remove(localKey(block));
            else entries.add(localKey(block));
            writePlacedBlocks(block.getChunk(), entries);
            recordBlock(block, pending.restore() ? "RESTORE" : "ROLLBACK", expected, target,
                    currentData, block.getBlockData().getAsString(), oldTile,
                    serializeTile(block.getState()), player.getName());
            changed++;
        }
        player.sendMessage("§a" + (pending.restore() ? "Restored " : "Rolled back ") + changed
                + " block(s). §7Skipped " + skipped + " because their state changed.");
    }

    private void showEntityHistory(CommandSender sender, Location center, int radius) {
        if (radius < 1 || radius > 32) { sender.sendMessage("§cRadius must be 1-32."); return; }
        try (Connection connection = openReadConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT entity_type,action,actor,details,x,y,z,created_at FROM entity_history WHERE world=? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND z BETWEEN ? AND ? ORDER BY created_at DESC,id DESC LIMIT 50")) {
            bindArea(statement, center, radius);
            try (ResultSet rows = statement.executeQuery()) {
                int count = 0;
                while (rows.next()) {
                    count++;
                    String actor = rows.getString("actor");
                    sender.sendMessage("§7[" + TIME_FORMAT.format(Instant.ofEpochSecond(rows.getLong("created_at")))
                            + "] §f" + rows.getString("action") + " §e" + rows.getString("entity_type")
                            + " §7at " + rows.getInt("x") + " " + rows.getInt("y") + " " + rows.getInt("z")
                            + " by §b" + (actor == null ? "Environment" : actor)
                            + " §8" + rows.getString("details"));
                }
                if (count == 0) sender.sendMessage("§7No entity history found.");
            }
        } catch (SQLException exception) { sender.sendMessage("§cEntity history query failed."); }
    }

    private void prepareInventoryRollback(Player player, int radius) {
        try (Connection connection = openReadConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT x,y,z,before_contents,after_contents FROM inventory_history WHERE world=? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND z BETWEEN ? AND ? AND before_contents IS NOT NULL AND after_contents IS NOT NULL ORDER BY created_at DESC,id DESC LIMIT 100")) {
            bindArea(statement, player.getLocation(), radius);
            List<InventoryChange> changes = new ArrayList<>();
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) changes.add(new InventoryChange(rows.getInt("x"), rows.getInt("y"),
                        rows.getInt("z"), rows.getString("before_contents"), rows.getString("after_contents")));
            }
            if (changes.isEmpty()) { player.sendMessage("§7No reversible container transactions found."); return; }
            pendingInventories.put(player.getUniqueId(), new PendingInventory(
                    player.getWorld().getName(), changes, System.currentTimeMillis() + 30_000));
            player.sendMessage("§eContainer rollback preview: up to " + changes.size()
                    + " transaction(s) across nearby containers.");
            player.sendMessage("§cType /protsmp confirm within 30 seconds, or /protsmp cancel.");
        } catch (SQLException exception) { player.sendMessage("§cCould not prepare container rollback."); }
    }

    private void executeInventoryRollback(Player player, PendingInventory pending) {
        if (!player.getWorld().getName().equals(pending.world())) {
            player.sendMessage("§cYou must be in the same world as the recorded containers.");
            return;
        }
        int changed = 0, skipped = 0;
        Set<String> failedLocations = new LinkedHashSet<>();
        for (InventoryChange change : pending.changes()) {
            String key = change.x() + ":" + change.y() + ":" + change.z();
            if (failedLocations.contains(key)) { skipped++; continue; }
            Block block = player.getWorld().getBlockAt(change.x(), change.y(), change.z());
            if (!(block.getState() instanceof Container container)) {
                failedLocations.add(key); skipped++; continue;
            }
            if (!serializeInventory(container.getInventory()).equals(change.after())) {
                failedLocations.add(key); skipped++; continue;
            }
            container.getInventory().setContents(deserializeInventory(change.before(),
                    container.getInventory().getSize()));
            container.update(true, false);
            changed++;
        }
        player.sendMessage("§aReverted " + changed + " container transaction(s). §7Skipped "
                + skipped + " because the container was missing or its contents no longer matched.");
    }

    private void showInventoryHistory(CommandSender sender, Location center, int radius) {
        if (radius < 1 || radius > 32) { sender.sendMessage("§cRadius must be 1-32."); return; }
        try (Connection connection = openReadConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT x,y,z,action,item,amount,actor,created_at FROM inventory_history WHERE world=? AND x BETWEEN ? AND ? AND y BETWEEN ? AND ? AND z BETWEEN ? AND ? ORDER BY created_at DESC,id DESC LIMIT 30")) {
            bindArea(statement, center, radius);
            try (ResultSet rows = statement.executeQuery()) {
                int count = 0;
                while (rows.next()) {
                    count++;
                    sender.sendMessage("§7[" + TIME_FORMAT.format(Instant.ofEpochSecond(rows.getLong("created_at")))
                            + "] §f" + rows.getString("action") + " §e" + rows.getInt("amount") + "x "
                            + rows.getString("item") + " §7at " + rows.getInt("x") + " " + rows.getInt("y")
                            + " " + rows.getInt("z") + " by §b" + rows.getString("actor"));
                }
                if (count == 0) sender.sendMessage("§7No inventory interactions recorded.");
            }
        } catch (SQLException exception) { sender.sendMessage("§cInventory history query failed."); }
    }

    private boolean isPlayerPlaced(Block block) { return readPlacedBlocks(block.getChunk()).contains(localKey(block)); }
    private Set<String> readPlacedBlocks(Chunk chunk) {
        String stored = chunk.getPersistentDataContainer().get(placedBlocksKey, PersistentDataType.STRING);
        Set<String> result = new LinkedHashSet<>();
        if (stored != null && !stored.isBlank()) for (String entry : stored.split(";")) if (!entry.isBlank()) result.add(entry);
        return result;
    }
    private void writePlacedBlocks(Chunk chunk, Set<String> entries) {
        if (entries.isEmpty()) chunk.getPersistentDataContainer().remove(placedBlocksKey);
        else chunk.getPersistentDataContainer().set(placedBlocksKey, PersistentDataType.STRING, String.join(";", entries));
    }
    private String localKey(Block block) { return (block.getX() & 15) + "," + block.getY() + "," + (block.getZ() & 15); }
    private void logPrevented(String reason, Block block) {
        if (getConfig().getBoolean("logging.prevented-actions", true))
            getLogger().info("Prevented " + reason + " at " + block.getWorld().getName() + " "
                    + block.getX() + " " + block.getY() + " " + block.getZ() + ".");
    }
}
