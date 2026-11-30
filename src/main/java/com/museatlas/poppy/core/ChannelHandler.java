package com.museatlas.poppy.core;

/** Implemented by each protocol module (MCP gateway, web engine, A2A service). */
public interface ChannelHandler {

    Channel channel();

    IntentOutcome handle(AgentSession session, AgentIntent intent);
}
