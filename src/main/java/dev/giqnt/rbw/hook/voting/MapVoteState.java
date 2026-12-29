package dev.giqnt.rbw.hook.voting;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The whole vote, as the api sends it.
 *
 * @param winner null while open and when canceled
 */
public record MapVoteState(String id, List<String> maps, List<Integer> counts, Map<UUID, @Nullable Integer> votes,
                           long remainingMs, boolean closed, @Nullable String winner) {
}
