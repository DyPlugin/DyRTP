package dev.dyrtp.command;

import dev.dyrtp.DyRTP;
import dev.dyrtp.lang.Language;
import dev.dyrtp.lang.MessageService;
import dev.dyrtp.protection.HookStatus;
import dev.dyrtp.protection.ProtectionService;
import dev.dyrtp.rtp.BiomeChoices;
import dev.dyrtp.rtp.DistancePreset;
import dev.dyrtp.rtp.RtpCause;
import dev.dyrtp.rtp.RtpService;
import dev.dyrtp.rtp.WorldChoices;
import dev.dyrtp.portal.PortalStore;
import dev.dyrtp.storage.PlayerDataStore;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class DyRtpCommand implements CommandExecutor, TabCompleter {

    private final DyRTP plugin;
    private final MessageService messages;
    private final ProtectionService protection;
    private final RtpService rtpService;
    private final PlayerDataStore playerDataStore;
    /** Corners picked with /dyrtp admin portal pos1|pos2, per administrator. */
    private final Map<java.util.UUID, org.bukkit.Location[]> portalCorners = new java.util.concurrent.ConcurrentHashMap<>();
    private dev.dyrtp.menu.RtpMenu menu;

    public DyRtpCommand(
            DyRTP plugin,
            MessageService messages,
            ProtectionService protection,
            RtpService rtpService,
            PlayerDataStore playerDataStore
    ) {
        this.plugin = plugin;
        this.messages = messages;
        this.protection = protection;
        this.rtpService = rtpService;
        this.playerDataStore = playerDataStore;
    }

    /** The /rtp menu window; without it the menu subcommand is unknown. */
    public void setMenu(dev.dyrtp.menu.RtpMenu menu) {
        this.menu = menu;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (matches(command.getName(), "dyra") || matches(label, "dyra")) {
            args = adminArguments(args);
        }
        if (matches(command.getName(), "onayla") || matches(label, "onayla", "confirm")) {
            return confirm(sender, args.length > 0 ? args[0] : null);
        }
        if (matches(command.getName(), "reddet") || matches(label, "reddet", "cancel")) {
            return reject(sender, args.length > 0 ? args[0] : null);
        }
        if (matches(command.getName(), "forcertp") || matches(label, "forcertp", "rtpforce")) {
            return forceRtp(sender, args, 0);
        }
        if (args.length == 0 && menu != null && dev.dyrtp.menu.RtpMenu.opensWithRtp(plugin, sender)) {
            menu.open((Player) sender);
            return true;
        }
        if (args.length == 0 || matches(args[0], "rtp", "ışınlan", "isinlan", "rastgele")) {
            return rtp(sender);
        }

        if (matches(args[0], "confirm", "onayla")) {
            return confirm(sender, args.length > 1 ? args[1] : null);
        }
        if (matches(args[0], "cancel", "reddet", "iptal")) {
            return reject(sender, args.length > 1 ? args[1] : null);
        }
        if (matches(args[0], "help", "yardım", "yardim")) {
            help(sender);
            return true;
        }
        if (matches(args[0], "reload", "yenile")) {
            return reload(sender);
        }
        if (matches(args[0], "language", "lang", "dil")) {
            return playerLanguage(sender, args);
        }
        if (matches(args[0], "biome", "biyom")) {
            return biome(sender, args);
        }
        if (matches(args[0], "admin", "yönetim", "yonetim")) {
            return admin(sender, args);
        }
        if (matches(args[0], "group", "grup", "party")) {
            return group(sender, args);
        }
        if (matches(args[0], "world", "dünya", "dunya")) {
            return world(sender, args.length > 1 ? args[1] : null);
        }
        if (matches(args[0], "near", "yakın", "yakin")) {
            return preset(sender, DistancePreset.NEAR);
        }
        if (matches(args[0], "far", "uzak")) {
            return preset(sender, DistancePreset.FAR);
        }
        if (matches(args[0], "back", "return", "geri", "dön", "don")) {
            return back(sender);
        }
        if (matches(args[0], "stats", "statistics", "istatistik", "istatistikler")) {
            return stats(sender, args);
        }
        if (matches(args[0], "info", "bilgi", "durum")) {
            return info(sender);
        }
        if (menu != null && matches(args[0], "menu", "menü", "gui")) {
            return menu(sender);
        }
        if (args.length == 1 && WorldChoices.match(plugin, sender, args[0]) != null) {
            return world(sender, args[0]);
        }

        messages.send(sender, "general.unknown-command");
        return true;
    }

    private boolean rtp(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (!sender.hasPermission("dyrtp.use")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        rtpService.request(player, RtpCause.COMMAND);
        return true;
    }

    /** /dyrtp menu: the window with every RTP choice the player has. */
    private boolean menu(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
        } else if (!sender.hasPermission("dyrtp.use")) {
            messages.send(sender, "general.no-permission");
        } else if (!dev.dyrtp.menu.RtpMenu.available(plugin, sender)) {
            messages.send(sender, "menu.disabled");
        } else {
            menu.open(player);
        }
        return true;
    }

    private boolean biome(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (!sender.hasPermission("dyrtp.use") || !sender.hasPermission("dyrtp.biome")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (!plugin.getConfig().getBoolean("biome-selection.enabled", true)) {
            messages.send(sender, "rtp.biome-disabled");
            return true;
        }
        if (args.length < 2) {
            messages.send(sender, "rtp.biome-usage");
            return true;
        }
        String biome = BiomeChoices.match(plugin, String.join("_", java.util.Arrays.copyOfRange(args, 1, args.length)));
        if (biome == null) {
            messages.send(sender, "rtp.biome-unknown", Map.of("{biome}", args[1]));
            return true;
        }
        rtpService.request(player, RtpCause.COMMAND, biome);
        return true;
    }

    /** /dyrtp world <world>, or /rtp <world>: search in a world the player may choose. */
    private boolean world(CommandSender sender, String name) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (!sender.hasPermission("dyrtp.use")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (!WorldChoices.enabled(plugin)) {
            messages.send(sender, "rtp.world-choice-disabled");
            return true;
        }
        List<String> choices = WorldChoices.available(plugin, sender);
        String list = choices.isEmpty() ? "-" : String.join(", ", choices);
        if (name == null) {
            messages.send(sender, "rtp.world-usage", Map.of("{worlds}", list));
            return true;
        }
        org.bukkit.World world = WorldChoices.match(plugin, sender, name);
        if (world == null) {
            messages.send(sender, "rtp.world-unknown", Map.of("{world}", name, "{worlds}", list));
            return true;
        }
        rtpService.request(player, RtpCause.COMMAND, null, world);
        return true;
    }

    /** /dyrtp near and /dyrtp far: a search between the distances in distance-presets. */
    private boolean preset(CommandSender sender, String name) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (!sender.hasPermission("dyrtp.use")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        DistancePreset preset = DistancePreset.load(plugin, name);
        if (preset == null) {
            messages.send(sender, "rtp.preset-disabled");
            return true;
        }
        if (!sender.hasPermission(preset.permission())) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        rtpService.request(player, RtpCause.COMMAND, preset);
        return true;
    }

    /** /dyrtp back: once, to where the player stood before their last RTP. */
    private boolean back(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (!sender.hasPermission("dyrtp.use") || !sender.hasPermission("dyrtp.back")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        switch (rtpService.back(player)) {
            case DISABLED -> messages.send(sender, "back.disabled");
            case NONE -> messages.send(sender, "back.none");
            case BUSY -> messages.send(sender, "rtp.already-running");
            case COOLDOWN -> messages.send(sender, "back.cooldown",
                    Map.of("{time}", rtpService.formatCooldown(player, rtpService.backCooldown(player))));
            case STARTED -> { }
        }
        return true;
    }

    /** /dyrtp stats [player]: how many successful random teleports a player made. */
    private boolean stats(CommandSender sender, String[] args) {
        if (!plugin.getConfig().getBoolean("stats.enabled", false)) {
            messages.send(sender, "stats.disabled");
            return true;
        }
        if (args.length > 1) {
            if (!sender.hasPermission("dyrtp.stats.others")) {
                messages.send(sender, "general.no-permission");
                return true;
            }
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                messages.send(sender, "general.player-not-found", Map.of("{player}", args[1]));
                return true;
            }
            messages.send(sender, "stats.other", Map.of("{player}", target.getName(),
                    "{count}", String.valueOf(playerDataStore.rtpCount(target.getUniqueId()))));
            return true;
        }
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (!sender.hasPermission("dyrtp.stats")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        messages.send(sender, "stats.self", Map.of("{count}", String.valueOf(playerDataStore.rtpCount(player.getUniqueId()))));
        return true;
    }

    /** /dyrtp info: what /rtp would do for this player right now: world, distance, price, cooldown and uses left. */
    private boolean info(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (!sender.hasPermission("dyrtp.use")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (!infoChoice(sender)) {
            messages.send(sender, "info.disabled");
            return true;
        }
        messages.send(sender, "info.header");
        org.bukkit.World world = rtpService.destinationWorld(player);
        if (world == null || !plugin.getConfig().getBoolean("rtp.enabled", true)) {
            messages.send(sender, "info.world-none");
        } else {
            messages.send(sender, "info.world", Map.of("{world}", world.getName()));
            int[] range = rtpService.distanceRange(player);
            if (range != null) {
                messages.send(sender, "info.distance", Map.of("{min}", String.valueOf(range[0]), "{max}", String.valueOf(range[1])));
            }
        }
        double price = rtpService.price(player);
        if (price > 0 && plugin.getEconomy() != null) messages.send(sender, "info.price", Map.of("{cost}", plugin.getEconomy().format(price)));
        else messages.send(sender, "info.free");
        long cooldown = rtpService.cooldownRemaining(player);
        if (cooldown > 0) messages.send(sender, "info.cooldown", Map.of("{time}", rtpService.formatCooldown(player, cooldown)));
        else messages.send(sender, "info.ready");
        var daily = rtpService.daily();
        if (daily != null && daily.applies(player)) {
            messages.send(sender, "info.daily", Map.of("{left}", String.valueOf(daily.remaining(player)),
                    "{limit}", String.valueOf(daily.limit(player))));
        }
        if (rtpService.hasReturnPoint(player)) messages.send(sender, "info.back");
        messages.send(sender, "info.footer");
        return true;
    }

    /** /dyrtp admin status: platform, ready spots per world, remembered chunks and protection hooks. */
    private boolean status(CommandSender sender) {
        messages.send(sender, "status.header");
        String version = plugin.getDescription() == null ? "?" : plugin.getDescription().getVersion();
        String platform = dev.dyrtp.platform.Scheduler.FOLIA ? "Folia" : rtpPlatform();
        messages.send(sender, "status.version", Map.of("{version}", version, "{platform}", platform));
        int size = rtpService.queue().size();
        for (org.bukkit.World world : Bukkit.getWorlds()) {
            if (dev.dyrtp.util.ConfigCache.stringSet(plugin.getConfig(), "rtp.disabled-worlds").contains(world.getName())) continue;
            messages.send(sender, "status.queue", Map.of("{world}", world.getName(),
                    "{ready}", String.valueOf(rtpService.queue().ready(world)), "{size}", String.valueOf(size)));
        }
        var memory = rtpService.searchMemory();
        messages.send(sender, "status.memory", Map.of("{chunks}", String.valueOf(memory == null ? 0 : memory.size())));
        if (protection != null) {
            for (HookStatus hook : protection.statuses()) {
                if (!hook.available()) continue;
                messages.send(sender, "status.hook", Map.of("{id}", hook.id(),
                        "{state}", messages.get(sender, hook.enabled() ? "status.enabled" : "status.disabled")));
            }
        }
        messages.send(sender, "status.footer");
        return true;
    }

    private static String rtpPlatform() {
        // Paper and Purpur answer with their own name; Spigot answers CraftBukkit.
        String name = Bukkit.getName();
        return name == null || name.isBlank() || name.equals("CraftBukkit") ? "Spigot" : name;
    }

    /** /dyrtp admin test [world]: runs one search and reports how long it took; nobody is teleported. */
    private boolean test(CommandSender sender, String[] args) {
        org.bukkit.World world;
        if (args.length > 2) world = Bukkit.getWorld(args[2]);
        else if (sender instanceof Player player) world = player.getWorld();
        else world = Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().get(0);
        if (world == null) {
            messages.send(sender, "signs.unknown-world", Map.of("{world}", args.length > 2 ? args[2] : "-"));
            return true;
        }
        String name = world.getName();
        messages.send(sender, "admin.test-started", Map.of("{world}", name));
        long started = System.nanoTime();
        rtpService.testSearch(world).whenComplete((result, error) -> {
            String millis = String.valueOf((System.nanoTime() - started) / 1_000_000L);
            Runnable report = () -> {
                if (error == null && result != null && result.location() != null) {
                    org.bukkit.Location at = result.location();
                    messages.send(sender, "admin.test-found", Map.of("{world}", name, "{x}", String.valueOf(at.getBlockX()),
                            "{y}", String.valueOf(at.getBlockY()), "{z}", String.valueOf(at.getBlockZ()),
                            "{attempts}", String.valueOf(result.attempts()), "{ms}", millis));
                } else {
                    messages.send(sender, "admin.test-failed", Map.of("{world}", name,
                            "{attempts}", String.valueOf(result == null ? 0 : result.attempts()), "{ms}", millis));
                }
                var timing = result == null ? null : result.timing();
                if (timing != null) messages.send(sender, "admin.test-timing", Map.of("{loads}", String.valueOf(timing.chunkLoads()),
                        "{wait}", String.valueOf(timing.waitMillis()), "{check}", String.valueOf(timing.checkMillis())));
            };
            // Folia: a player hears back on their own thread, the console on the global one.
            if (sender instanceof Player player) plugin.scheduler().runFor(player, report);
            else plugin.scheduler().runMain(report);
        });
        return true;
    }

    /** /dyrtp admin portal pos1 | pos2 | create <name> [world] | delete <name> | list */
    private boolean portal(CommandSender sender, String[] args) {
        PortalStore store = plugin.getPortals();
        if (args.length < 3 || matches(args[2], "list", "liste")) {
            if (store.all().isEmpty()) {
                messages.send(sender, "portals.none");
                return true;
            }
            messages.send(sender, "portals.list-header");
            for (PortalStore.Portal portal : store.all()) {
                messages.send(sender, "portals.list-entry", Map.of("{name}", portal.name(), "{world}", portal.world(),
                        "{from}", portal.minX() + " " + portal.minY() + " " + portal.minZ(),
                        "{to}", portal.maxX() + " " + portal.maxY() + " " + portal.maxZ(),
                        "{target}", portal.target().isEmpty() ? portal.world() : portal.target()));
            }
            return true;
        }
        if (matches(args[2], "delete", "remove", "sil")) {
            if (args.length < 4) {
                messages.send(sender, "portals.usage");
                return true;
            }
            messages.send(sender, store.remove(args[3]) ? "portals.deleted" : "portals.unknown", Map.of("{name}", args[3]));
            return true;
        }
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        boolean first = matches(args[2], "pos1", "konum1");
        if (first || matches(args[2], "pos2", "konum2")) {
            org.bukkit.Location[] corners = portalCorners.computeIfAbsent(player.getUniqueId(), id -> new org.bukkit.Location[2]);
            org.bukkit.Location at = player.getLocation().getBlock().getLocation();
            corners[first ? 0 : 1] = at;
            messages.send(sender, first ? "portals.pos1" : "portals.pos2", Map.of("{x}", String.valueOf(at.getBlockX()),
                    "{y}", String.valueOf(at.getBlockY()), "{z}", String.valueOf(at.getBlockZ())));
            return true;
        }
        if (matches(args[2], "create", "oluştur", "olustur")) {
            if (args.length < 4 || !args[3].matches("[A-Za-z0-9_-]{1,32}")) {
                messages.send(sender, "portals.usage");
                return true;
            }
            org.bukkit.Location[] corners = portalCorners.get(player.getUniqueId());
            if (corners == null || corners[0] == null || corners[1] == null) {
                messages.send(sender, "portals.need-corners");
                return true;
            }
            if (!sameLoadedWorld(corners[0], corners[1])) {
                messages.send(sender, "portals.same-world");
                return true;
            }
            PortalStore.Portal portal = PortalStore.Portal.of(args[3], corners[0], corners[1], args.length > 4 ? args[4] : "");
            if (portal.maxX() - portal.minX() >= PortalStore.MAX_SIDE || portal.maxY() - portal.minY() >= PortalStore.MAX_SIDE
                    || portal.maxZ() - portal.minZ() >= PortalStore.MAX_SIDE) {
                messages.send(sender, "portals.too-big", Map.of("{max}", String.valueOf(PortalStore.MAX_SIDE)));
                return true;
            }
            if (!portal.target().isEmpty() && Bukkit.getWorld(portal.target()) == null) {
                messages.send(sender, "signs.unknown-world", Map.of("{world}", portal.target()));
                return true;
            }
            if (!store.put(portal)) {
                messages.send(sender, "general.reload-failed");
                return true;
            }
            portalCorners.remove(player.getUniqueId());
            messages.send(sender, "portals.created", Map.of("{name}", portal.name(),
                    "{target}", portal.target().isEmpty() ? portal.world() : portal.target()));
            return true;
        }
        messages.send(sender, "portals.usage");
        return true;
    }

    /** False as well when a corner's world was unloaded meanwhile; Location#getWorld throws then. */
    private static boolean sameLoadedWorld(org.bukkit.Location first, org.bukkit.Location second) {
        try {
            return first.getWorld() != null && first.getWorld().equals(second.getWorld());
        } catch (IllegalArgumentException unloaded) {
            return false;
        }
    }

    /** /dyrtp group [player | join | decline | leave]: travel together with your next RTP. */
    private boolean group(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        var groups = rtpService.groups();
        if (!groups.enabled()) {
            messages.send(sender, "group.disabled");
            return true;
        }
        if (!sender.hasPermission("dyrtp.group")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (args.length >= 2 && matches(args[1], "join", "katil", "katıl", "accept", "kabul")) {
            var invite = groups.accept(player, args.length > 2 ? args[2] : null);
            if (invite == null) {
                messages.send(sender, "group.no-invite");
                return true;
            }
            messages.send(sender, "group.joined", Map.of("{leader}", invite.leaderName()));
            Player leader = Bukkit.getPlayer(invite.leader());
            if (leader != null) messages.send(leader, "group.member-joined", Map.of("{player}", player.getName()));
            return true;
        }
        if (args.length >= 2 && matches(args[1], "decline", "reddet", "deny")) {
            var invite = groups.decline(player, args.length > 2 ? args[2] : null);
            if (invite == null) {
                messages.send(sender, "group.no-invite");
                return true;
            }
            messages.send(sender, "group.declined", Map.of("{leader}", invite.leaderName()));
            Player leader = Bukkit.getPlayer(invite.leader());
            if (leader != null) messages.send(leader, "group.member-declined", Map.of("{player}", player.getName()));
            return true;
        }
        if (args.length >= 2 && matches(args[1], "leave", "ayril", "ayrıl", "disband", "dagit", "dağıt")) {
            java.util.List<java.util.UUID> before = groups.members(player.getUniqueId());
            java.util.UUID leader = groups.leave(player.getUniqueId());
            if (leader == null) {
                messages.send(sender, "group.none");
            } else if (leader.equals(player.getUniqueId())) {
                messages.send(sender, "group.disbanded");
                for (java.util.UUID id : before) {
                    Player member = Bukkit.getPlayer(id);
                    if (member != null) messages.send(member, "group.disbanded-by", Map.of("{leader}", player.getName()));
                }
            } else {
                messages.send(sender, "group.left");
            }
            return true;
        }
        if (args.length < 2) {
            java.util.List<java.util.UUID> members = groups.members(player.getUniqueId());
            java.util.UUID leaderId = groups.leaderOf(player.getUniqueId());
            if (members.isEmpty() && leaderId == null) {
                messages.send(sender, "group.usage");
                return true;
            }
            java.util.UUID lead = members.isEmpty() ? leaderId : player.getUniqueId();
            java.util.List<String> names = new ArrayList<>();
            for (java.util.UUID id : groups.members(lead)) {
                org.bukkit.OfflinePlayer member = Bukkit.getOfflinePlayer(id);
                names.add(member.getName() == null ? id.toString().substring(0, 8) : member.getName());
            }
            org.bukkit.OfflinePlayer leaderPlayer = Bukkit.getOfflinePlayer(lead);
            messages.send(sender, "group.list", Map.of("{leader}", String.valueOf(leaderPlayer.getName()),
                    "{members}", String.join(", ", names), "{count}", String.valueOf(names.size() + 1),
                    "{max}", String.valueOf(groups.maxSize())));
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            messages.send(sender, "general.player-not-found", Map.of("{player}", args[1]));
            return true;
        }
        String token = java.util.UUID.randomUUID().toString();
        switch (groups.invite(player, target, token)) {
            case SELF -> messages.send(sender, "group.self");
            case FULL -> messages.send(sender, "group.full", Map.of("{max}", String.valueOf(groups.maxSize())));
            case ALREADY_MEMBER -> messages.send(sender, "group.already", Map.of("{player}", target.getName()));
            case IN_OTHER_GROUP -> messages.send(sender, "group.in-other");
            case SENT -> {
                messages.send(sender, "group.invited", Map.of("{player}", target.getName()));
                messages.send(target, "group.invite", Map.of("{leader}", player.getName()));
                boolean turkish = messages.language(target) == Language.TR;
                net.md_5.bungee.api.chat.TextComponent join = new net.md_5.bungee.api.chat.TextComponent(
                        net.md_5.bungee.api.chat.TextComponent.fromLegacyText(messages.get(target, "group.join-button")));
                join.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND,
                        (turkish ? "/dyrtp:dyrtp grup katıl " : "/dyrtp:dyrtp group join ") + token));
                net.md_5.bungee.api.chat.TextComponent decline = new net.md_5.bungee.api.chat.TextComponent(
                        net.md_5.bungee.api.chat.TextComponent.fromLegacyText(messages.get(target, "group.decline-button")));
                decline.setClickEvent(new net.md_5.bungee.api.chat.ClickEvent(net.md_5.bungee.api.chat.ClickEvent.Action.RUN_COMMAND,
                        (turkish ? "/dyrtp:dyrtp grup reddet " : "/dyrtp:dyrtp group decline ") + token));
                try {
                    target.spigot().sendMessage(join, new net.md_5.bungee.api.chat.TextComponent(" "), decline);
                } catch (UnsupportedOperationException noChatComponents) {
                    messages.send(target, "group.invite-plain");
                }
            }
        }
        return true;
    }

    private boolean confirm(CommandSender sender, String token) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (!sender.hasPermission("dyrtp.use")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (token == null) rtpService.confirm(player);
        else rtpService.confirm(player, token);
        return true;
    }

    private boolean reject(CommandSender sender, String token) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (token == null) rtpService.reject(player);
        else rtpService.reject(player, token);
        return true;
    }

    private void help(CommandSender sender) {
        messages.send(sender, "general.help-header-v2");
        if (sender instanceof Player) {
            if (sender.hasPermission("dyrtp.use")) {
                messages.send(sender, "general.help-rtp");
                messages.send(sender, "general.help-confirm");
            }
            messages.send(sender, "general.help-cancel");
            if (sender.hasPermission("dyrtp.biome") && plugin.getConfig().getBoolean("biome-selection.enabled", true)) {
                messages.send(sender, "general.help-biome");
            }
            if (sender.hasPermission("dyrtp.group") && rtpService.groups().enabled()) {
                messages.send(sender, "general.help-group");
            }
            if (sender.hasPermission("dyrtp.use") && !WorldChoices.available(plugin, sender).isEmpty()) {
                messages.send(sender, "general.help-world");
            }
            if (presetChoice(sender, DistancePreset.NEAR) || presetChoice(sender, DistancePreset.FAR)) {
                messages.send(sender, "general.help-near");
            }
            if (backChoice(sender)) {
                messages.send(sender, "general.help-back");
            }
            if (statsChoice(sender)) {
                messages.send(sender, "general.help-stats");
            }
            if (infoChoice(sender)) {
                messages.send(sender, "general.help-info");
            }
            if (menu != null && dev.dyrtp.menu.RtpMenu.available(plugin, sender)) {
                messages.send(sender, "general.help-menu");
            }
            messages.send(sender, "general.help-language");
        }
        if (sender.hasPermission("dyrtp.admin")) {
            messages.send(sender, "general.help-admin");
        }
        messages.send(sender, "general.help-footer");
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("dyrtp.admin")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (args.length < 2 || matches(args[1], "help", "yardım", "yardim")) {
            for (String line : messages.getList(sender, "admin.help-v7")) {
                sender.sendMessage(line);
            }
            return true;
        }

        String sub = normalize(args[1]);
        if (matches(sub, "force", "zorla", "forcertp", "rtpforce")) {
            return forceRtp(sender, args, 2);
        }
        if (matches(sub, "reload", "yenile")) {
            return reload(sender);
        }
        if (matches(sub, "radius", "limit", "sınır", "sinir")) {
            return radius(sender, args);
        }
        if (matches(sub, "minradius", "enyakın", "enyakin")) {
            return radiusValue(sender, "rtp.default-world.min-radius", args, 2);
        }
        if (matches(sub, "maxradius", "enuzak")) {
            return radiusValue(sender, "rtp.default-world.max-radius", args, 2);
        }
        if (matches(sub, "language", "lang", "dil")) {
            return globalLanguage(sender, args);
        }
        if (matches(sub, "economy", "ekonomi")) {
            return economy(sender, args);
        }
        if (matches(sub, "price", "fiyat", "ücret", "ucret")) {
            return price(sender, args);
        }
        if (matches(sub, "warmup", "delay", "gecikme", "bekletme", "ışınlanmabeklemesi", "isinlanmabeklemesi")) {
            return secondsFeature(sender, args, "warmup.enabled", "warmup.seconds");
        }
        if (matches(sub, "cooldown", "bekleme")) {
            return secondsFeature(sender, args, "cooldown.enabled", "cooldown.seconds");
        }
        if (matches(sub, "portal", "portallar")) {
            return portal(sender, args);
        }
        if (matches(sub, "test", "dene")) {
            return test(sender, args);
        }
        if (matches(sub, "status", "durum")) {
            return status(sender);
        }

        messages.send(sender, "general.unknown-command");
        return true;
    }

    private boolean reload(CommandSender sender) {
        if (!sender.hasPermission("dyrtp.admin")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (plugin.tryReloadPlugin()) {
            messages.send(sender, "general.reload");
        } else {
            messages.send(sender, "general.reload-failed");
        }
        return true;
    }

    private boolean forceRtp(CommandSender sender, String[] args, int targetIndex) {
        if (!sender.hasPermission("dyrtp.admin")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (args.length <= targetIndex) {
            messages.send(sender, "general.invalid-value");
            return true;
        }
        String targetName = join(args, targetIndex);
        Player target = findOnlinePlayer(targetName);
        if (target == null) {
            messages.send(sender, "general.player-not-found", Map.of("{player}", targetName));
            return true;
        }
        rtpService.request(target, RtpCause.FORCE);
        messages.send(sender, "admin.force-started", Map.of("{player}", target.getName()));
        return true;
    }

    private boolean playerLanguage(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.player-only");
            return true;
        }
        if (args.length < 2) {
            messages.send(sender, "general.invalid-language");
            return true;
        }
        String language = normalize(args[1]);
        language = normalizeLanguage(language);
        if (!language.equals("auto") && !Language.codes().contains(language)) {
            messages.send(sender, "general.invalid-language");
            return true;
        }
        playerDataStore.setLanguage(player.getUniqueId(), language);
        messages.send(sender, "general.language-changed", Map.of("{language}", displayLanguage(sender, language)));
        return true;
    }

    private boolean globalLanguage(CommandSender sender, String[] args) {
        if (args.length < 3) {
            messages.send(sender, "general.invalid-language");
            return true;
        }
        String language = normalize(args[2]);
        language = normalizeLanguage(language);
        if (!language.equals("auto") && !Language.codes().contains(language)) {
            messages.send(sender, "general.invalid-language");
            return true;
        }
        if (!applyChanges(sender, Map.of("language.default", language, "language.use-player-locale", language.equals("auto")))) {
            return true;
        }
        messages.send(sender, "admin.global-language-changed", Map.of("{language}", displayLanguage(sender, language)));
        return true;
    }

    private boolean radius(CommandSender sender, String[] args) {
        if (args.length < 4) {
            messages.send(sender, "general.invalid-value");
            return true;
        }
        String target = normalize(args[2]);
        if (matches(target, "min", "minimum", "closest", "near", "enyakın", "enyakin")) {
            return radiusValue(sender, "rtp.default-world.min-radius", args, 3);
        }
        if (matches(target, "max", "maximum", "farthest", "far", "enuzak")) {
            return radiusValue(sender, "rtp.default-world.max-radius", args, 3);
        }
        messages.send(sender, "general.invalid-value");
        return true;
    }

    private boolean radiusValue(CommandSender sender, String path, String[] args, int valueIndex) {
        if (args.length <= valueIndex) {
            messages.send(sender, "general.invalid-value");
            return true;
        }
        try {
            int value = Integer.parseInt(args[valueIndex]);
            if (value < 0 || value > 29_999_984) {
                messages.send(sender, "general.invalid-value");
                return true;
            }
            int min = plugin.getConfig().getInt("rtp.default-world.min-radius", 500);
            int max = plugin.getConfig().getInt("rtp.default-world.max-radius", 5000);
            if (path.endsWith("min-radius")) {
                if (value >= max) {
                    messages.send(sender, "general.invalid-value");
                    return true;
                }
            } else if (value <= min
                    || Math.abs(plugin.getConfig().getDouble("rtp.default-world.center-x", 0)) + value > 30_000_000
                    || Math.abs(plugin.getConfig().getDouble("rtp.default-world.center-z", 0)) + value > 30_000_000) {
                messages.send(sender, "general.invalid-value");
                return true;
            }
            if (!applyChanges(sender, Map.of(path, value))) return true;
            updated(sender, path, value);
        } catch (NumberFormatException e) {
            messages.send(sender, "general.invalid-value");
        }
        return true;
    }

    private boolean economy(CommandSender sender, String[] args) {
        if (args.length < 3) {
            messages.send(sender, "general.invalid-value");
            return true;
        }
        Boolean bool = parseBoolean(args[2]);
        if (bool != null) {
            if (bool && !requireEconomyProvider(sender)) return true;
            boolean defaultPriceApplied = bool && plugin.getConfig().getDouble("economy.cost", 0.0D) <= 0.0D;
            Map<String, Object> changes = new java.util.HashMap<>();
            changes.put("economy.enabled", bool);
            if (defaultPriceApplied) changes.put("economy.cost", 100.0D);
            if (!applyChanges(sender, changes)) return true;
            updated(sender, "economy.enabled", bool);
            if (defaultPriceApplied) {
                updated(sender, "economy.cost", 100.0D);
            }
            return true;
        }
        try {
            double cost = Double.parseDouble(args[2].replace(',', '.'));
            if (!Double.isFinite(cost) || cost < 0) {
                messages.send(sender, "general.invalid-value");
                return true;
            }
            if (cost > 0 && !requireEconomyProvider(sender)) return true;
            if (!applyChanges(sender, Map.of("economy.cost", cost, "economy.enabled", cost > 0.0D))) return true;
            updated(sender, "economy.cost", cost);
        } catch (NumberFormatException e) {
            messages.send(sender, "general.invalid-value");
        }
        return true;
    }

    private boolean price(CommandSender sender, String[] args) {
        if (args.length < 3) {
            messages.send(sender, "general.invalid-value");
            return true;
        }
        try {
            double cost = Double.parseDouble(args[2].replace(',', '.'));
            if (!Double.isFinite(cost) || cost < 0) {
                messages.send(sender, "general.invalid-value");
                return true;
            }
            if (cost > 0 && !requireEconomyProvider(sender)) return true;
            if (!applyChanges(sender, Map.of("economy.cost", cost, "economy.enabled", cost > 0.0D))) return true;
            updated(sender, "economy.cost", cost);
        } catch (NumberFormatException e) {
            messages.send(sender, "general.invalid-value");
        }
        return true;
    }

    private boolean secondsFeature(CommandSender sender, String[] args, String enabledPath, String secondsPath) {
        if (args.length < 3) {
            messages.send(sender, "general.invalid-value");
            return true;
        }
        Boolean bool = parseBoolean(args[2]);
        Map<String, Object> changes = new java.util.HashMap<>();
        Object shown;
        String path;
        if (bool != null) {
            changes.put(enabledPath, bool);
            if (bool && plugin.getConfig().getInt(secondsPath, 0) <= 0) {
                changes.put(secondsPath, 3);
            }
            shown = bool;
            path = enabledPath;
        } else {
            try {
                int seconds = Integer.parseInt(args[2]);
                if (seconds < 0 || (secondsPath.equals("warmup.seconds") && seconds > 86_400)) {
                    messages.send(sender, "general.invalid-value");
                    return true;
                }
                changes.put(secondsPath, seconds);
                changes.put(enabledPath, seconds > 0);
                if (seconds > 0) {
                    shown = seconds + "s";
                    path = secondsPath;
                } else {
                    shown = false;
                    path = enabledPath;
                }
            } catch (NumberFormatException e) {
                messages.send(sender, "general.invalid-value");
                return true;
            }
        }
        if (!applyChanges(sender, changes)) return true;
        updated(sender, path, shown);
        return true;
    }

    private boolean requireEconomyProvider(CommandSender sender) {
        if (plugin.getEconomy() != null && plugin.getEconomy().available()) return true;
        messages.send(sender, "rtp.economy-missing");
        return false;
    }

    private boolean applyChanges(CommandSender sender, Map<String, Object> changes) {
        if (plugin.applyConfigChanges(changes)) return true;
        messages.send(sender, "general.reload-failed");
        return false;
    }

    private void updated(CommandSender sender, String path, Object value) {
        String message = value instanceof Boolean bool
                ? (bool ? "general.setting-enabled" : "general.setting-disabled")
                : "general.setting-changed";
        messages.send(sender, message, Map.of(
                "{path}", path,
                "{setting}", settingName(sender, path),
                "{value}", displayValue(sender, value)
        ));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (matches(command.getName(), "dyra") || matches(alias, "dyra")) {
            args = adminArguments(args);
        }
        boolean tr = messages.language(sender) == Language.TR;
        if (args.length == 1) {
            if (matches(command.getName(), "forcertp")) {
                if (!sender.hasPermission("dyrtp.admin")) return List.of();
                return startsWith(args[0], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
            }
            if (matches(command.getName(), "onayla", "reddet")) return List.of();
            List<String> words = new ArrayList<>();
            words.add(tr ? "yardım" : "help");
            if (sender instanceof Player) {
                words.add(tr ? "dil" : "language");
                words.add(tr ? "reddet" : "cancel");
                if (sender.hasPermission("dyrtp.use")) {
                    words.add(tr ? "ışınlan" : "rtp");
                    words.add(tr ? "onayla" : "confirm");
                    if (biomeChoice(sender)) words.add(tr ? "biyom" : "biome");
                    if (sender.hasPermission("dyrtp.group") && rtpService.groups().enabled()) words.add(tr ? "grup" : "group");
                    if (!WorldChoices.available(plugin, sender).isEmpty()) words.add(tr ? "dünya" : "world");
                    if (presetChoice(sender, DistancePreset.NEAR)) words.add(tr ? "yakın" : "near");
                    if (presetChoice(sender, DistancePreset.FAR)) words.add(tr ? "uzak" : "far");
                    if (backChoice(sender)) words.add(tr ? "geri" : "back");
                }
                if (statsChoice(sender)) words.add(tr ? "istatistik" : "stats");
                if (infoChoice(sender)) words.add(tr ? "bilgi" : "info");
                if (menu != null && dev.dyrtp.menu.RtpMenu.available(plugin, sender)) words.add(tr ? "menü" : "menu");
            }
            if (sender.hasPermission("dyrtp.admin")) words.add("admin");
            return startsWith(args[0], words);
        }
        if (args.length == 2 && matches(args[0], "group", "grup", "party") && sender.hasPermission("dyrtp.group")) {
            List<String> words = new ArrayList<>(tr ? List.of("katıl", "reddet", "ayrıl") : List.of("join", "decline", "leave"));
            Bukkit.getOnlinePlayers().stream().filter(online -> !online.equals(sender)).map(Player::getName).forEach(words::add);
            return startsWith(args[1], words);
        }
        if (args.length == 2 && matches(args[0], "stats", "statistics", "istatistik", "istatistikler")
                && sender.hasPermission("dyrtp.stats.others") && plugin.getConfig().getBoolean("stats.enabled", false)) {
            return startsWith(args[1], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
        }
        if (args.length == 2 && matches(args[0], "world", "dünya", "dunya")) {
            return sender.hasPermission("dyrtp.use") ? startsWith(args[1], WorldChoices.available(plugin, sender)) : List.of();
        }
        if (args.length == 2 && matches(args[0], "biome", "biyom")) {
            return biomeChoice(sender) ? startsWith(args[1], BiomeChoices.available(plugin)) : List.of();
        }
        if (args.length == 2 && matches(args[0], "language", "lang", "dil")) {
            return sender instanceof Player
                    ? startsWith(args[1], languageChoices(tr))
                    : List.of();
        }
        if (args.length == 0 || !sender.hasPermission("dyrtp.admin")
                || !matches(args[0], "admin", "yönetim", "yonetim")) {
            return List.of();
        }
        if (args.length == 2) {
            return startsWith(args[1], tr
                    ? List.of("yardım", "yenile", "dil", "ekonomi", "fiyat", "bekleme", "gecikme", "sınır", "zorla", "portal", "test", "durum")
                    : List.of("help", "reload", "language", "economy", "price", "cooldown", "delay", "radius", "force", "portal", "test", "status"));
        }
        if (args.length == 3 && matches(args[1], "test", "dene")) {
            return startsWith(args[2], Bukkit.getWorlds().stream().map(org.bukkit.World::getName).toList());
        }
        if (args.length == 3 && matches(args[1], "portal", "portallar")) {
            return startsWith(args[2], tr ? List.of("konum1", "konum2", "oluştur", "sil", "liste")
                    : List.of("pos1", "pos2", "create", "delete", "list"));
        }
        if (args.length == 4 && matches(args[1], "portal", "portallar") && matches(args[2], "delete", "remove", "sil")) {
            return startsWith(args[3], plugin.getPortals().all().stream().map(PortalStore.Portal::name).toList());
        }
        if (args.length == 5 && matches(args[1], "portal", "portallar") && matches(args[2], "create", "oluştur", "olustur")) {
            return startsWith(args[4], Bukkit.getWorlds().stream().map(org.bukkit.World::getName).toList());
        }
        if (args.length == 3 && matches(args[1], "force", "zorla", "forcertp", "rtpforce")) {
            return startsWith(args[2], Bukkit.getOnlinePlayers().stream().map(Player::getName).toList());
        }
        if (args.length == 3 && matches(args[1], "language", "lang", "dil")) {
            return startsWith(args[2], languageChoices(tr));
        }
        if (args.length == 3 && matches(args[1], "economy", "ekonomi")) {
            return startsWith(args[2], tr ? List.of("aç", "kapat") : List.of("on", "off"));
        }
        if (args.length == 3 && matches(args[1], "price", "fiyat", "ücret", "ucret")) {
            return startsWith(args[2], List.of("0", "100", "500", "1000"));
        }
        if (args.length == 3 && matches(args[1], "warmup", "delay", "gecikme", "bekletme", "ışınlanmabeklemesi", "isinlanmabeklemesi")) {
            return startsWith(args[2], tr ? List.of("3", "5", "10", "kapalı") : List.of("3", "5", "10", "off"));
        }
        if (args.length == 3 && matches(args[1], "cooldown", "bekleme")) {
            return startsWith(args[2], tr ? List.of("60", "300", "600", "kapalı") : List.of("60", "300", "600", "off"));
        }
        if (args.length == 3 && matches(args[1], "radius", "limit", "sınır", "sinir")) {
            return startsWith(args[2], tr ? List.of("enyakın", "enuzak") : List.of("min", "max"));
        }
        if (args.length == 4 && matches(args[1], "radius", "limit", "sınır", "sinir")) {
            return startsWith(args[3], matches(args[2], "min", "minimum", "closest", "near", "enyakın", "enyakin")
                    ? List.of("500", "750", "1000")
                    : List.of("5000", "7500", "10000"));
        }
        return List.of();
    }

    private String displayValue(CommandSender sender, Object value) {
        if (value instanceof Boolean bool) {
            return messages.get(sender, bool ? "value.enabled" : "value.disabled");
        }
        return String.valueOf(value);
    }

    private String settingName(CommandSender sender, String path) {
        String key = "settings." + path;
        String translated = messages.get(sender, key);
        if (!translated.equals(key)) {
            return translated;
        }
        if (path.startsWith("protection.hooks.")) {
            return path.substring("protection.hooks.".length()) + " " + messages.get(sender, "settings.protection-hook");
        }
        return path;
    }

    private String displayLanguage(CommandSender sender, String language) {
        return Language.codes().contains(language) ? messages.get(sender, "value.language-" + language) : messages.get(sender, "value.language-auto");
    }

    private boolean biomeChoice(CommandSender sender) {
        return sender instanceof Player && sender.hasPermission("dyrtp.use") && sender.hasPermission("dyrtp.biome")
                && plugin.getConfig().getBoolean("biome-selection.enabled", true);
    }

    private boolean presetChoice(CommandSender sender, String name) {
        return sender instanceof Player && sender.hasPermission("dyrtp.use") && sender.hasPermission("dyrtp." + name)
                && DistancePreset.enabled(plugin);
    }

    private boolean backChoice(CommandSender sender) {
        return sender instanceof Player && sender.hasPermission("dyrtp.use") && sender.hasPermission("dyrtp.back")
                && plugin.getConfig().getBoolean("back.enabled", false);
    }

    private boolean infoChoice(CommandSender sender) {
        return sender instanceof Player && sender.hasPermission("dyrtp.use") && plugin.getConfig().getBoolean("info.enabled", true);
    }

    private boolean statsChoice(CommandSender sender) {
        return sender instanceof Player && sender.hasPermission("dyrtp.stats") && plugin.getConfig().getBoolean("stats.enabled", false);
    }

    private static List<String> languageChoices(boolean turkish) {
        List<String> choices = new java.util.ArrayList<>();
        choices.add(turkish ? "oto" : "auto");
        choices.addAll(Language.codes());
        return choices;
    }

    private Player findOnlinePlayer(String input) {
        Player exact = Bukkit.getPlayerExact(input);
        if (exact != null) {
            return exact;
        }
        return null;
    }

    private static List<String> startsWith(String input, List<String> values) {
        String lower = normalize(input);
        List<String> result = new ArrayList<>();
        for (String value : values) {
            if (normalize(value).startsWith(lower)) {
                result.add(value);
            }
        }
        return result;
    }

    private static Object parse(String raw) {
        Boolean bool = parseBoolean(raw);
        if (bool != null) {
            return bool;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException ignored) {
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException ignored) {
        }
        return raw;
    }

    private static String[] adminArguments(String[] args) {
        String[] admin = new String[args.length + 1];
        admin[0] = "admin";
        System.arraycopy(args, 0, admin, 1, args.length);
        return admin;
    }

    private static String normalizeLanguage(String language) {
        if (matches(language, "oto", "otomatik", "automatic")) {
            return "auto";
        }
        return language;
    }

    private static Boolean parseBoolean(String raw) {
        String value = normalize(raw);
        if (matches(value, "true", "on", "açık", "acik", "aç", "ac", "enable", "enabled")) {
            return true;
        }
        if (matches(value, "false", "off", "kapalı", "kapali", "kapat", "disable", "disabled")) {
            return false;
        }
        return null;
    }

    private static String join(String[] args, int start) {
        StringBuilder builder = new StringBuilder();
        for (int i = start; i < args.length; i++) {
            if (builder.length() > 0) {
                builder.append(' ');
            }
            builder.append(args[i]);
        }
        return builder.toString();
    }

    private static String normalizePath(String path) {
        return path.replace('_', '-');
    }

    private static boolean matches(String value, String... options) {
        String normalized = normalize(value);
        for (String option : options) {
            if (normalized.equals(normalize(option))) {
                return true;
            }
        }
        return false;
    }

    private static String normalize(String value) {
        if (value == null) {
            return "";
        }
        int namespace = value.indexOf(':');
        String normalized = namespace >= 0 ? value.substring(namespace + 1) : value;
        return normalized.toLowerCase(Locale.ROOT);
    }
}
