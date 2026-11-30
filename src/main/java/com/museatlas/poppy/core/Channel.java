package com.museatlas.poppy.core;

/** Outbound protocol channels Muse Atlas can route an intent to. */
public enum Channel {
    /** Agent → MCP server (tools, resources, prompts, sampling). */
    MCP,
    /** Agent → website (POPPY web-agent binding). */
    WEB,
    /** Agent → agent (POPPY A2A). */
    A2A
}
