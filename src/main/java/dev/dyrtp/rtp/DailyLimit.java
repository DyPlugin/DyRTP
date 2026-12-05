package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import dev.dyrtp.rank.RankRules;
import dev.dyrtp.storage.PlayerDataStore;
import org.bukkit.entity.Player;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * A daily number of random teleports per player: daily-limit.uses, or dyrtp.limit.<uses> where the highest wins.
 * Successful /rtp, sign and portal teleports count; forced, first-join and death RTP never do. Uses reset at the
 * server's local midnight and are kept in players.yml. Off until daily-limit.enabled is true; dyrtp.bypass.limit skips it.
 */
public final class DailyLimit {
    private final DyRTP plugin;
    private final RankRules ranks;
    private final Clock clock;

    public DailyLimit(DyRTP plugin, RankRules ranks) {
        this(plugin, ranks, Clock.systemDefaultZone());
    }

    DailyLimit(DyRTP plugin, RankRules ranks, Clock clock) {
        this.plugin = plugin;
        this.ranks = ranks;
        this.clock = clock;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("daily-limit.enabled", false);
    }

    /** Whether a request with this cause is limited and counted. */
    public static boolean counts(RtpCause cause) {
        return cause == RtpCause.COMMAND || cause == RtpCause.PORTAL;
    }

    /** True when the limit applies to this player at all. */
    public boolean applies(Player player) {
        return enabled() && store() != null && !player.hasPermission("dyrtp.bypass.limit");
    }

    public int limit(Player player) {
        int base = Math.max(1, plugin.getConfig().getInt("daily-limit.uses", 10));
        return Math.max(0, ranks.dailyLimit(player, base));
    }

    public int used(Player player) {
        PlayerDataStore store = store();
        return store == null ? 0 : store.dailyUses(player.getUniqueId(), today());
    }

    /** Uses left today; Integer.MAX_VALUE when the limit does not apply. */
    public int remaining(Player player) {
        if (!applies(player)) return Integer.MAX_VALUE;
        return Math.max(0, limit(player) - used(player));
    }

    public void count(Player player) {
        PlayerDataStore store = store();
        if (store != null && applies(player)) store.addDailyUse(player.getUniqueId(), today());
    }

    /** Seconds until the uses reset at local midnight, at least 1. */
    public long secondsUntilReset() {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime midnight = now.toLocalDate().plusDays(1).atStartOfDay();
        return Math.max(1L, Duration.between(now, midnight).getSeconds());
    }

    String today() {
        return LocalDate.now(clock).toString();
    }

    private PlayerDataStore store() {
        return plugin.getPlayerDataStore();
    }
}
