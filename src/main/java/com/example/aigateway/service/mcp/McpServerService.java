package com.example.aigateway.service.mcp;

import com.example.aigateway.service.functioncalling.FunctionRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP Server - 把网关内置的 Function Calling 工具暴露成标准 MCP 协议
 *
 * 面试话术:
 * "MCP（Model Context Protocol）就是 AI 界的 USB-C 接口，用 JSON-RPC 2.0 暴露工具。
 *  我这边用 Spring MVC 实现了一个最小可用的 MCP Server：/mcp 一个端点，
 *  支持 initialize、tools/list、tools/call 三个核心方法。
 *  tools/list 直接复用 FunctionRegistry 里的工具定义（name/description/inputSchema），
 *  tools/call 走 FunctionRegistry.execute 执行。这样 Claude Desktop / Cursor / 任何 MCP Client
 *  都能直接连上来用我的工具，反过来我的网关也能当 MCP Client 去接别人的工具。"
 */
@Slf4j
@Service
public class McpServerService {

    private static final String DEFAULT_PROTOCOL_VERSION = "2025-03-26";
    private static final String SERVER_NAME = "ai-gateway-poc";
    private static final String SERVER_VERSION = "0.1.0";

    private final FunctionRegistry functionRegistry;

    public McpServerService(FunctionRegistry functionRegistry) {
        this.functionRegistry = functionRegistry;
    }

    /**
     * 处理一条 JSON-RPC 2.0 消息
     *
     * @return 响应体；如果是通知（notification，没有 id）返回 null
     */
    public Map<String, Object> handle(JsonNode rpc) {
        if (rpc == null || !rpc.isObject()) {
            return error(null, -32600, "Invalid Request");
        }
        String method = rpc.path("method").asText("");
        JsonNode id = rpc.get("id");
        JsonNode params = rpc.path("params");

        try {
            Object result;
            switch (method) {
                case "initialize":
                    result = initialize(params);
                    break;
                case "ping":
                    result = Map.of();
                    break;
                case "tools/list":
                    result = toolsList();
                    break;
                case "tools/call":
                    result = toolsCall(params);
                    break;
                default:
                    if (id == null || id.isNull()) {
                        // 未知通知，直接忽略
                        return null;
                    }
                    return error(id, -32601, "Method not found: " + method);
            }
            if (id == null || id.isNull()) {
                // 通知（如 notifications/initialized）不需要响应
                return null;
            }
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("jsonrpc", "2.0");
            resp.put("id", id);
            resp.put("result", result);
            return resp;
        } catch (Exception e) {
            log.warn("[mcp] method={} failed: {}", method, e.getMessage());
            if (id == null || id.isNull()) return null;
            return error(id, -32603, e.getMessage());
        }
    }

    /** initialize：握手，协商协议版本 + 声明能力 */
    private Map<String, Object> initialize(JsonNode params) {
        String protocolVersion = params.path("protocolVersion").asText(DEFAULT_PROTOCOL_VERSION);
        log.info("[mcp] initialize protocolVersion={}", protocolVersion);

        Map<String, Object> capabilities = Map.of("tools", Map.of("listChanged", false));
        Map<String, Object> serverInfo = Map.of("name", SERVER_NAME, "version", SERVER_VERSION);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("protocolVersion", protocolVersion);
        result.put("capabilities", capabilities);
        result.put("serverInfo", serverInfo);
        return result;
    }

    /** tools/list：把 FunctionRegistry 里的工具转成 MCP 的 tools 格式 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> toolsList() {
        List<Map<String, Object>> tools = new ArrayList<>();
        for (Map<String, Object> def : functionRegistry.getToolDefinitions()) {
            Map<String, Object> fn = (Map<String, Object>) def.get("function");
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("name", fn.get("name"));
            tool.put("description", fn.get("description"));
            tool.put("inputSchema", fn.get("parameters"));
            tools.add(tool);
        }
        return Map.of("tools", tools);
    }

    /** tools/call：执行工具，返回 MCP 的 content 数组 */
    private Map<String, Object> toolsCall(JsonNode params) throws Exception {
        String name = params.path("name").asText("");
        JsonNode arguments = params.path("arguments");
        String jsonArgs = (arguments.isMissingNode() || arguments.isNull()) ? "{}" : arguments.toString();

        String text;
        boolean isError = false;
        try {
            text = functionRegistry.execute(name, jsonArgs);
        } catch (Exception e) {
            text = "Error: " + e.getMessage();
            isError = true;
        }
        log.info("[mcp] tools/call name={} isError={}", name, isError);

        return Map.of(
                "content", List.of(Map.of("type", "text", "text", text)),
                "isError", isError
        );
    }

    private Map<String, Object> error(JsonNode id, int code, String message) {
        Map<String, Object> err = Map.of("code", code, "message", message == null ? "" : message);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("jsonrpc", "2.0");
        resp.put("id", id);
        resp.put("error", err);
        return resp;
    }
}
