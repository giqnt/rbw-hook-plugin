package dev.giqnt.rbw.hook.voting;

import com.google.gson.JsonObject;
import dev.giqnt.rbw.hook.HookPlugin;
import dev.giqnt.rbw.hook.websocket.MessageType;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Shows the api's map votes to the players of this server and passes their votes on. The api runs the vote; the window
 * is only ever drawn from its latest state. Main thread only.
 */
public class MapVoteManager implements Listener {
    private static final int WINDOW_SIZE = 27;
    private static final int WINDOW_CENTER = 13;
    private static final String WINDOW_TITLE = "Vote for a map";
    private static final int VOTERS_PER_LINE = 2;
    private static final long REFRESH_TICKS = 10;
    /** The api closes a vote about a second late. Past this the close got lost, e.g. with the connection. */
    private static final Duration CLOSE_GRACE = Duration.ofSeconds(3);
    /** After a join, world change or respawn other plugins still swap the inventory (BedWars1058 for 15 ticks). */
    private static final Duration SETTLE_TIME = Duration.ofSeconds(1);
    private static final long CAST_INTERVAL_TICKS = 5;

    private final HookPlugin plugin;
    private final VoteItems items = new VoteItems();
    private final Map<String, Vote> votes = new LinkedHashMap<>();
    private final Map<UUID, Window> windows = new HashMap<>();
    private final Map<UUID, Long> settledAtNanos = new HashMap<>();

    public MapVoteManager(final HookPlugin plugin) {
        this.plugin = plugin;
    }

    public void init() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (OffhandListener.isSupported()) {
            Bukkit.getPluginManager().registerEvents(new OffhandListener(), plugin);
        }
        Bukkit.getScheduler().runTaskTimer(plugin, this::refreshAll, REFRESH_TICKS, REFRESH_TICKS);
    }

    public void close() {
        votes.clear();
        Bukkit.getOnlinePlayers().forEach(this::withdraw);
    }

    public void update(final MapVoteState state) {
        if (!state.closed()) {
            if (state.remainingMs() == 0 && !votes.containsKey(state.id())) return;
            final Vote vote = votes.computeIfAbsent(state.id(), id -> new Vote());
            vote.state = state;
            vote.deadlineNanos = System.nanoTime() + Duration.ofMillis(state.remainingMs()).toNanos();
            onlinePlayers(vote).forEach(this::refresh);
            return;
        }
        final Vote vote = votes.get(state.id());
        if (vote == null) return;
        end(vote);
        final String message = state.winner() == null
                ? ChatColor.RED + "The map vote was canceled."
                : ChatColor.GREEN + "Map vote over: " + ChatColor.YELLOW + state.winner() + ChatColor.GREEN + " won.";
        onlinePlayers(vote).forEach(player -> player.sendMessage(message));
    }

    /** For a new connection. The api only sends the votes that are still open, so the others run out. */
    public void expectSync() {
        final long now = System.nanoTime();
        votes.values().forEach(vote -> vote.deadlineNanos = Math.min(vote.deadlineNanos, now));
    }

    /**
     * For a game that is about to start, whether or not the close of its vote arrived: an adapter may store the
     * inventories when it moves the players into the arena, and would give the vote item back after the game.
     */
    public void endVotesOf(final Collection<Player> players) {
        for (final Player player : players) {
            for (Vote vote = voteOf(player); vote != null; vote = voteOf(player)) end(vote);
            withdraw(player);
        }
    }

    private void end(final Vote vote) {
        votes.values().remove(vote);
        onlinePlayers(vote).forEach(player -> {
            withdraw(player);
            refresh(player);
        });
    }

    private static List<Player> onlinePlayers(final Vote vote) {
        return Bukkit.getOnlinePlayers().stream()
                .<Player>map(player -> player)
                .filter(player -> vote.state.votes().containsKey(player.getUniqueId()))
                .toList();
    }

    private @Nullable Vote voteOf(final Player player) {
        for (final Vote vote : votes.values()) {
            if (vote.state.votes().containsKey(player.getUniqueId())) return vote;
        }
        return null;
    }

    private void refreshAll() {
        final long now = System.nanoTime();
        List.copyOf(votes.values()).forEach(vote -> {
            if (now - vote.deadlineNanos > CLOSE_GRACE.toNanos()) end(vote);
        });
        for (final Player player : Bukkit.getOnlinePlayers()) {
            if (voteOf(player) != null || items.isOwed(player)) refresh(player);
        }
    }

    private void refresh(final Player player) {
        final Vote vote = voteOf(player);
        // Not while they play another game: the window would get them killed, and arenas swap inventories.
        if (vote == null || player.isDead() || !isSettled(player) || !plugin.getGameManager().isReady(player)) {
            withdraw(player);
            return;
        }
        items.ensure(player);
        final Window window = windows.get(player.getUniqueId());
        if (window != null) draw(window, player);
        // Opening a window drops the item on the cursor.
        if (vote.invited.contains(player.getUniqueId()) || !VoteItems.isEmpty(player.getItemOnCursor())) return;
        vote.invited.add(player.getUniqueId());
        if (vote.choiceOf(player) != null) return;
        player.sendMessage(ChatColor.YELLOW + "Vote for a map! " + ChatColor.GRAY + "Voting ends in "
                + vote.remainingSeconds() + "s.");
        open(player, vote);
    }

    private boolean isSettled(final Player player) {
        final Long at = settledAtNanos.get(player.getUniqueId());
        return at == null || System.nanoTime() - at >= 0;
    }

    private void withdraw(final Player player) {
        final Window window = windows.remove(player.getUniqueId());
        if (isViewing(player, window)) player.closeInventory();
        items.takeBack(player);
    }

    private static boolean isViewing(final Player player, final @Nullable Window window) {
        return window != null && window.inventory.getViewers().contains(player);
    }

    private void unsettle(final Player player) {
        settledAtNanos.put(player.getUniqueId(), System.nanoTime() + SETTLE_TIME.toNanos());
        withdraw(player);
    }

    private void open(final Player player, final Vote vote) {
        final Window window = new Window(vote);
        draw(window, player);
        windows.put(player.getUniqueId(), window);
        player.openInventory(window.inventory);
    }

    private static void draw(final Window window, final Player player) {
        final Vote vote = window.vote;
        final MapVoteState state = vote.state;
        final Integer choice = vote.choiceOf(player);
        for (int i = 0; i < state.maps().size(); i++) {
            final boolean chosen = choice != null && choice == i;
            final List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + "Votes: " + ChatColor.WHITE + state.counts().get(i));
            lore.addAll(voterLines(state.votersOf(i)));
            lore.add(ChatColor.GRAY + "Ends in: " + ChatColor.WHITE + vote.remainingSeconds() + "s");
            lore.add("");
            lore.add(chosen ? ChatColor.GREEN + "\u2714 Your vote" : ChatColor.YELLOW + "Click to vote");
            window.inventory.setItem(slotOf(i, state.maps().size()), VoteItems.create(
                    (chosen ? ChatColor.GREEN : ChatColor.YELLOW) + "" + ChatColor.BOLD + state.maps().get(i), lore));
        }
    }

    private static List<String> voterLines(final List<String> names) {
        final List<String> lines = new ArrayList<>();
        for (int i = 0; i < names.size(); i += VOTERS_PER_LINE) {
            final List<String> line = names.subList(i, Math.min(i + VOTERS_PER_LINE, names.size()));
            lines.add(ChatColor.DARK_GRAY + "- " + ChatColor.WHITE + String.join(ChatColor.GRAY + ", " + ChatColor.WHITE, line));
        }
        return lines;
    }

    private static int slotOf(final int map, final int mapCount) {
        return WINDOW_CENTER - (mapCount - 1) + 2 * map;
    }

    private void click(final Player player, final Vote vote, final int slot) {
        final int mapCount = vote.state.maps().size();
        for (int i = 0; i < mapCount; i++) {
            if (slotOf(i, mapCount) == slot) cast(player.getUniqueId(), vote, i);
        }
    }

    /** Sends at most one vote per interval, always ending with the last choice. */
    private void cast(final UUID player, final Vote vote, final int choice) {
        if (!votes.containsValue(vote) || vote.recentChoices.put(player, choice) != null) return;
        final JsonObject data = new JsonObject();
        data.addProperty("id", vote.state.id());
        data.addProperty("uuid", player.toString());
        data.addProperty("choice", choice);
        plugin.getWebSocketManager().send(MessageType.EVENT, "mapVote.cast", data);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            final int last = vote.recentChoices.remove(player);
            if (last != choice) cast(player, vote, last);
        }, CAST_INTERVAL_TICKS);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryClick(final InventoryClickEvent event) {
        final HumanEntity clicker = event.getWhoClicked();
        if (event.getInventory().getHolder() instanceof Window window) {
            event.setCancelled(true);
            if (clicker instanceof Player player) click(player, window.vote, event.getRawSlot());
            return;
        }
        final int hotbarSlot = event.getHotbarButton();
        if (VoteItems.isVoteItem(event.getCurrentItem()) || VoteItems.isVoteItem(event.getCursor())
                || (hotbarSlot >= 0 && VoteItems.isVoteItem(clicker.getInventory().getItem(hotbarSlot)))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryDrag(final InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Window || VoteItems.isVoteItem(event.getOldCursor())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInventoryClose(final InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Window window) {
            windows.remove(event.getPlayer().getUniqueId(), window);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(final PlayerInteractEvent event) {
        if (event.getAction() == Action.PHYSICAL || !VoteItems.isVoteItem(event.getItem())) return;
        event.setCancelled(true);
        useItem(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEntity(final PlayerInteractEntityEvent event) {
        if (keepInHand(event.getPlayer(), event)) useItem(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractAtEntity(final PlayerInteractAtEntityEvent event) {
        keepInHand(event.getPlayer(), event);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onArmorStandManipulate(final PlayerArmorStandManipulateEvent event) {
        keepInHand(event.getPlayer(), event);
    }

    private static boolean keepInHand(final Player player, final Cancellable event) {
        // 1.8 has no getItemInMainHand().
        //noinspection deprecation
        if (!VoteItems.isVoteItem(player.getInventory().getItemInHand())) return false;
        event.setCancelled(true);
        return true;
    }

    private void useItem(final Player player) {
        final Vote vote = voteOf(player);
        if (vote == null) {
            withdraw(player);
        } else if (!isViewing(player, windows.get(player.getUniqueId()))) {
            open(player, vote);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(final PlayerDropItemEvent event) {
        if (VoteItems.isVoteItem(event.getItemDrop().getItemStack())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(final PlayerDeathEvent event) {
        items.takeBackOnDeath(event.getEntity(), event.getDrops());
        unsettle(event.getEntity());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onRespawn(final PlayerRespawnEvent event) {
        unsettle(event.getPlayer());
    }

    // Before the plugins that keep an inventory per world store this one.
    @EventHandler(priority = EventPriority.LOWEST)
    public void onTeleport(final PlayerTeleportEvent event) {
        if (event.getTo() == null || event.getTo().getWorld() == event.getFrom().getWorld()) return;
        unsettle(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPortal(final PlayerPortalEvent event) {
        unsettle(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChangedWorld(final PlayerChangedWorldEvent event) {
        unsettle(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(final PlayerJoinEvent event) {
        unsettle(event.getPlayer());
    }

    // First, before plugins that save the inventory elsewhere.
    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(final PlayerQuitEvent event) {
        withdraw(event.getPlayer());
    }

    // Last, since BedWars gives the inventory it stored back when a player quits.
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuitDone(final PlayerQuitEvent event) {
        withdraw(event.getPlayer());
        settledAtNanos.remove(event.getPlayer().getUniqueId());
    }

    private static final class Vote {
        private MapVoteState state;
        private long deadlineNanos;
        private final Set<UUID> invited = new HashSet<>();
        /** The last choice of the players who voted within CAST_INTERVAL_TICKS. */
        private final Map<UUID, Integer> recentChoices = new HashMap<>();

        private @Nullable Integer choiceOf(final Player player) {
            return state.votes().get(player.getUniqueId());
        }

        private long remainingSeconds() {
            return Math.max(0, Duration.ofNanos(deadlineNanos - System.nanoTime() + 999_999_999).toSeconds());
        }
    }

    private static final class Window implements InventoryHolder {
        private final Vote vote;
        private final Inventory inventory = Bukkit.createInventory(this, WINDOW_SIZE, WINDOW_TITLE);

        private Window(final Vote vote) {
            this.vote = vote;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }
}
