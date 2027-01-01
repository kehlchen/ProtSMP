# ProtSMP

ProtSMP protects Paper SMP builds from explosions and environmental griefing.

## Features

- TNT can destroy naturally generated blocks, but not blocks tracked as player-placed.
- End crystal explosions are cancelled completely, preventing block damage and entity damage.
- Respawn anchor explosions are cancelled completely.
- Other non-TNT explosions, including bed explosions, can be disabled.
- Fire cannot burn or ignite tracked player-placed blocks.
- Lava flow is blocked when it would flow into or across a tracked player-placed block or its supporting block.
- Prevented actions are logged with the world and coordinates.
- Player-placed block data is stored in each chunk's persistent data container and survives restarts.
- Broken blocks are removed from the protection index.

## Requirements

- Paper 26.3
- Java 25

## Build

Run `gradle build` from the repository root (with Gradle installed). The plugin jar is created in `build/libs/`.

## Configuration

See `src/main/resources/config.yml` to configure protections and logging.
