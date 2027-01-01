# ProtSMP

ProtSMP is an expanding Paper protection and block-history plugin for SMP servers. The long-term goal is to provide CoreProtect-style inspection, lookup, rollback and restore tools.

## Current features

### Build protection
- TNT can destroy naturally generated blocks, but not blocks tracked as player-placed.
- End crystal explosions are cancelled completely, preventing block damage and entity damage.
- Respawn anchor explosions are cancelled completely.
- Other non-TNT explosions, including bed and creeper explosions, can be disabled.
- Fire cannot burn or ignite tracked player-placed blocks.
- Lava flow is blocked when it would flow into or across a tracked player-placed block or its supporting block.
- Prevented actions can be logged with world and coordinates.
- Player-placed block data is stored in each chunk's persistent data container and survives restarts.
- Broken blocks are removed from the protection index.

### Block history (first iteration)
- Records player block placements and breaks.
- Records blocks affected by TNT and other enabled explosion sources, plus environmental fire damage.
- Stores history in a local SQLite database at `plugins/ProtSMP/history.db`.
- Query recent activity around your current location with `/protsmp lookup [radius]`.
- Query around coordinates in your current world with `/protsmp lookup <x> <y> <z> [radius]`.
- Lookup is limited to a radius of 1–32 blocks and returns up to 20 recent entries.
- Requires `protsmp.lookup` (operators by default).

## Requirements

- Paper 26.3
- Java 25

## Build

GitHub Actions builds the plugin on pushes to `main`, pull requests and manual workflow dispatches. The shaded plugin JAR is uploaded as a workflow artifact.

For a local build, run `gradle clean test build`. The distributable is `build/libs/ProtSMP-1.1.0-all.jar`.

## Roadmap

- Inspect mode with right-click block history.
- Lookup filters for player, action, time range and radius.
- Rollback and restore with preview, limits and confirmation.
- Container, sign, interaction and inventory transaction logging.
- Efficient batched database writes, retention controls and database maintenance.
- More complete tracking of entity, fluid, fire and physics changes.

## Configuration

See `src/main/resources/config.yml` to configure protections and logging.
