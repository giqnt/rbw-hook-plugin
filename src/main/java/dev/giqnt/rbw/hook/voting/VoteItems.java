package dev.giqnt.rbw.hook.voting;

import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The hotbar items that open the vote window. What a vote item displaced only ever comes back in exchange for that
 * vote item, so other plugins may clear, or store and later restore, the inventory without losing or doubling it.
 */
final class VoteItems {
    private static final int DEFAULT_SLOT = 2;
    private static final int HOTBAR_SIZE = 9;
    private static final String NAME = ChatColor.GREEN + "Map Vote " + ChatColor.GRAY + "(Right Click)";
    /** Of the lore line that tells vote items apart; 1.8 has no API for hidden data. */
    private static final String ID_PREFIX = ChatColor.DARK_GRAY + "#";
    private static final Material MATERIAL = findMaterial();

    private final Map<UUID, Map<String, Displaced>> displacedByPlayer = new HashMap<>();

    /** The empty map: EMPTY_MAP before 1.13, MAP since (which was the filled map before). */
    private static Material findMaterial() {
        final Material old = Material.matchMaterial("EMPTY_MAP");
        return old != null ? old : Material.matchMaterial("MAP");
    }

    static ItemStack create(final String name, final List<String> lore) {
        final ItemStack item = new ItemStack(MATERIAL);
        final ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(lore);
        item.setItemMeta(meta);
        return item;
    }

    static boolean isVoteItem(final @Nullable ItemStack item) {
        return idOf(item) != null;
    }

    private static @Nullable String idOf(final @Nullable ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        final ItemMeta meta = item.getItemMeta();
        if (!meta.hasLore() || !NAME.equals(meta.getDisplayName())) return null;
        final List<String> lore = meta.getLore();
        final String id = lore.get(lore.size() - 1);
        return id.startsWith(ID_PREFIX) ? id : null;
    }

    /** Whether the player may still get a vote item back, e.g. from an inventory another plugin stored. */
    boolean isOwed(final Player player) {
        return displacedByPlayer.containsKey(player.getUniqueId());
    }

    void ensure(final Player player) {
        int held = 0;
        for (final ItemStack item : player.getInventory().getContents()) {
            if (isVoteItem(item)) held++;
        }
        if (held > 1) takeBack(player);
        if (held != 1) give(player);
    }

    private void give(final Player player) {
        final Inventory inventory = player.getInventory();
        final int slot = pickSlot(inventory);
        final String id = ID_PREFIX + Integer.toHexString(ThreadLocalRandom.current().nextInt());
        displacedByPlayer.computeIfAbsent(player.getUniqueId(), uuid -> new HashMap<>())
                .put(id, new Displaced(slot, copyOf(inventory.getItem(slot))));
        inventory.setItem(slot, create(NAME, List.of(ChatColor.GRAY + "Vote for the map of your game", id)));
    }

    /** Prefers an empty slot, so that a server crash has no displaced item to lose. */
    private static int pickSlot(final Inventory inventory) {
        if (isEmpty(inventory.getItem(DEFAULT_SLOT))) return DEFAULT_SLOT;
        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            if (isEmpty(inventory.getItem(slot))) return slot;
        }
        return DEFAULT_SLOT;
    }

    void takeBack(final Player player) {
        final Inventory inventory = player.getInventory();
        final ItemStack[] contents = inventory.getContents();
        for (int slot = 0; slot < contents.length; slot++) {
            final String id = idOf(contents[slot]);
            if (id == null) continue;
            inventory.setItem(slot, null);
            final Displaced original = claim(player, id);
            if (original == null || original.item() == null) continue;
            inventory.setItem(isEmpty(inventory.getItem(original.slot())) ? original.slot() : slot, original.item());
        }
    }

    /** The drops and the inventory hold the same items at this point, so both get the displaced item. */
    void takeBackOnDeath(final Player player, final List<ItemStack> drops) {
        final Map<String, Displaced> owed = displacedByPlayer.getOrDefault(player.getUniqueId(), Map.of());
        for (final ListIterator<ItemStack> iterator = drops.listIterator(); iterator.hasNext(); ) {
            final String id = idOf(iterator.next());
            if (id == null) continue;
            final Displaced original = owed.get(id);
            if (original == null || original.item() == null) {
                iterator.remove();
            } else {
                iterator.set(original.item().clone());
            }
        }
        takeBack(player);
    }

    private @Nullable Displaced claim(final Player player, final String id) {
        final Map<String, Displaced> owed = displacedByPlayer.get(player.getUniqueId());
        if (owed == null) return null;
        final Displaced original = owed.remove(id);
        if (owed.isEmpty()) displacedByPlayer.remove(player.getUniqueId());
        return original;
    }

    private static @Nullable ItemStack copyOf(final @Nullable ItemStack item) {
        return isEmpty(item) ? null : item.clone();
    }

    /** By amount, not Material.AIR: Bukkit gives a plugin without an api-version legacy materials on 1.13+. */
    static boolean isEmpty(final @Nullable ItemStack item) {
        return item == null || item.getAmount() == 0;
    }

    private record Displaced(int slot, @Nullable ItemStack item) {
    }
}
