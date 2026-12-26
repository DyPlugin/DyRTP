# DyRTP 1.6.0

This release supports Minecraft 1.20 to 26.4.1. It adds an RTP menu, cooldowns that survive a restart, a distance to recent destinations, warmups per rank and world, a clean arrival and search timing. Background work no longer competes with a waiting player's search. Folia support covers builds up to 26.3, the newest Folia build. Existing settings, translations, aliases and player data are kept.

## Added

- **RTP menu.** With `menu.enabled` (false), `/rtp menu` opens a window with the choices a player has: plain RTP with world, distance, price and cooldown, near, far, the way back and other worlds.
  - It shows only what the matching commands allow, and a click checks the permission and the setting again.
  - `menu.open-with-rtp` (false) opens the window on a plain `/rtp` too; `/rtp rtp` still teleports at once.
- **Cooldowns that survive a restart.** With `cooldown.persist` (false), running cooldowns are also kept in `players.yml`.
- **Distance to recent destinations.** `rtp.safety.avoid-recent-radius` (0, off) keeps new destinations at least that many blocks away from the last places DyRTP sent players to.
  - `rtp.safety.avoid-recent-count` (50) sets how many places are remembered per world. A restart forgets them.
  - The second half of a search's attempts ignores the distance, so a small area still finds a spot.
- **Warmup per rank and world.** `dyrtp.warmup.<seconds>` gives a player or group its own warmup; the lowest one wins and 0 teleports at once. `rtp.worlds.<world>.warmup` sets a warmup for RTP into one world. `warmup.permission-overrides` (true) turns the permissions off.
- **Clean arrival.** With `arrival-effects.clear-hazards` (false) and `arrival-effects.enabled`, a successful RTP puts out fire, thaws the player, ends the Freezing effect of Minecraft 26.4 and resets fall distance.
- **Search times.** `rtp.search.slow-log-ms` (0, off) writes one console line for every search that takes at least that long: attempts, chunk loads, time spent waiting for chunks and time spent checking blocks. `/dyrtp admin test` shows the same numbers for its search.

## Changed

- **Minecraft 26.4 and 26.4.1.**
  - The safe-spot check rejects brittle ice, icicles, sulfur spikes, potent sulfur, pointed dripstone and big dripleaves as ground, and wither roses, portals, icicles, sulfur spikes and potent sulfur at the player's feet and head (`rtp.safety.built-in-hazards`, true). Blocks a server does not have are skipped, so the same JAR loads on 1.20.
  - Biomes, sounds and the server name are read in a way that works while Bukkit moves these types from enums to registries. `feedback.sounds` settings also accept Minecraft ids such as `block.note_block.pling`.
- **Priority only for waiting players.** `rtp.search.urgent-chunks` also gave priority to the neighbour chunks of the previous teleport and to the search for ready spots, so they shared the queue with the next player's search. Both now load with normal priority.
- **Ready spots wait their turn.** The search for a new ready spot starts after the player's own search is over instead of next to it.
- **No tick between two chunks.** On Paper and Purpur, a chunk that loaded asynchronously and failed the check is followed by the next one at once. Before, every failed chunk cost a wait of up to 50 ms for the next tick.
- **Lighter Nether searches.** The scan ends at the bedrock roof instead of reading the 128 empty blocks above it. A world whose `min-y` lies above the roof is still scanned to its `max-y`. A loaded Nether chunk is checked at 8 columns before another chunk is loaded (`rtp.search.nether-columns-per-chunk`).
- **Fewer biome reads.** A search without biome lists no longer reads biomes.

## Fixed

- **`/rtp` on Folia 26.x.** Every teleport ended with "No safe location could be found". Folia 26.x releases a loaded chunk before the final safety check, and DyRTP then refused the place. The check now keeps the chunk.
- **Update notices on Minecraft 26.1 and newer.** Paper reports versions such as `26.4.1.build.90-stable`. The update check asked for that whole text and never found a release. It now asks for `26.4.1`.
- **Ready spots used up a player's place.** With a low `rtp.search.max-concurrent-searches`, the background search could take the last place, and the player who asked was told that the server is busy.
- **Two warmups for one teleport.** When a ready spot turned unsafe during the warmup, the replacement started a second warmup.
- **Unloaded worlds.** Ready spots, remembered chunks and `/rtp back` points of an unloaded world were kept. `/rtp back` then failed with an error, and a world loaded again could use old spots.
- **Good chunks remembered as unsafe.** A chunk at the edge of the search area, for example of `/rtp near`, could be skipped for 10 minutes after only one checked column. A chunk is now remembered only after every planned column was checked.
- **Firefly bushes counted as fire.** Spots with a firefly bush were rejected because of the word in its name.
- **Datapack biomes.** `/rtp biome` offered biomes of a datapack without their namespace and never found them.
- **Groups.** Accepting an invitation to a group that filled up meanwhile removed the player from the group they were in. An invitation from a leader who left or disbanded the group could still be accepted. A group that had run out could come back with its old members.
- **Two ready-spot searches after a reload.** The end of an old search could start a second one for the same world.
- **API.** `DyRTPAPI.isTeleporting` now answers true during the search and the warmup too, as documented.
- **Portal corners in an unloaded world** no longer end `/dyrtp admin portal create` with an error.
- **Turkish group words** in TAB, buttons and the invitation use Turkish letters. The ASCII spellings are still accepted.

## Upgrading

Stop the server, replace the JAR with `DyRTP-1.6.0.jar` and start it again. New settings and messages are added in every language; nothing you changed is replaced. Two new settings are on by default because they only affect which spots are safe and how fast one is found: `rtp.safety.built-in-hazards` and `rtp.search.nether-columns-per-chunk` (8). `warmup.permission-overrides` is on too and does nothing until a player has a `dyrtp.warmup.<seconds>` permission.

Full changelog: https://dynastyplugins.com/dyrtp/versions/1.6.0
