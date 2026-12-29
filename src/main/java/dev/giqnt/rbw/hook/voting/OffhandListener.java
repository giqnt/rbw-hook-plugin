package dev.giqnt.rbw.hook.voting;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;

/** On its own because Bukkit registers no handler of a listener that mentions an event the server lacks (1.8). */
final class OffhandListener implements Listener {
    static boolean isSupported() {
        try {
            Class.forName("org.bukkit.event.player.PlayerSwapHandItemsEvent");
            return true;
        } catch (final ClassNotFoundException e) {
            return false;
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSwapHands(final PlayerSwapHandItemsEvent event) {
        if (VoteItems.isVoteItem(event.getMainHandItem()) || VoteItems.isVoteItem(event.getOffHandItem())) {
            event.setCancelled(true);
        }
    }
}
