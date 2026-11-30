package com.museatlas.poppy.protocol.a2a;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** Plaintext business payload carried inside a sealed {@link com.museatlas.poppy.protocol.PoppyEnvelope}. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record A2AMessage(Kind kind, String taskId, Map<String, Object> body) {

    public enum Kind {
        TASK_DELEGATE, TASK_ACCEPTED, TASK_STATUS_QUERY, TASK_STATUS, TASK_RESULT, CHANNEL_CLOSE, CHANNEL_CLOSED, ERROR
    }
}
