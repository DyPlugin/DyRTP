# DyRTP 1.5.0

This release makes random location searches faster and lighter, adds a live warmup countdown, landing protection, arrival effects, a daily limit, a cooldown reminder and an info page, and fixes several thread-safety problems on Folia. Existing settings, translations, aliases and player data are kept, and every new behaviour stays off until you turn it on.

## Added

- **Warmup countdown.** With `warmup.countdown.enabled`, the warmup counts down each second in a title, an action bar line and a boss bar that empties, with a short tick sound.
  - Each part has its own switch: `title`, `actionbar` and `bossbar` (all true once the countdown is on).
  - `bossbar-color` (GREEN) and `bossbar-style` (SOLID) style the bar; `tick-sound` (BLOCK_NOTE_BLOCK_HAT, empty for none) needs `feedback.sounds.enabled`.
  - Off by default; the single warmup title stays as before.
- **Landing protection.** With `landing-protection.enabled`, players take no damage for `landing-protection.seconds` (5) after an RTP: falls, mobs, lava and other players.
  - `end-on-attack` (true) ends the protection as soon as the player hits something.
  - `%dyrtp_protected%` shows whether a player is protected.
- **Arrival effects.** With `arrival-effects.enabled`, a successful RTP gives potion effects and a particle burst.
  - `arrival-effects.potions` takes `NAME:seconds` or `NAME:seconds:amplifier` lines (default `SLOW_FALLING:6`).
  - `arrival-effects.particles.type` (PORTAL) and `count` (40; 0 for none) set the burst. Unknown names are skipped.
- **Daily limit.** With `daily-limit.enabled`, players get `daily-limit.uses` (10) random teleports per day; uses reset at the server's midnight and are kept in `players.yml`.
  - `/rtp`, sign and portal teleports count; forced, first-join and death RTP never do. Only successful teleports count.
  - `dyrtp.limit.<uses>` gives a group its own number (the highest wins); `dyrtp.bypass.limit` (operators) skips the limit.
  - `%dyrtp_uses_left%` shows the uses left today.
- **Cooldown reminder.** With `cooldown.notify-when-ready`, players are told in chat when their cooldown is over, with the `feedback.sounds.ready` sound (BLOCK_NOTE_BLOCK_PLING).
- **Info page.** `/rtp info` shows a player the destination world, the distance range, the price, the cooldown, the uses left today and whether a way back is open. `info.enabled` (true) turns it off; it needs `dyrtp.use`.
- **Admin status.** `/dyrtp admin status` shows the version and platform, ready spots per world, remembered unsafe chunks and the available protection hooks.

## Changed

- **Faster searches.**
  - Paper, Purpur and Folia load candidate chunks through the server's asynchronous API directly instead of looking the method up by reflection on every chunk, and ask for priority loading (`rtp.search.urgent-chunks`, true).
  - When a loaded candidate chunk fails, more random columns of the same chunk are checked before another chunk is loaded (`rtp.search.columns-per-chunk`, 4; 1 keeps the old one-column behaviour).
  - Chunks whose checked columns were all unsafe terrain, such as ocean or lava, are skipped by later searches for 10 minutes instead of being loaded again (`rtp.search.remember-unsafe-chunks`, 4096 chunks; 0 turns it off). Claims, distances, players and biome searches are never remembered, and a reload forgets everything.
  - Block data is only read for block kinds that can hold water, instead of copying every block's state. Air is accepted at once.
  - The Nether scan reads each block of a column once instead of three times.
  - Destination preloading no longer asks again for the destination chunk itself.
- **Lighter messages.** The language is worked out once per message, and placeholders are filled in without copying a map for every message.
- **Cleaner help.** Player help has a new header, an info line and a footer with a TAB tip; admin help moves to a new list (`admin.help-v7`) with the status command, so edited help lists are kept.

## Fixed

- **Folia: RTP with a warmup.** For players who wait through a warmup, the destination chunk could unload before the teleport, and the final check then said no safe location was found. The chunk is now loaded again and checked on its own region thread.
- **Folia: reload during another player's warmup.** A reload or an admin setting change cancels every warmup from the thread of whoever typed the command; removing another player's warmup blindness there failed on Folia and could stop the reload halfway. The effect is now removed on that player's own thread.
- **Folia: protection hooks during a reload.** The hook list was cleared and refilled in place while searches on other region threads read it. It is now replaced as a whole.
- **Folia: shared request state.** Request fields and the reload counter that region and entity threads read are now safely published between threads.
- **Busy server message.** When `rtp.search.max-concurrent-searches` searches were already running, players were told that no safe location was found after 0 attempts. They now get `rtp.busy`, which asks them to try again in a moment.
- **Group count.** The leader was told that the whole group came along, even when members were offline, too far away or failed to teleport. The leader now hears how many members really arrived.
- **Cooldown memory.** Expired cooldowns were never forgotten; they are now cleaned up as new ones start.

## Upgrading

Stop the server, replace the JAR with `DyRTP-1.5.0.jar` and start it again. New settings and messages are added in every language; nothing you changed is replaced. The new search settings (`urgent-chunks`, `columns-per-chunk`, `remember-unsafe-chunks`) are on by default because they only change how fast a spot is found. The admin help gains the status command.

Full changelog: https://dynastyplugins.com/dyrtp/versions/1.5.0
