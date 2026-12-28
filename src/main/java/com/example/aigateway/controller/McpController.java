package com.example.aigateway.controller;

import com.example.aigateway.service.functioncalling.FunctionRegistry;
import com.example.aigateway.service.mcp.McpClientService;
import com.example.aigateway.service.mcp.McpServerService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * MCP 协议端点（Streamable HTTP / JSON-RPC 2.0）
 *
 * - POST /mcp                → MCP Server：initialize / tools/list / tools/call
 * - GET  /mcp                → 端点说明
 * - POST /mcp/import?url=... → MCP Client：把远程 MCP Server 的工具导入本地工具注册表
 *
 * 面试话术:
 * "MCP 走 JSON-RPC 2.0，一个端点全搞定。我实现了最小可用的 MCP Server（工具就是 FunctionRegistry
 *  里注册的那些），也实现了 MCP Client 可以把远程 MCP Server 的工具导进来一起给模型用。"
 */
@Slf4j
@RestController
@RequestMapping("/mcp")
public class McpController {

    private final McpServerService mcpServerService;
    private final McpClientService mcpClientService;
    private final FunctionRegistry functionRegistry;
    private final ObjectMapper mapper = new ObjectMapper();

    public McpController(McpServerService mcpServerService,
                         McpClientService mcpClientService,
                         FunctionRegistry functionRegistry) {
        this.mcpServerService = mcpServerService;
        this.mcpClientService = mcpClientService;
        this.functionRegistry = functionRegistry;
    }

    /** MCP Server 入口：JSON-RPC 2.0 over HTTP POST */
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> handle(@RequestBody JsonNode body) throws Exception {
        Map<String, Object> resp = mcpServerService.handle(body);
        if (resp == null) {
            // 通知（notifications/initialized 等）不需要响应体
            return ResponseEntity.accepted().build();
        }
        return ResponseEntity.ok(mapper.writeValueAsString(resp));
    }

    /** 端点说明（浏览器直接打开能看到） */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> info() {
        return Map.of(
                "protocol", "MCP (Model Context Protocol) - JSON-RPC 2.0 over HTTP",
                "protocolVersion", "2025-03-26",
                "methods", List.of("initialize", "ping", "tools/list", "tools/call"),
                "tools", functionRegistry.size(),
                "example", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}"
        );
    }

    /** MCP Client：导入远程 MCP Server 的工具 */
    @PostMapping(value = "/import", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> importRemote(@RequestParam("url") String url) {
        try {
            List<String> names = mcpClientService.importTools(url);
            return ResponseEntity.ok(Map.of("imported", names.size(), "tools", names));
        } catch (Exception e) {
            log.warn("[mcp] import from {} failed: {}", url, e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage() == null ? "import failed" : e.getMessage()));
        }
    }
}
