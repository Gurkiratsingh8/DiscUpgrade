# DiscUpgrade

Paper 1.21.11 plugin for throwing discs that upgrade by kills.

## Rules
- Every player starts with a Wooden disc. Discs cannot be crafted and never drop on death.
- Kills upgrade the disc in place: Copper at 1, Iron at 2, Diamond at 3, Netherite at 5.
- God disc (8 kills) is held by one player at a time. When its holder dies, it becomes available again.

## Build
    mvn package

Copy `target/disc-upgrade-1.0.jar` into your server's `plugins/` folder and restart.

## Before you run it
- Replace the `modelData` numbers in the `Tier` enum with the ones from your resource pack.
- Damage values are placeholders in the `Tier` enum.
- The God disc ability is a TODO in `applyGodAbility`.
