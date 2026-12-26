<p align="center"><img src="docs/images/logo.png" alt="DyRTP logo" width="128"></p>

# DyRTP — Random Teleportation Made Simple

**Find new places. Choose your worlds. Keep exploring.**

DyRTP is a command-based random teleport plugin for survival, SMP and economy servers. Help players find new places, choose where they can travel and configure each world, with commands or an optional menu.

DyRTP combines configurable world profiles, destination safety checks, optional protection hooks and economy support with a familiar command-based workflow. **Version 1.6.0** supports Minecraft 1.20 to 26.4.1, adds an RTP menu, cooldowns that survive a restart, a distance to recent destinations, warmups per rank and world and search timing, and stops background work from slowing a waiting player's search. Everything that acts by itself is off until you turn it on; existing settings, aliases and player preferences are kept.

---

## New in 1.6.0

**Minecraft 1.20 to 26.4.1.** The safe-spot check knows the blocks added up to 26.4.1. Brittle ice, icicles, sulfur spikes, potent sulfur, pointed dripstone, big dripleaves, wither roses and portals are never a landing spot (`rtp.safety.built-in-hazards`). Names an older server does not have are skipped.

**RTP menu.** With `menu.enabled`, `/rtp menu` opens a window with every choice a player has: plain RTP, near, far, the way back and other worlds. With `menu.open-with-rtp`, a plain `/rtp` opens it too.

**Cooldowns that survive a restart.** With `cooldown.persist`, running cooldowns are kept in `players.yml`.

**Spread players out.** `rtp.safety.avoid-recent-radius` keeps new destinations away from the last places DyRTP sent players to (`avoid-recent-count`, 50 per world).

**Warmup per rank and world.** `dyrtp.warmup.<seconds>` gives a group its own warmup, and `rtp.worlds.<world>.warmup` sets one per world.

**Clean arrival.** With `arrival-effects.clear-hazards`, an RTP puts out fire, thaws the player, ends the Freezing effect of 26.4 and resets fall distance.

**Search times.** `rtp.search.slow-log-ms` writes slow searches to the console, and `/dyrtp admin test` shows chunk loads, chunk waiting time and block checking time.

**Less waiting.** Only a waiting player's chunks load with priority. Ready spots are searched after the player's own search. A failed chunk is followed by the next one without waiting for a tick, and the Nether scan ends at the bedrock roof.

## Choose your server build

| Server | JAR |
| --- | --- |
| Bukkit, Spigot, Paper, Purpur, Folia | `DyRTP-1.6.0.jar` |

Install **one** JAR per server. Stop the server and back up the complete DyRTP folder before replacing an older JAR. Existing world profiles, player preferences and custom translations are retained.

Java 17 bytecode; use the runtime required by your server. Supported range: Minecraft 1.20 to 26.4.1. Folia support covers builds up to 26.3, the newest Folia build. Optional integrations must support your selected server too. Historical 1.0.0 downloads retain their original filenames.

[Downloads](https://github.com/DyPlugin/DyRTP/releases/tag/1.6.0) · [Compatibility notes](https://github.com/DyPlugin/DyRTP/blob/main/docs/verification.md)

## Why DyRTP?

**Your worlds, your rules.** Choose a radius, center, shape and allowed biomes for each world. Add a warmup, cooldown or world redirect to fit your server.

**Safety you can configure.** Ground, liquids, height and headroom checks help reject unsafe destinations. Optional protection hooks keep players out of protected areas.

**Automatic language.** English, Turkish, German, Spanish and Russian messages and help follow the effective language. Players can save a preference, and administrators can choose one language for everyone.

**Works with your server.** PlaceholderAPI placeholders include `%dyrtp_cooldown%`, `%dyrtp_ready%`, `%dyrtp_price%`, `%dyrtp_world%`, `%dyrtp_count%`, `%dyrtp_uses_left%` and `%dyrtp_protected%`. DyClaim and other supported protection adapters are optional. Add Vault and an economy provider for paid RTP, or use core teleportation without them.

---

## A measured look at teleport time

![DyRTP and BetterRTP median command-to-teleport time across five scenarios](docs/images/DyRTP-vs-BetterRTP-en.png)

Measured with DyRTP 1.6.0 on Paper 26.1.2 with one non-OP client: DyRTP had the lower observed median and p95 in all five matched-setting samples. Each plugin completed 70 requests. These are command-to-teleport durations, not CPU/RAM measurements, and do not establish a universal speed or safety advantage. Protection and economy were disabled for the timing comparison.

[Method, results and limitations](docs/betterrtp-comparison.md)

## Commands

| Command | Purpose |
|---|---|
| `/dyrtp` or `/dyr` | Search for a safe random destination |
| `/dyrtp help` | Show commands available to you |
| `/dyrtp biome <biome>` | Teleport to a random place in a chosen biome |
| `/dyrtp group <player>` | Invite a player to travel with your next RTP |
| `/dyrtp group join`, `decline`, `leave` | Answer an invitation or leave the group |
| `/dyrtp world <world>` or `/rtp <world>` | Teleport to a random place in another world |
| `/dyrtp near`, `/dyrtp far` | Teleport close by or far away (when `distance-presets` is on) |
| `/dyrtp back` | Return once to where you were before your last RTP (when `back` is on) |
| `/dyrtp stats [player]` | Show how many times a player used RTP (when `stats` is on) |
| `/dyrtp info` | Show your destination world, distance, price, cooldown and uses left |
| `/dyrtp menu` | Open a window with every RTP choice you have (when `menu` is on) |
| `/dyrtp language <auto/en/tr/de/es/ru>` | Save your language preference |
| `/dyrtp confirm` | Confirm your current paid RTP request |
| `/dyrtp cancel` | Reject your pending confirmation |
| `/dyrtp admin help` or `/dyra` | Show administration commands |
| `/dyrtp admin force <player>` | Force RTP for an exact online player name |
| `/dyrtp admin economy <on/off>` | Enable or disable paid RTP |
| `/dyrtp admin price <amount>` | Set a finite, non-negative price |
| `/dyrtp admin cooldown <seconds/off>` | Configure the reuse cooldown |
| `/dyrtp admin delay <seconds/off>` | Configure the teleport warmup |
| `/dyrtp admin radius min <blocks>` | Configure the minimum radius |
| `/dyrtp admin radius max <blocks>` | Configure the maximum radius |
| `/dyrtp admin language <auto/en/tr/de/es/ru>` | Configure the global language |
| `/dyrtp admin reload` | Validate and reload settings and messages |
| `/dyrtp admin portal <pos1/pos2/create/delete/list>` | Manage RTP portal regions |
| `/dyrtp admin test [world]` | Run one search and report its time, attempts, chunk loads and waiting time |
| `/dyrtp admin status` | Show ready spots, remembered unsafe chunks and protection hooks |

`/dyr`, `/rtp`, `/randomtp`, `/wild`, `/wildtp`, `/forcertp`, `/rtpforce` and the Turkish aliases remain accepted. Existing English, Turkish and ASCII spellings remain accepted when typed manually. Help and TAB show the effective language, with the administration branch consistently named `admin`. Player names and other data arguments are never translated. Administrative settings and force commands work from the console; self-RTP and personal language changes require a player.

Legacy `/confirm` and `/cancel` registrations and their Turkish forms remain for compatibility. Other plugins can own those unqualified root commands. Use `/dyrtp confirm` or `/dyrtp cancel`; clickable buttons use `/dyrtp:dyrtp` and an expiring single-use request token, preventing an old button from approving a newer request or a DyClaim operation.

`/dyra <operation>` is equivalent to `/dyrtp admin <operation>`.

## Language and permissions

Global `language.default: en`, `tr`, `de`, `es` or `ru` overrides saved preferences and client locale for messages, help and TAB. With `auto`, saved preference takes priority, then client locale when enabled, with English as the fallback. `save-player-choice` controls whether stored choices are used.

| Permission | Bukkit default | Purpose |
|---|---|---|
| `dyrtp.use` | true | Self-RTP and confirmation |
| `dyrtp.admin` | op | Administration, force RTP and update notices |
| `dyrtp.bypass.cooldown` | op | Skip cooldown |
| `dyrtp.bypass.warmup` | op | Skip warmup |
| `dyrtp.bypass.economy` | op | Skip payment |
| `dyrtp.bypass.limit` | op | Skip the daily limit |
| `dyrtp.biome` | true | Choose a biome with `/dyrtp biome` |
| `dyrtp.world.*`, `dyrtp.world.<world>` | true (`*`) | Choose a world with `/dyrtp world` |
| `dyrtp.sign` | true | Use RTP signs |
| `dyrtp.portal` | true | Use RTP portal regions |
| `dyrtp.near`, `dyrtp.far` | true | Use `/dyrtp near` and `/dyrtp far` |
| `dyrtp.back` | true | Use `/dyrtp back` |
| `dyrtp.stats` | true | See your own RTP count |
| `dyrtp.stats.others` | op | See another player's RTP count |
| `dyrtp.cooldown.<seconds>` | not set | Own cooldown; the lowest wins |
| `dyrtp.warmup.<seconds>` | not set | Own warmup; the lowest wins, 0 teleports at once |
| `dyrtp.price.<amount>` | not set | Own price; the lowest wins |
| `dyrtp.radius.<blocks>` | not set | Own farthest distance; the highest wins |
| `dyrtp.limit.<uses>` | not set | Own daily limit; the highest wins |

Permission checks use Bukkit's effective permission result, including explicit denial. Being OP does not provide an additional unconditional bypass. Each bypass permission is checked separately; there is no new protection bypass.

## Safety and operation lifecycle

World profiles retain center, square/circle radius, world-border, Y-range, biome and redirect settings. Normal worlds and the End use the highest motion-blocking surface excluding leaves; the Nether is scanned upwards from `min-y` to the bedrock roof for ground and headroom. End void, liquids, waterlogged blocks, configured and built-in hazardous blocks, leaf ground and obstructed headroom are rejected. The existing configurable headroom and surface policies remain available.

Searches have configurable attempt, batch, time and server-wide concurrency limits. Defaults are 240 attempts, 32 cheap candidate checks per batch, 30 seconds and 16 concurrent searches. A loaded candidate chunk is checked at up to `columns-per-chunk` columns (`nether-columns-per-chunk` in the Nether), and chunks whose planned columns were all unsafe terrain are remembered for 10 minutes (`remember-unsafe-chunks`); claims, distances and players are always checked fresh. Each search waits for one candidate chunk load before requesting another, avoiding speculative generation. Loaded and rejected candidates still use the batch budget; rejected batches and failed loads continue on a later tick, and a chunk that loaded asynchronously and failed the check is followed by the next one at once. Searches for ready spots have their own places next to the players' searches and load with normal priority. Destination preloading retains its configured radius. `load-chunks: false` prevents generation of unloaded candidates. Bukkit world access, protection queries and teleport events execute on the server thread; supported async chunk loading only loads chunks. Already-started server chunk work cannot be undone, but late callbacks cannot apply a cancelled request.

A player has one active operation. Quit, death, external teleport/world change, reload and shutdown invalidate the relevant pending operation. Movement/damage cancellation applies during warmup according to the existing settings. Final validation uses fresh terrain and protection state after warmup and after supported teleport-event redirects; it rejects disabled worlds. Teleport failure or cancellation does not start cooldown or emit success. Successful teleport starts cooldown, preserving the original timing. Existing blindness is kept; cleanup only removes an effect matching DyRTP's own effect.

First-join and death RTP remain disabled by default. `first-join-rtp.world` and `death-rtp.world` send players to another world; an empty value keeps the current behaviour. Death RTP respects `skip-if-bed-or-anchor`. Their delay callbacks are invalidated by lifecycle changes. Forced RTP requires the administrator's permission and retains the existing cause policies for cooldown/payment.

## Protection integrations

DyClaim is optional. When enabled in the protection settings and installed, DyRTP calls its existing `getClaimManager().isChunkClaimed(worldName, chunkX, chunkZ)` API without loading chunks. Signed block coordinates use arithmetic chunk conversion. Claimed chunks are excluded even for their owner or trusted players. Claims created after search are checked again before teleport.

DyClaim query/API errors and installed-but-disabled DyClaim stop RTP safely; warnings are rate limited. Explicitly disabling protection or the DyClaim hook retains the existing opt-out policy. `protection.fail-closed` controls errors from other adapters. Other existing reflection adapters remain, but their names in configuration are not proof of compatibility with every third-party version. Validate your installed integration versions separately.

## Economy and confirmation

Player targets use their complete online name, including the Floodgate prefix (for example `/dyrtp admin force .Player_Name`). TAB preserves that prefix. Names are not stripped or guessed; `.Player_Name` and `Player_Name` remain separate targets. RTP, confirmation and saved preferences are bound to the player's UUID.

Paid RTP requires Vault and a registered economy provider. Without either, RTP remains free; positive prices and enabling payments are rejected until a provider is detected. Missing Vault, missing provider and transaction/query failures are logged separately. Invalid prices are rejected. The confirmation binds the player, cause, source/destination world and quoted price, and expires; permissions and settings are checked again. A changed price/world requires a new request.

The debit happens immediately before teleport. With `economy.charge-on-success-only: true`, a failed/cancelled teleport triggers one refund through the captured provider. With `false`, a successful debit can remain charged after a teleport failure. A successful teleport keeps its debit. Failed or uncertain withdrawals/refunds are never blindly retried; logs identify the player where reconciliation is required. Vault cannot guarantee atomic transactions across provider failures.

## Configuration, upgrades and updates

Keep `plugins/DyRTP/` when replacing the JAR. Missing defaults and message keys are added without resetting custom values or translations; the stock blue prefix/title text migrates to green when unchanged. Player preferences retain their YAML format. Malformed config/messages/player data and invalid bounded settings reject reload while preserving running settings. Administrative edits are validated separately before saving. Check the console when a reload/edit is rejected.

The existing Modrinth checker requests versions for the current Minecraft version and server loader every six hours. It selects stable releases, recognizes Beta-to-stable upgrades and links to the selected version. HTTP/parse errors are reported separately from an empty compatible feed. It notifies the console and players with `dyrtp.admin`; it does not install updates.

## Build and verification

Release listing: Minecraft 1.20 to 26.4.1 on Bukkit, Spigot, Paper and Purpur, and Folia builds up to 26.3. Compile target: Java 17 and Purpur/Bukkit API 1.20.4. Runtime Java requirements follow your Minecraft server version. The 1.1.0 checks exercised Purpur 1.20.4 build 2176 on Java 21 and Spigot 26.3 on Java 25; the listing is broader than the live matrix and does not establish verified compatibility with every Minecraft, Spigot, Purpur or protection-provider version.

```text
gradle clean build
```

Use Gradle 9.1 with Java 25, or a Gradle/JDK combination supporting the Java 17 source target. The JAR is `build/libs/DyRTP-1.6.0.jar`. JUnit/Mockito tests are test dependencies only. See [verification record](docs/verification.md) for automated versus actual server coverage and limitations, and [changelog](CHANGELOG.md) for changes from the last stable 1.0.0 release.

An isolated [BetterRTP comparison](docs/betterrtp-comparison.md) records common command-to-teleport measurements across five scenarios. Results vary by profile; they do not establish a universal performance or safety advantage.

## License

DyRTP Source-Available License 1.0, the same terms as DyClaim: free to use and modify, no paid distribution, public source for distributed versions. It is a custom source-available license, not an OSI-approved open-source license. Versions up to 1.0.1 were distributed under `LGPL-3.0-only` and keep that license. See [LICENSE](LICENSE).

## Get started

1. Stop the server and back up the current JAR and complete `plugins/DyRTP/` folder.
2. Install `DyRTP-1.6.0.jar` and start the server to generate any missing defaults.
3. Configure your worlds, safety checks and English/Turkish messages.
4. Run `/dyrtp admin reload` to apply valid settings.

First-join and death RTP remain disabled until configured. Core RTP needs no other plugin; paid RTP requires Vault and an economy provider.

## Source and support

[Documentation](https://github.com/DyPlugin/DyRTP#readme) · [Report an issue](https://github.com/DyPlugin/DyRTP/issues) · [License](https://github.com/DyPlugin/DyRTP/blob/main/LICENSE)

**By Claww / DyPlugin.**
