package dev.giqnt.rbw.hook.link;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import dev.giqnt.rbw.hook.HookPlugin;
import lombok.RequiredArgsConstructor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.time.Duration;
import java.util.UUID;

@RequiredArgsConstructor
public class LinkCommand implements CommandExecutor {
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String NO_ANSWER = "&cSomething went wrong. Please type the same command again in a moment.";

    private final HookPlugin plugin;

    @Override
    public boolean onCommand(
            @NonNull final CommandSender sender,
            @NonNull final Command command,
            @NonNull final String label,
            @NonNull final String[] args
    ) {
        if (!(sender instanceof final Player player)) {
            sender.sendMessage("Only players can use this command.");
            return true;
        }
        final String code = String.join(" ", args);
        if (code.isBlank()) return false;

        final UUID uuid = player.getUniqueId();
        final String name = player.getName();
        final JsonObject body = new JsonObject();
        body.addProperty("uuid", uuid.toString());
        body.addProperty("name", name);
        body.addProperty("code", code);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            String message;
            try {
                message = requestLink(body.toString());
            } catch (final IOException e) {
                plugin.getLogger().warning("Failed to link " + name + ": " + e.getMessage());
                message = NO_ANSWER;
            }
            sendMessage(uuid, message);
        });
        return true;
    }

    private String requestLink(final String body) throws IOException {
        return plugin.getApi().requestOnce("/users/link", "POST", body, TIMEOUT, response -> {
            final String message = parseMessage(response.body().string());
            if (message == null) throw new IOException("Code " + response.code() + " without a message");
            return message;
        });
    }

    @Nullable
    private String parseMessage(final String body) {
        try {
            final LinkResponse response = plugin.getGson().fromJson(body, LinkResponse.class);
            return response == null ? null : response.message();
        } catch (final JsonParseException e) {
            return null;
        }
    }

    private void sendMessage(final UUID uuid, final String message) {
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                final Player player = Bukkit.getPlayer(uuid);
                if (player != null) player.sendMessage(ChatColor.translateAlternateColorCodes('&', message));
            });
        } catch (final IllegalPluginAccessException disabledMeanwhile) {
        }
    }

    private record LinkResponse(@Nullable String message) {
    }
}
