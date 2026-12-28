package com.example.aigateway.service.mcp;

import com.example.aigateway.service.functioncalling.FunctionDefinition;
import com.example.aigateway.service.functioncalling.FunctionRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * MCP Client - 把远程 MCP Server 的工具导入本地 FunctionRegistry
 *
 * 面试话术:
 * "MCP 是双向的：我既能把网关工具暴露成 MCP Server，也能当 MCP Client 去连别人的 MCP Server。
 *  流程就是 JSON-RPC：initialize 握手 → notifications/initialized → tools/list 拿工具列表 →
 *  逐个注册到 FunctionRegistry（名字加 mcp_ 前缀防冲突），执行时再 tools/call 转发过去。
 *  这样模型可以统一调用本地工具 + 远程 MCP 工具，对上层来说没有区别。"
 */
@Slf4j
@Service
public class McpClientService {

    private final FunctionRegistry functionRegistry;
    private final ObjectMapper mapper = new ObjectMapper();
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();

    public McpClientService(FunctionRegistry functionRegistry) {
        this.functionRegistry = functionRegistry;
    }

    /**
     * 连接远程 MCP Server，拉取 tools/list 并注册到本地 FunctionRegistry
     *
     * @return 注册后的工具名（带 mcp_ 前缀）
     */
    @SuppressWarnings("unchecked")
    public List<String> importTools(String endpoint) throws Exception {
        // 1. initialize 握手
        rpc(endpoint, Map.of(
                "jsonrpc", "2.0",
                "id", 1,
                "method", "initialize",
                "params", Map.of(
                        "protocolVersion", "2025-03-26",
                        "capabilities", Map.of(),
                        "clientInfo", Map.of("name", "ai-gateway-poc", "version", "0.1.0")
                )
        ));
        // 2. initialized 通知
        rpc(endpoint, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
        // 3. tools/list
        JsonNode listResp = rpc(endpoint, Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list"));
        JsonNode tools = listResp.path("result").path("tools");

        List<String> imported = new ArrayList<>();
        for (JsonNode tool : tools) {
            String remoteName = tool.path("name").asText();
            String description = tool.path("description").asText("");
            Map<String, Object> inputSchema = mapper.convertValue(tool.path("inputSchema"), Map.class);
            if (inputSchema == null) {
                inputSchema = Map.of("type", "object", "properties", Map.of());
            }

            String localName = "mcp_" + remoteName;
            FunctionDefinition def = new FunctionDefinition(localName, description, inputSchema);
            functionRegistry.register(def, args -> callRemoteTool(endpoint, remoteName, args));
            imported.add(localName);
        }
        log.info("[mcp-client] imported {} tools from {}", imported.size(), endpoint);
        return imported;
    }

    /** 执行远程 MCP 工具：tools/call，把 content[].text 拼起来返回 */
    private String callRemoteTool(String endpoint, String name, Map<String, Object> args) throws Exception {
        JsonNode resp = rpc(endpoint, Map.of(
                "jsonrpc", "2.0",
                "id", 3,
                "method", "tools/call",
                "params", Map.of("name", name, "arguments", args)
        ));
        if (resp.has("error")) {
            return "{\"error\": \"" + resp.path("error").path("message").asText("unknown") + "\"}";
        }
        StringBuilder sb = new StringBuilder();
        for (JsonNode item : resp.path("result").path("content")) {
            sb.append(item.path("text").asText(""));
        }
        return sb.toString();
    }

    /** 发一条 JSON-RPC 请求，返回响应 JSON（通知类消息返回空对象） */
    private JsonNode rpc(String endpoint, Map<String, Object> body) throws Exception {
        Request request = new Request.Builder()
                .url(endpoint)
                .post(RequestBody.create(mapper.writeValueAsString(body), MediaType.get("application/json")))
                .build();
        try (Response resp = http.newCall(request).execute()) {
            String text = resp.body() == null ? "" : resp.body().string();
            if (text.isBlank()) {
                return mapper.createObjectNode();
            }
            return mapper.readTree(text);
        }
    }
}
