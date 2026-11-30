package com.museatlas.poppy.protocol.mcp;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Map;

/** JSON-RPC 2.0 response: exactly one of {@code result} or {@code error} is set. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record JsonRpcResponse(String jsonrpc, Object id, Map<String, Object> result, JsonRpcError error) {

    public static JsonRpcResponse success(Object id, Map<String, Object> result) {
        return new JsonRpcResponse("2.0", id, result, null);
    }

    public static JsonRpcResponse failure(Object id, int code, String message) {
        return new JsonRpcResponse("2.0", id, null, new JsonRpcError(code, message, null));
    }

    public boolean hasError() {
        return error != null;
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record JsonRpcError(int code, String message, Object data) {
        public static final int PARSE_ERROR = -32700;
        public static final int INVALID_REQUEST = -32600;
        public static final int METHOD_NOT_FOUND = -32601;
        public static final int INVALID_PARAMS = -32602;
        public static final int INTERNAL_ERROR = -32603;
        /** POPPY extension: bearer token lacks the scope required by this MCP method. */
        public static final int INSUFFICIENT_SCOPE = -32001;
        /** POPPY extension: unknown or expired Mcp-Session-Id. */
        public static final int SESSION_NOT_FOUND = -32002;
    }
}
