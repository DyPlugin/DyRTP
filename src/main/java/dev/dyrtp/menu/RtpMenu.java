package dev.dyrtp.menu;

import dev.dyrtp.DyRTP;
import dev.dyrtp.lang.MessageService;
import dev.dyrtp.rtp.DistancePreset;
import dev.dyrtp.rtp.RtpCause;
import dev.dyrtp.rtp.RtpService;
import dev.dyrtp.rtp.WorldChoices;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * /rtp menu: a chest window with the choices a player has: plain RTP, near, far, the way back and other worlds.
 * It only shows what the matching commands would allow, and a click checks the permission and the switch again.
 * Off until menu.enabled is true. A window belongs to the player's own thread, so it is safe on Folia.
 */
public final class RtpMenu implements Listener {
    /** Worlds shown at most: the three lower rows of the window. */
    static final int MAX_WORLDS = 27;

    enum Kind { RANDOM, NEAR, FAR, BACK, WORLD }

    record Choice(Kind kind, String world) {
    }

    /** Marks the window as DyRTP's and remembers what each slot does. */
    static final class Holder implements InventoryHolder {
        final Map<Integer, Choice> choices = new HashMap<>();
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final DyRTP plugin;
    private final MessageService messages;
    private final RtpService rtp;
    /** Players with an open window. Asked first on every click, because reading a chest's holder copies the whole chest. */
    private final Map<UUID, Player> open = new ConcurrentHashMap<>();

    public RtpMenu(DyRTP plugin, MessageService messages, RtpService rtp) {
        this.plugin = plugin;
        this.messages = messages;
        this.rtp = rtp;
    }

    /** True when the menu is on and the sender may use RTP. */
    public static boolean available(DyRTP plugin, CommandSender sender) {
        return sender instanceof Player && sender.hasPermission("dyrtp.use") && plugin.getConfig().getBoolean("menu.enabled", false);
    }

    /** True when a plain /rtp opens the menu instead of teleporting. */
    public static boolean opensWithRtp(DyRTP plugin, CommandSender sender) {
        return available(plugin, sender) && plugin.getConfig().getBoolean("menu.open-with-rtp", false);
    }

    public void open(Player player) {
        Holder holder = new Holder();
        List<String> worlds = WorldChoices.available(plugin, player);
        int shown = Math.min(MAX_WORLDS, worlds.size());
        Inventory window = Bukkit.createInventory(holder, 9 + 9 * ((shown + 8) / 9), messages.get(player, "menu.title"));
        holder.inventory = window;
        put(holder, 0, new Choice(Kind.RANDOM, null), item(Material.ENDER_PEARL, messages.get(player, "menu.random"), details(player)));
        if (preset(player, DistancePreset.NEAR)) {
            put(holder, 2, new Choice(Kind.NEAR, null), item(Material.OAK_SAPLING, messages.get(player, "menu.near"), distance(player, DistancePreset.NEAR)));
        }
        if (preset(player, DistancePreset.FAR)) {
            put(holder, 4, new Choice(Kind.FAR, null), item(Material.COMPASS, messages.get(player, "menu.far"), distance(player, DistancePreset.FAR)));
        }
        if (back(player) && rtp.hasReturnPoint(player)) {
            put(holder, 8, new Choice(Kind.BACK, null), item(Material.RED_BED, messages.get(player, "menu.back"), List.of()));
        }
        for (int i = 0; i < shown; i++) {
            String world = worlds.get(i);
            put(holder, 9 + i, new Choice(Kind.WORLD, world), item(icon(Bukkit.getWorld(world)),
                    messages.get(player, "menu.world", Map.of("{world}", world)), List.of()));
        }
        player.openInventory(window);
        open.put(player.getUniqueId(), player); // After opening: that closes the window before it.
    }

    /** Closes every window when the plugin stops; without the listener its items could be taken out. */
    public void closeAll() {
        for (Player player : List.copyOf(open.values())) {
            try {
                player.closeInventory();
            } catch (RuntimeException otherThread) {
                // Folia only disables plugins while the server stops.
            }
        }
        open.clear();
    }

    private static void put(Holder holder, int slot, Choice choice, ItemStack item) {
        holder.choices.put(slot, choice);
        holder.inventory.setItem(slot, item);
    }

    private boolean preset(Player player, String name) {
        return DistancePreset.enabled(plugin) && player.hasPermission("dyrtp." + name);
    }

    private boolean back(Player player) {
        return plugin.getConfig().getBoolean("back.enabled", false) && player.hasPermission("dyrtp.back");
    }

    private List<String> distance(Player player, String name) {
        DistancePreset preset = DistancePreset.load(plugin, name);
        return preset == null ? List.of() : List.of(messages.get(player, "info.distance",
                Map.of("{min}", String.valueOf(preset.minRadius()), "{max}", String.valueOf(preset.maxRadius()))));
    }

    /** The lines of /rtp info under the plain RTP item. */
    private List<String> details(Player player) {
        List<String> lines = new ArrayList<>();
        World world = rtp.destinationWorld(player);
        if (world == null) lines.add(messages.get(player, "info.world-none"));
        else {
            lines.add(messages.get(player, "info.world", Map.of("{world}", world.getName())));
            int[] range = rtp.distanceRange(player);
            if (range != null) lines.add(messages.get(player, "info.distance",
                    Map.of("{min}", String.valueOf(range[0]), "{max}", String.valueOf(range[1]))));
        }
        double price = world == null ? 0 : rtp.price(player);
        if (price > 0 && plugin.getEconomy() != null) lines.add(messages.get(player, "info.price", Map.of("{cost}", plugin.getEconomy().format(price))));
        long cooldown = rtp.cooldownRemaining(player);
        lines.add(cooldown > 0 ? messages.get(player, "info.cooldown", Map.of("{time}", rtp.formatCooldown(player, cooldown)))
                : messages.get(player, "info.ready"));
        return lines;
    }

    private static Material icon(World world) {
        if (world == null || world.getEnvironment() == null) return Material.GRASS_BLOCK;
        return switch (world.getEnvironment()) {
            case NETHER -> Material.NETHERRACK;
            case THE_END -> Material.END_STONE;
            default -> Material.GRASS_BLOCK;
        };
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            if (!lore.isEmpty()) meta.setLore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (!open.containsKey(event.getWhoClicked().getUniqueId())
                || !(event.getInventory().getHolder() instanceof Holder holder)) return;
        event.setCancelled(true); // Nothing can be taken out of or put into the window.
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Choice choice = holder.choices.get(event.getRawSlot());
        if (choice == null) return;
        // An inventory may not be closed inside its own click event.
        plugin.scheduler().run(player, () -> {
            if (!player.isOnline()) return;
            player.closeInventory();
            run(player, choice);
        });
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (open.containsKey(event.getWhoClicked().getUniqueId()) && event.getInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        open.remove(event.getPlayer().getUniqueId());
    }

    /** The same checks as the matching command: a permission or switch may have changed while the window was open. */
    void run(Player player, Choice choice) {
        if (!available(plugin, player)) {
            messages.send(player, player.hasPermission("dyrtp.use") ? "menu.disabled" : "general.no-permission");
            return;
        }
        switch (choice.kind()) {
            case RANDOM -> rtp.request(player, RtpCause.COMMAND);
            case NEAR, FAR -> {
                String name = choice.kind() == Kind.NEAR ? DistancePreset.NEAR : DistancePreset.FAR;
                DistancePreset preset = preset(player, name) ? DistancePreset.load(plugin, name) : null;
                if (preset == null) messages.send(player, "rtp.preset-disabled");
                else rtp.request(player, RtpCause.COMMAND, preset);
            }
            case BACK -> player.performCommand("dyrtp:dyrtp back");
            case WORLD -> {
                World world = WorldChoices.match(plugin, player, choice.world());
                if (world == null) messages.send(player, "rtp.world-disabled");
                else rtp.request(player, RtpCause.COMMAND, null, world);
            }
        }
    }
}
