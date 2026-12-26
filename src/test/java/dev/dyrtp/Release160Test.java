package dev.dyrtp;

import dev.dyrtp.command.DyRtpCommand;
import dev.dyrtp.cooldown.CooldownService;
import dev.dyrtp.lang.Language;
import dev.dyrtp.lang.MessageService;
import dev.dyrtp.listener.PlayerEventListener;
import dev.dyrtp.menu.RtpMenu;
import dev.dyrtp.rank.RankRules;
import dev.dyrtp.rtp.ArrivalEffects;
import dev.dyrtp.rtp.GroupService;
import dev.dyrtp.rtp.LocationFinder;
import dev.dyrtp.rtp.RtpCause;
import dev.dyrtp.rtp.RtpService;
import dev.dyrtp.rtp.SearchTiming;
import dev.dyrtp.storage.PlayerDataStore;
import dev.dyrtp.util.Sounds;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class Release160Test {
    @TempDir Path temp;

    // ---- Ready spots ----

    @Test void readySpotsAreSearchedAfterThePlayersOwnSearch() {
        try (Release150Test.Service f = new Release150Test.Service()) {
            f.config.set("rtp.queue.size", 1);
            f.teleportSucceeds();
            LocationFinder finder = f.finder.constructed().get(0);
            CompletableFuture<LocationFinder.SearchResult> search = new CompletableFuture<>();
            var ready = f.result;
            f.result = search;
            f.service.request(f.player, RtpCause.COMMAND);
            verify(finder, never()).findInBackground(any());
            verify(f.scheduler, never()).runTask(any(), any(Runnable.class));
            f.result = ready;
            search.complete(ready.join());
            ArgumentCaptor<Runnable> next = ArgumentCaptor.forClass(Runnable.class);
            verify(f.scheduler).runTask(eq(f.plugin), next.capture());
            verify(f.player).teleport(any(Location.class));
            next.getValue().run();
            verify(finder).findInBackground(f.world);
        }
    }

    @Test void aReloadDoesNotStartTwoReadySpotSearchesForOneWorld() {
        try (Release150Test.Service f = new Release150Test.Service()) {
            f.config.set("rtp.queue.size", 3);
            LocationFinder finder = f.finder.constructed().get(0);
            CompletableFuture<LocationFinder.SearchResult> before = new CompletableFuture<>(), after = new CompletableFuture<>();
            f.result = before;
            f.service.queue().refill(f.world);
            f.service.queue().clear();
            f.result = after;
            f.service.queue().refill(f.world);
            before.cancel(false);
            f.service.queue().refill(f.world);
            verify(finder, times(2)).findInBackground(f.world);
        }
    }

    @Test void anUnloadedWorldLosesItsReadySpotsAndReturnPoints() {
        try (Release150Test.Service f = new Release150Test.Service()) {
            f.config.set("rtp.queue.size", 1);
            f.config.set("back.enabled", true);
            f.service.queue().refill(f.world);
            assertEquals(1, f.service.queue().ready(f.world));
            f.config.set("rtp.queue.size", 0);
            f.teleportSucceeds();
            f.service.request(f.player, RtpCause.COMMAND);
            assertTrue(f.service.hasReturnPoint(f.player));
            new PlayerEventListener(f.plugin, f.service).onWorldUnload(new WorldUnloadEvent(f.world));
            assertEquals(0, f.service.queue().ready(f.world));
            assertFalse(f.service.hasReturnPoint(f.player));
            assertEquals(RtpService.BackResult.NONE, f.service.back(f.player));
            verify(f.finder.constructed().get(0)).forget(f.world);
        }
    }

    @Test void aReadySpotThatTurnsUnsafeDuringTheWarmupCostsOnlyOneWarmup() {
        try (Release150Test.Service f = new Release150Test.Service()) {
            f.config.set("rtp.queue.size", 1);
            f.config.set("warmup.enabled", true);
            f.config.set("warmup.seconds", 3);
            f.teleportSucceeds();
            LocationFinder finder = f.finder.constructed().get(0);
            when(finder.ready(any())).thenAnswer(call -> CompletableFuture.completedFuture(new LocationFinder.SearchResult(call.getArgument(0), 0)));
            f.service.queue().refill(f.world);
            ArgumentCaptor<Runnable> warmup = ArgumentCaptor.forClass(Runnable.class);
            when(f.scheduler.runTaskLater(eq(f.plugin), warmup.capture(), eq(60L))).thenReturn(mock(BukkitTask.class));
            f.service.request(f.player, RtpCause.COMMAND);
            when(finder.isSafeNow(any(), any())).thenReturn(false, true);
            warmup.getValue().run();
            verify(f.player).teleport(any(Location.class));
            verify(f.scheduler, times(1)).runTaskLater(eq(f.plugin), any(Runnable.class), eq(60L));
        }
    }

    // ---- Cooldowns that survive a restart ----

    @Test void cooldownsSurviveARestartOnlyWithTheSwitch() throws Exception {
        for (boolean persist : new boolean[]{true, false}) for (boolean perWorld : new boolean[]{true, false}) {
            Path folder = Files.createDirectories(temp.resolve(persist + "-" + perWorld));
            DyRTP plugin = TestPlugins.plugin();
            YamlConfiguration config = new YamlConfiguration();
            config.set("cooldown.enabled", true);
            config.set("cooldown.seconds", 300);
            config.set("cooldown.persist", persist);
            config.set("cooldown.per-world", perWorld);
            when(plugin.getConfig()).thenReturn(config);
            when(plugin.getDataFolder()).thenReturn(folder.toFile());
            when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
            PlayerDataStore store = new PlayerDataStore(plugin);
            when(plugin.getPlayerDataStore()).thenReturn(store);
            Player player = mock(Player.class);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            World world = mock(World.class), other = mock(World.class);
            when(world.getName()).thenReturn("resource.world");
            when(other.getName()).thenReturn("resource");
            new CooldownService(plugin).start(player, world);
            store.save();
            PlayerDataStore reopened = new PlayerDataStore(plugin);
            when(plugin.getPlayerDataStore()).thenReturn(reopened);
            CooldownService restarted = new CooldownService(plugin);
            long left = restarted.remainingSeconds(player, world);
            assertTrue(persist ? left > 290 && left <= 300 : left == 0, persist + " " + left);
            assertEquals(persist && !perWorld ? left : 0L, restarted.remainingSeconds(player, other), 1L);
        }
    }

    // ---- Warmup per rank and per world ----

    @Test void warmupFollowsTheWorldAndTheLowestPermission() {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(config);
        config.set("warmup.seconds", 5);
        config.set("rtp.worlds.world_nether.warmup", 12);
        World world = mock(World.class), nether = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(nether.getName()).thenReturn("world_nether");
        Player player = mock(Player.class);
        RankRules ranks = new RankRules(plugin);
        assertEquals(5, ranks.warmupSeconds(player, world));
        assertEquals(12, ranks.warmupSeconds(player, nether));
        PermissionAttachmentInfo three = permission("dyrtp.warmup.3"), zero = permission("dyrtp.warmup.0");
        when(player.getEffectivePermissions()).thenReturn(Set.of(three));
        assertEquals(3, ranks.warmupSeconds(player, nether));
        when(player.getEffectivePermissions()).thenReturn(Set.of(three, zero));
        assertEquals(0, ranks.warmupSeconds(player, world));
        config.set("warmup.permission-overrides", false);
        assertEquals(5, ranks.warmupSeconds(player, world));
    }

    @Test void aWarmupPermissionOfZeroTeleportsAtOnce() {
        try (Release150Test.Service f = new Release150Test.Service()) {
            f.config.set("warmup.enabled", true);
            f.config.set("warmup.seconds", 3);
            PermissionAttachmentInfo zero = permission("dyrtp.warmup.0");
            when(f.player.getEffectivePermissions()).thenReturn(Set.of(zero));
            f.teleportSucceeds();
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.player).teleport(any(Location.class));
            verify(f.messages, never()).send(eq(f.player), eq("rtp.warmup"), anyMap());
        }
    }

    // ---- Menu ----

    @Test void menuShowsOnlyAllowedChoicesAndAClickRunsThem() {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(config);
        MessageService messages = mock(MessageService.class);
        when(messages.get(any(), anyString())).thenReturn("text");
        when(messages.get(any(), anyString(), anyMap())).thenReturn("text");
        RtpService rtp = mock(RtpService.class);
        Player player = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        Set<String> granted = Set.of("dyrtp.use", "dyrtp.near", "dyrtp.world.*");
        when(player.hasPermission(anyString())).thenAnswer(call -> granted.contains(call.<String>getArgument(0)));
        org.bukkit.Server server = mock(org.bukkit.Server.class);
        var scheduler = mock(org.bukkit.scheduler.BukkitScheduler.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        when(scheduler.runTaskLater(any(), any(Runnable.class), anyLong())).thenAnswer(call -> {
            call.<Runnable>getArgument(1).run();
            return null;
        });
        World nether = mock(World.class);
        when(nether.getName()).thenReturn("world_nether");
        when(nether.getEnvironment()).thenReturn(World.Environment.NETHER);
        RtpMenu menu = new RtpMenu(plugin, messages, rtp);
        DyRtpCommand command = new DyRtpCommand(plugin, messages, null, rtp, null);
        command.setMenu(menu);
        Inventory window = mock(Inventory.class);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedConstruction<ItemStack> items = mockConstruction(ItemStack.class)) {
            ArgumentCaptor<InventoryHolder> holder = ArgumentCaptor.forClass(InventoryHolder.class);
            bukkit.when(() -> Bukkit.createInventory(holder.capture(), anyInt(), anyString())).thenReturn(window);
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of(nether));
            bukkit.when(() -> Bukkit.getWorld("world_nether")).thenReturn(nether);
            command.onCommand(player, command("dyrtp"), "rtp", new String[]{"menu"});
            verify(messages).send(player, "menu.disabled");
            verify(player, never()).openInventory(any(Inventory.class));
            config.set("menu.enabled", true);
            config.set("distance-presets.enabled", true);
            config.set("world-selection.enabled", true);
            command.onCommand(player, command("dyrtp"), "rtp", new String[]{"menü"});
            verify(player).openInventory(window);
            bukkit.verify(() -> Bukkit.createInventory(any(), eq(18), anyString()));
            verify(window).setItem(eq(0), any());
            verify(window).setItem(eq(2), any());
            verify(window, never()).setItem(eq(4), any()); // No dyrtp.far.
            verify(window).setItem(eq(9), any());
            when(window.getHolder()).thenReturn(holder.getValue());
            click(menu, window, player, 0);
            verify(rtp).request(player, RtpCause.COMMAND);
            click(menu, window, player, 2);
            verify(rtp).request(eq(player), eq(RtpCause.COMMAND), any(dev.dyrtp.rtp.DistancePreset.class));
            click(menu, window, player, 9);
            verify(rtp).request(player, RtpCause.COMMAND, null, nether);
            clearInvocations(rtp);
            click(menu, window, player, 30); // The player's own inventory: nothing moves, nothing runs.
            config.set("world-selection.enabled", false);
            click(menu, window, player, 9);
            verify(messages).send(player, "rtp.world-disabled");
            verifyNoInteractions(rtp);
            clearInvocations(player);
            menu.closeAll();
            verify(player).closeInventory();
            // After the window is closed, clicks in other chests cost one map lookup.
            clearInvocations(window);
            InventoryClickEvent later = mock(InventoryClickEvent.class);
            when(later.getWhoClicked()).thenReturn(player);
            when(later.getInventory()).thenReturn(window);
            menu.onClick(later);
            verify(window, never()).getHolder();
            verify(later, never()).setCancelled(anyBoolean());
        }
    }

    @Test void aPlainRtpOpensTheMenuOnlyWithTheSwitch() {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(config);
        RtpService rtp = mock(RtpService.class);
        RtpMenu menu = mock(RtpMenu.class);
        Player player = mock(Player.class);
        when(player.hasPermission("dyrtp.use")).thenReturn(true);
        DyRtpCommand command = new DyRtpCommand(plugin, mock(MessageService.class), null, rtp, null);
        command.setMenu(menu);
        config.set("menu.enabled", true);
        command.onCommand(player, command("dyrtp"), "rtp", new String[0]);
        verify(rtp).request(player, RtpCause.COMMAND);
        config.set("menu.open-with-rtp", true);
        command.onCommand(player, command("dyrtp"), "rtp", new String[0]);
        verify(menu).open(player);
        command.onCommand(player, command("dyrtp"), "rtp", new String[]{"rtp"});
        verify(rtp, times(2)).request(player, RtpCause.COMMAND);
    }

    private static void click(RtpMenu menu, Inventory window, Player player, int slot) {
        InventoryClickEvent event = mock(InventoryClickEvent.class);
        when(event.getInventory()).thenReturn(window);
        when(event.getWhoClicked()).thenReturn(player);
        when(event.getRawSlot()).thenReturn(slot);
        menu.onClick(event);
        verify(event).setCancelled(true);
    }

    // ---- Arrival, sounds and the test command ----

    @Test void arrivalClearsFireFreezingAndFallOnlyWithTheSwitch() {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(config);
        config.set("arrival-effects.enabled", true);
        config.set("arrival-effects.potions", List.of());
        config.set("arrival-effects.particles.count", 0);
        Player player = mock(Player.class);
        ArrivalEffects.apply(plugin, player);
        verifyNoInteractions(player);
        config.set("arrival-effects.clear-hazards", true);
        ArrivalEffects.apply(plugin, player);
        verify(player).setFireTicks(0);
        verify(player).setFreezeTicks(0);
        verify(player).setFallDistance(0F);
    }

    @Test void soundsAcceptConstantsAndMinecraftIds() {
        Player player = mock(Player.class);
        Sounds.play(player, "block_note_block_pling", 1F, 2F);
        verify(player).playSound(nullable(Location.class), eq(Sound.BLOCK_NOTE_BLOCK_PLING), eq(1F), eq(2F));
        Sounds.play(player, "minecraft:Block.Note_Block.Pling", 1F, 1F);
        verify(player).playSound(nullable(Location.class), eq("minecraft:block.note_block.pling"), eq(1F), eq(1F));
        clearInvocations(player);
        Sounds.play(player, "NO_SUCH_SOUND", 1F, 1F);
        Sounds.play(player, "", 1F, 1F);
        verify(player, never()).playSound(nullable(Location.class), any(Sound.class), anyFloat(), anyFloat());
    }

    @Test void adminTestReportsChunkLoadsAndTimes() {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        MessageService messages = mock(MessageService.class);
        RtpService rtp = mock(RtpService.class);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(rtp.testSearch(world)).thenReturn(CompletableFuture.completedFuture(
                new LocationFinder.SearchResult(new Location(world, 1, 64, 1), 4, false, new SearchTiming(3, 120, 2, 130))));
        var admin = mock(org.bukkit.command.CommandSender.class);
        when(admin.hasPermission("dyrtp.admin")).thenReturn(true);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(world);
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            new DyRtpCommand(plugin, messages, null, rtp, null).onCommand(admin, command("dyra"), "dyra", new String[]{"test", "world"});
        }
        verify(messages).send(admin, "admin.test-timing", Map.of("{loads}", "3", "{wait}", "120", "{check}", "2"));
    }

    // ---- Bugs ----

    @Test void theApiReportsASearchAndAWarmupAsRunning() {
        try (Release150Test.Service f = new Release150Test.Service()) {
            f.result = new CompletableFuture<>();
            assertFalse(f.service.isRunning(f.player));
            f.service.request(f.player, RtpCause.COMMAND);
            assertTrue(f.service.isRunning(f.player));
            assertFalse(f.service.isTeleporting(f.player));
            f.service.cancelSilently(f.player);
            assertFalse(f.service.isRunning(f.player));
        }
    }

    @Test void joiningAFullGroupKeepsTheOldGroupAndOldInvitationsLapseWithTheirLeader() {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        config.set("group.max-size", 2);
        when(plugin.getConfig()).thenReturn(config);
        GroupService groups = new GroupService(plugin);
        Player lead = named("Lead"), other = named("Other"), a = named("A"), b = named("B");
        groups.invite(other, a, "o");
        assertNotNull(groups.accept(a, "o"));
        groups.invite(lead, a, "l1");
        groups.invite(lead, b, "l2");
        assertNotNull(groups.accept(b, "l2"));
        assertNull(groups.accept(a, "l1"), "the group filled up meanwhile");
        assertEquals(other.getUniqueId(), groups.leaderOf(a.getUniqueId()), "the player stays in their group");
        Player gone = named("Gone"), c = named("C");
        groups.invite(gone, c, "g");
        groups.leave(gone.getUniqueId()); // Also called when a player quits.
        assertNull(groups.accept(c, "g"));
        assertNull(groups.leaderOf(c.getUniqueId()));
    }

    @Test void aPortalCornerInAnUnloadedWorldIsRefusedWithAMessage() {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getPortals()).thenReturn(mock(dev.dyrtp.portal.PortalStore.class));
        MessageService messages = mock(MessageService.class);
        Player admin = named("Admin");
        when(admin.hasPermission("dyrtp.admin")).thenReturn(true);
        Location corner = mock(Location.class);
        org.bukkit.block.Block block = mock(org.bukkit.block.Block.class);
        when(admin.getLocation()).thenReturn(corner);
        when(corner.getBlock()).thenReturn(block);
        when(block.getLocation()).thenReturn(corner);
        when(corner.getWorld()).thenThrow(new IllegalArgumentException("World unloaded"));
        DyRtpCommand command = new DyRtpCommand(plugin, messages, null, mock(RtpService.class), null);
        for (String[] args : List.of(new String[]{"portal", "pos1"}, new String[]{"portal", "pos2"}, new String[]{"portal", "create", "exit"})) {
            command.onCommand(admin, command("dyra"), "dyra", args);
        }
        verify(messages).send(admin, "portals.same-world");
    }

    @Test void statusNamesTheServerSoftware() {
        for (var name : Map.of("Paper", "Paper", "Purpur", "Purpur", "CraftBukkit", "Spigot").entrySet()) {
            DyRTP plugin = TestPlugins.plugin();
            when(plugin.getConfig()).thenReturn(new YamlConfiguration());
            MessageService messages = mock(MessageService.class);
            RtpService rtp = mock(RtpService.class);
            when(rtp.queue()).thenReturn(mock(dev.dyrtp.rtp.LocationQueue.class));
            var admin = mock(org.bukkit.command.CommandSender.class);
            when(admin.hasPermission("dyrtp.admin")).thenReturn(true);
            try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
                bukkit.when(Bukkit::getName).thenReturn(name.getKey());
                new DyRtpCommand(plugin, messages, null, rtp, null).onCommand(admin, command("dyra"), "dyra", new String[]{"status"});
            }
            verify(messages).send(admin, "status.version", Map.of("{version}", "?", "{platform}", name.getValue()));
        }
    }

    @Test void turkishGroupWordsUseTurkishLettersAndAsciiInputStillWorks() throws Exception {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        MessageService messages = mock(MessageService.class);
        when(messages.language(any())).thenReturn(Language.TR);
        RtpService rtp = mock(RtpService.class);
        GroupService groups = mock(GroupService.class);
        when(rtp.groups()).thenReturn(groups);
        when(groups.enabled()).thenReturn(true);
        Player player = mock(Player.class);
        when(player.hasPermission(anyString())).thenReturn(true);
        DyRtpCommand command = new DyRtpCommand(plugin, messages, null, rtp, null);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            assertEquals(List.of("katıl", "reddet", "ayrıl"), command.onTabComplete(player, command("dyrtp"), "rtp", new String[]{"grup", ""}));
            command.onCommand(player, command("dyrtp"), "rtp", new String[]{"grup", "katil"});
            command.onCommand(player, command("dyrtp"), "rtp", new String[]{"grup", "katıl"});
        }
        verify(groups, times(2)).accept(player, null);
        // An untouched message file gets the corrected word; an edited line stays.
        DyRTP real = mock(DyRTP.class, CALLS_REAL_METHODS);
        var method = DyRTP.class.getDeclaredMethod("copyMissing", ConfigurationSection.class, ConfigurationSection.class);
        method.setAccessible(true);
        YamlConfiguration defaults = messages(Language.TR), existing = new YamlConfiguration(), edited = new YamlConfiguration();
        String stock = defaults.getString("group.invite-plain");
        assertTrue(stock.contains("/dyrtp grup katıl&7"));
        existing.set("group.invite-plain", stock.replace("katıl", "katil"));
        edited.set("group.invite-plain", "&bKatılmak için /dyrtp grup katil");
        method.invoke(real, defaults, existing);
        method.invoke(real, defaults, edited);
        assertEquals(stock, existing.getString("group.invite-plain"));
        assertEquals("&bKatılmak için /dyrtp grup katil", edited.getString("group.invite-plain"));
    }

    // ---- Messages, settings and commands ----

    @Test void everyNewMessageExistsInEveryLanguage() throws Exception {
        for (Language language : Language.values()) {
            YamlConfiguration messages = messages(language);
            for (String key : List.of("general.help-menu", "admin.test-timing", "menu.disabled", "menu.title", "menu.random",
                    "menu.near", "menu.far", "menu.back", "menu.world")) {
                assertTrue(messages.isString(key), language.code() + " " + key);
            }
            for (String placeholder : List.of("{loads}", "{wait}", "{check}")) {
                assertTrue(messages.getString("admin.test-timing").contains(placeholder), language.code());
            }
            assertTrue(messages.getString("menu.world").contains("{world}"), language.code());
        }
        assertTrue(messages(Language.TR).getString("general.help-menu").contains("/dyrtp menü"));
    }

    @Test void newSettingsAreValidatedAndKeepTheirQuietDefaults() throws Exception {
        for (Map.Entry<String, ?> bad : List.<Map.Entry<String, ?>>of(
                Map.entry("rtp.search.nether-columns-per-chunk", 17),
                Map.entry("rtp.search.slow-log-ms", -1),
                Map.entry("rtp.safety.avoid-recent-radius", 10001),
                Map.entry("rtp.safety.avoid-recent-count", 0),
                Map.entry("rtp.safety.built-in-hazards", "yes"),
                Map.entry("rtp.worlds.world.warmup", -1),
                Map.entry("rtp.worlds.world.warmup", "slow"),
                Map.entry("warmup.permission-overrides", 1),
                Map.entry("cooldown.persist", "true"),
                Map.entry("arrival-effects.clear-hazards", "on"),
                Map.entry("menu.enabled", "on"),
                Map.entry("menu.open-with-rtp", 1))) {
            YamlConfiguration config = new YamlConfiguration();
            config.set(bad.getKey(), bad.getValue());
            assertThrows(IllegalArgumentException.class, () -> ConfigValidator.validate(config), bad.getKey());
        }
        YamlConfiguration config = new YamlConfiguration();
        config.load("src/main/resources/config.yml");
        assertDoesNotThrow(() -> ConfigValidator.validate(config));
        for (String off : List.of("menu.enabled", "menu.open-with-rtp", "cooldown.persist", "arrival-effects.clear-hazards")) {
            assertTrue(config.isBoolean(off) && !config.getBoolean(off), off);
        }
        assertEquals(0, config.getInt("rtp.safety.avoid-recent-radius", -1));
        assertEquals(0, config.getInt("rtp.search.slow-log-ms", -1));
        assertEquals(8, config.getInt("rtp.search.nether-columns-per-chunk"));
        assertTrue(config.getBoolean("rtp.safety.built-in-hazards"));
    }

    /** Spigot 26.4 is reported to stop at startup when a plugin command replaces a vanilla one. */
    @Test void noCommandOrAliasIsAVanillaCommand() throws Exception {
        Set<String> vanilla = Set.of("advancement", "attribute", "ban", "ban-ip", "banlist", "bossbar", "clear", "clone", "damage", "data",
                "datapack", "debug", "defaultgamemode", "deop", "dialog", "difficulty", "effect", "enchant", "execute", "experience", "fetchprofile",
                "fill", "fillbiome", "forceload", "function", "gamemode", "gamerule", "give", "help", "item", "jfr", "kick", "kill", "list",
                "locate", "loot", "me", "msg", "op", "pardon", "pardon-ip", "particle", "perf", "place", "playsound", "publish", "random",
                "recipe", "reload", "return", "ride", "rotate", "save-all", "save-off", "save-on", "say", "schedule", "scoreboard", "seed",
                "setblock", "setidletimeout", "setworldspawn", "spawnpoint", "spectate", "spreadplayers", "stop", "stopsound", "stopwatch",
                "summon", "tag", "team", "teammsg", "teleport", "tell", "tellraw", "test", "tick", "time", "title", "tm", "tp", "transfer",
                "trigger", "version", "w", "waypoint", "weather", "whitelist", "worldborder", "xp");
        YamlConfiguration descriptor = new YamlConfiguration();
        descriptor.load("src/main/resources/plugin.yml");
        List<String> names = new ArrayList<>();
        ConfigurationSection commands = descriptor.getConfigurationSection("commands");
        for (String name : commands.getKeys(false)) {
            names.add(name);
            names.addAll(commands.getStringList(name + ".aliases"));
        }
        assertTrue(names.size() >= 15, names.toString());
        for (String name : names) assertFalse(vanilla.contains(name.toLowerCase(Locale.ROOT)), name);
    }

    // ---- Helpers ----

    private YamlConfiguration messages(Language language) throws Exception {
        YamlConfiguration messages = new YamlConfiguration();
        try (var input = getClass().getClassLoader().getResourceAsStream(language.fileName())) {
            messages.load(new InputStreamReader(input, StandardCharsets.UTF_8));
        }
        return messages;
    }

    private static PermissionAttachmentInfo permission(String node) {
        PermissionAttachmentInfo info = mock(PermissionAttachmentInfo.class);
        when(info.getValue()).thenReturn(true);
        when(info.getPermission()).thenReturn(node);
        return info;
    }

    private static Player named(String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn(name);
        return player;
    }

    private static Command command(String name) {
        Command command = mock(Command.class);
        when(command.getName()).thenReturn(name);
        return command;
    }
}
