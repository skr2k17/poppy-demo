package com.museatlas.poppy.protocol.mcp;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** JSON-RPC 2.0 request or notification (notification = no id). */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JsonRpcRequest(String jsonrpc, Object id, String method, Map<String, Object> params) {

    public static JsonRpcRequest of(long id, String method, Map<String, Object> params) {
        return new JsonRpcRequest("2.0", id, method, params);
    }

    public static JsonRpcRequest notification(String method) {
        return new JsonRpcRequest("2.0", null, method, null);
    }

    @JsonIgnore
    public boolean isNotification() {
        return id == null;
    }

    public Map<String, Object> paramsOrEmpty() {
        return params == null ? Map.of() : params;
    }
}
