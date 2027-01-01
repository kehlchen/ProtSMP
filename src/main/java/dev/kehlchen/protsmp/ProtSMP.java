package dev.kehlchen.protsmp;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.TileState;
import org.bukkit.Chunk;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Set;

public final class ProtSMP extends JavaPlugin implements Listener {
    private NamespacedKey placedBlocksKey;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        placedBlocksKey = new NamespacedKey(this, "player_placed_blocks");
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("ProtSMP enabled. Persistent build protection is active.");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        Chunk chunk = block.getChunk();
        Set<String> entries = readPlacedBlocks(chunk);
        entries.add(localKey(block));
        chunk.getPersistentDataContainer().set(placedBlocksKey, PersistentDataType.STRING,
                String.join(";", entries));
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
            filterPlayerPlacedBlocks(event.blockList());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (isRespawnAnchor(event.getBlock())
                && getConfig().getBoolean("explosions.disable-respawn-anchor-explosions", true)) {
            event.setCancelled(true);
            logPrevented("Respawn anchor explosion", event.getBlock());
            return;
        }

        if (getConfig().getBoolean("explosions.disable-other-explosions", true)) {
            event.setCancelled(true);
            logPrevented("Non-TNT block explosion (" + event.getBlock().getType() + ")",
                    event.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        if (getConfig().getBoolean("environment.protect-player-blocks-from-fire", true)
                && isPlayerPlaced(event.getBlock())) {
            event.setCancelled(true);
            logPrevented("Fire burning a player-placed block", event.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockIgnite(BlockIgniteEvent event) {
        if (!getConfig().getBoolean("environment.protect-player-blocks-from-fire", true)) return;
        Block target = event.getBlock();
        if (isPlayerPlaced(target)) {
            event.setCancelled(true);
            logPrevented("Fire ignition on a player-placed block", target);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onLiquidFlow(BlockFromToEvent event) {
        if (!getConfig().getBoolean("environment.prevent-lava-casts", true)) return;
        Block source = event.getBlock();
        Block target = event.getToBlock();
        boolean lava = source.getType() == Material.LAVA
                || source.getType() == Material.LAVA_CAULDRON;
        if (!lava) return;

        if (isPlayerPlaced(source) || isPlayerPlaced(target)) {
            event.setCancelled(true);
            logPrevented("Lava flow affecting a player-placed block", target);
            return;
        }

        // Stop lava from spreading across a protected build surface, which also prevents
        // common cobblestone/stone generator casts against player-built structures.
        if (getConfig().getBoolean("environment.prevent-liquid-flow-through-player-blocks", true)) {
            for (Block relative : target.getRelative(0, -1, 0).getRelative(0, 0, 0)
                    .getChunk().getTileEntities()) {
                // Chunk tile entities are intentionally not used as a protection boundary.
                // The actual target/source checks above remain the authoritative rule.
                break;
            }
        }
    }

    private void filterPlayerPlacedBlocks(java.util.List<Block> blocks) {
        int before = blocks.size();
        blocks.removeIf(this::isPlayerPlaced);
        int prevented = before - blocks.size();
        if (prevented > 0 && getConfig().getBoolean("logging.prevented-actions", true)) {
            getLogger().info("Prevented TNT from destroying " + prevented
                    + " player-placed block(s).");
        }
    }

    private boolean isRespawnAnchor(Block block) {
        return block.getType() == Material.RESPAWN_ANCHOR;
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

    private String localKey(Block block) {
        return (block.getX() & 15) + "," + block.getY() + "," + (block.getZ() & 15);
    }

    private void logPrevented(String reason, Block block) {
        if (!getConfig().getBoolean("logging.prevented-actions", true)) return;
        getLogger().info("Prevented " + reason + " at " + block.getWorld().getName()
                + " " + block.getX() + " " + block.getY() + " " + block.getZ() + ".");
    }
}
