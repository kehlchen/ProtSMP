package dev.kehlchen.protsmp;

import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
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
        Set<String> entries = readPlacedBlocks(block.getChunk());
        entries.add(localKey(block));
        writePlacedBlocks(block.getChunk(), entries);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        Set<String> entries = readPlacedBlocks(block.getChunk());
        if (entries.remove(localKey(block))) writePlacedBlocks(block.getChunk(), entries);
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
            event.blockList().removeIf(this::isPlayerPlaced);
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
