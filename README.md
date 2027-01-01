# ProtSMP

ProtSMP is a Paper protection and audit plugin with CoreProtect-inspired block inspection, filtered history, rollback and restore.

## Protection
- TNT can destroy naturally generated blocks but not tracked player-placed blocks.
- End crystal and respawn anchor explosions can be fully disabled, including entity damage.
- Other non-TNT explosions can be disabled.
- Fire cannot burn or ignite tracked player-placed blocks.
- Lava flow is blocked when it would flow into or across a tracked player-placed block or its support.
- Player-placed markers persist in chunk data across restarts.

## Audit history
- Player block placement and break history.
- TNT and other allowed explosion block changes.
- Fire destruction, block form/fade/growth/spread and fluid flow.
- Entity-caused block changes.
- Entity spawn, death, player interaction and hanging-entity placement/break events.
- Nearby entity audit lookup with `/protsmp entities [radius]`.
- Sign edits, including sign text snapshots.
- Container interaction records with before/after inventory snapshots.
- SQLite writes run on a dedicated worker thread.
- Existing databases are migrated automatically.

## Commands
| Command | Description |
|---|---|
| `/protsmp inspect` | Toggle inspect mode; right-click a block to view its history. |
| `/protsmp lookup [radius] [player=name] [action=PLACE] [since=2h] [limit=20]` | Search nearby block history. |
| `/protsmp rollback [radius] [player=name] [action=BREAK] [since=2d] [limit=100]` | Prepare a block rollback preview. |
| `/protsmp restore [radius] [player=name] [action=BREAK] [since=2d] [limit=100]` | Prepare a block restore preview. |
| `/protsmp inventory [radius]` | View nearby container interaction records. |
| `/protsmp entities [radius]` | View nearby entity history. |
| `/protsmp inventoryrollback [radius]` | Prepare rollback of the latest recorded container transaction nearby. |
| `/protsmp confirm` | Confirm a pending block or container rollback/restore within 30 seconds. |
| `/protsmp cancel` | Cancel a pending operation. |

Filters:
- `player=name`: actor name match.
- `action=BREAK`: action match (partial matches supported).
- `since=30m`, `since=2h`, `since=7d`: time range.
- `limit=100`: maximum matching block events (1–1000).

Rollback and restore are limited to the current world and a radius of 1–32 blocks around the player. Every operation requires explicit confirmation. Blocks are changed only if their current material and block data still match the recorded expected state.

## Tile-state restoration
Snapshots support container contents, sign text and spawner settings. Other block-entity types are restored only at the material/block-data level until a dedicated serializer is added. Container rollback checks the current inventory against the recorded after-snapshot and refuses to overwrite later changes.

## Known API boundaries
- The Bukkit/Paper event API does not expose a universal reversible snapshot for every entity, physics update, plugin-driven mutation or inventory transfer. ProtSMP records the supported event families; it cannot guarantee complete CoreProtect parity.
- Container rollback processes up to 100 recent matching transactions in reverse chronological order and stops for a container if its live contents no longer match the recorded snapshot.
- Entity and item-frame events are audit entries, not entity restoration/respawn operations.
- Physics-only recalculations that do not expose an actual state transition are not logged as block changes; supported fluid/form/fade/grow/spread transitions are logged.
- Sign, container and spawner data are serialized; arbitrary plugin-specific tile data is not.

## Requirements and build
- Paper 26.3
- Java 25

GitHub Actions builds on pushes to `main`, pull requests and manual workflow dispatches. The shaded JAR is uploaded as a workflow artifact.

Build locally with `gradle clean test build`. Artifact: `build/libs/ProtSMP-1.3.0-all.jar`.

## Permissions
- `protsmp.lookup` — lookup and inventory history.
- `protsmp.inspect` — inspect mode.
- `protsmp.rollback` — rollback and restore.
- All permissions default to operators.

History database: `plugins/ProtSMP/history.db`.
