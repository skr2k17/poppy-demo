package com.museatlas.poppy.core;

import java.util.Map;

/**
 * A unit of work produced by planning and routed to a protocol channel.
 *
 * @param id          stable id, e.g. {@code intent-1}
 * @param channel     protocol channel that fulfils it
 * @param action      channel-specific action name
 * @param description human summary
 * @param parameters  action inputs
 */
public record AgentIntent(String id, Channel channel, String action, String description,
                          Map<String, Object> parameters) {

    public String param(String key) {
        Object value = parameters.get(key);
        return value == null ? null : String.valueOf(value);
    }
}
