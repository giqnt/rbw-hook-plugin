package dev.giqnt.rbw.hook.voting;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The whole vote, as the api sends it.
 *
 * @param voters null from an api older than this field
 * @param winner null while open and when canceled
 */
public record MapVoteState(String id, List<String> maps, List<Integer> counts,
                           @Nullable List<List<@Nullable String>> voters, Map<UUID, @Nullable Integer> votes,
                           long remainingMs, boolean closed, @Nullable String winner) {
    List<String> votersOf(final int map) {
        if (voters == null) return List.of();
        return voters.get(map).stream().map(name -> name == null ? "???" : name).toList();
    }
}
