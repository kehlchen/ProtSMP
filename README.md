# ProtSMP

ProtSMP is a Paper protection and audit plugin with CoreProtect-inspired block inspection, filtered history lookup, rollback and restore tools.

## Features

### Build protection
- TNT can destroy naturally generated blocks, but not blocks tracked as player-placed.
- End crystal and respawn anchor explosions can be fully disabled, including entity damage.
- Other non-TNT explosions, including beds and creepers, can be disabled.
- Fire cannot burn or ignite tracked player-placed blocks.
- Lava flow is blocked when it would flow into or across a tracked player-placed block or its supporting block.
- Prevented actions are logged with world and coordinates.
- Player-placed block data is stored in chunk persistent data and survives restarts.

### Block history
- Records player block placements and breaks, TNT destruction, enabled explosion damage and fire destruction.
- Stores before/after block materials and block data for supported rollback and restore operations.
- SQLite writes are queued on a dedicated single-thread executor rather than executed on the server tick thread.
- Existing history databases are migrated automatically when the new state columns are missing.
- Interactive inspect mode displays the recent history for a clicked block.
- Filtered lookup supports player, action, age and result limit.
- Rollback and restore only change a block if its current material matches the expected state, avoiding overwriting unrelated later edits.

### Inventory and sign audit
- Records clicks and drags involving the top inventory of a block container, including player, item, amount, action and location.
- Records sign edit events.
- Inventory history is audit-only in this release; it does not yet provide container rollback.

## Commands

| Command | Description |
|---|---|
| `/protsmp inspect` | Toggle inspect mode; right-click a block to view its history. |
| `/protsmp lookup [radius] [player=name] [action=PLACE] [since=2h] [limit=20]` | Search nearby block history. |
| `/protsmp rollback [radius] [player=name] [action=BREAK] [since=2d] [limit=100]` | Revert matching changes in the current world. |
| `/protsmp restore [radius] [player=name] [action=BREAK] [since=2d] [limit=100]` | Reapply matching recorded changes. |
| `/protsmp inventory [radius]` | View nearby container interaction records. |

Filter values:
- `player=name`: match an actor name.
- `action=PLACE`: match an action (partial matches are supported).
- `since=30m`, `since=2h`, `since=7d`: limit the time range.
- `limit=100`: maximum number of matching block changes (1–1000).

Rollback and restore currently operate within a radius of 1–32 blocks around the executing player, and on the current world. They process at most 100 entries by default. Review the radius and filters carefully before running them.

## Permissions

- `protsmp.lookup` — lookup and inventory history.
- `protsmp.inspect` — interactive inspect mode.
- `protsmp.rollback` — rollback and restore.
- All permissions default to operators.

## Data

SQLite history is stored at `plugins/ProtSMP/history.db`. Player-placed block protection markers are stored in chunk persistent data.

## Requirements and build

- Paper 26.3
- Java 25

GitHub Actions builds on pushes to `main`, pull requests and manual workflow dispatches. The shaded plugin JAR is uploaded as a workflow artifact.

For a local build, run `gradle clean test build`. The distributable is `build/libs/ProtSMP-1.2.0-all.jar`.

## Current limitations

- Container history is observational only; inventory rollback is not implemented.
- Block rollback stores material and block data, but does not yet serialize tile-entity contents (for example, chest contents, signs' text or spawner settings).
- Rollback/restore are immediate operations without a preview/confirmation stage. Use narrow radii and filters.
- Full entity, fluid, physics and item-frame history is not yet covered.

