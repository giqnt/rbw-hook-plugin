package dev.giqnt.rbw.hook.websocket.handlers;

import dev.giqnt.rbw.hook.voting.MapVoteState;
import dev.giqnt.rbw.hook.websocket.MessageHandler;
import dev.giqnt.rbw.hook.websocket.MessageHandlerContext;
import org.jspecify.annotations.NonNull;

public class MapVoteStateHandler extends MessageHandler {
    @Override
    public void execute(@NonNull final MessageHandlerContext context) {
        final var plugin = context.plugin();
        plugin.getMapVoteManager().update(plugin.getGson().fromJson(context.data(), MapVoteState.class));
    }
}
