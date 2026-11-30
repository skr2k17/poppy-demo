package com.museatlas.poppy.core;

import com.museatlas.poppy.observability.PoppyLog;
import com.museatlas.poppy.observability.PoppyPhase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Routes planned intents to the protocol handler registered for their channel. */
@Component
public class MessageRouter {

    private static final Logger log = LoggerFactory.getLogger(MessageRouter.class);

    private final Map<Channel, ChannelHandler> handlers = new EnumMap<>(Channel.class);

    public MessageRouter(List<ChannelHandler> handlers) {
        handlers.forEach(h -> this.handlers.put(h.channel(), h));
    }

    public IntentOutcome route(AgentSession session, AgentIntent intent) {
        ChannelHandler handler = handlers.get(intent.channel());
        if (handler == null) {
            throw new IllegalStateException("No handler registered for channel " + intent.channel());
        }
        PoppyLog.of(log, PoppyPhase.INTENT_ROUTING)
                .kv("intentId", intent.id()).kv("channel", intent.channel()).kv("action", intent.action())
                .info("Routing {} '{}' → {} channel ({})", intent.id(), intent.action(), intent.channel(),
                        handler.getClass().getSimpleName());
        return handler.handle(session, intent);
    }
}
