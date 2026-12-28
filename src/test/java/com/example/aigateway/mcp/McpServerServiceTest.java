package com.example.aigateway.mcp;

import com.example.aigateway.service.functioncalling.FunctionDefinition;
import com.example.aigateway.service.functioncalling.FunctionRegistry;
import com.example.aigateway.service.mcp.McpServerService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MCP Server 单元测试：initialize / tools/list / tools/call / 通知无响应
 */
class McpServerServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private McpServerService serviceWithEchoTool() {
        FunctionRegistry registry = new FunctionRegistry();
        registry.register(
                new FunctionDefinition("echo", "回显输入",
                        Map.of("type", "object",
                                "properties", Map.of("text", Map.of("type", "string")),
                                "required", List.of("text"))),
                args -> "{\"echo\": \"" + args.get("text") + "\"}");
        return new McpServerService(registry);
    }

    @Test
    void initialize_shouldReturnProtocolVersionAndCapabilities() throws Exception {
        var svc = serviceWithEchoTool();
        var resp = svc.handle(mapper.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-03-26\"}}"));
        assertNotNull(resp);
        Map<?, ?> result = (Map<?, ?>) resp.get("result");
        assertEquals("2025-03-26", result.get("protocolVersion"));
        assertTrue(((Map<?, ?>) result.get("capabilities")).containsKey("tools"));
    }

    @Test
    void toolsList_shouldExposeRegisteredTools() throws Exception {
        var svc = serviceWithEchoTool();
        var resp = svc.handle(mapper.readTree("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}"));
        Map<?, ?> result = (Map<?, ?>) resp.get("result");
        List<?> tools = (List<?>) result.get("tools");
        assertEquals(1, tools.size());
        Map<?, ?> tool = (Map<?, ?>) tools.get(0);
        assertEquals("echo", tool.get("name"));
        assertNotNull(tool.get("inputSchema"));
    }

    @Test
    void toolsCall_shouldExecuteTool() throws Exception {
        var svc = serviceWithEchoTool();
        var resp = svc.handle(mapper.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"echo\",\"arguments\":{\"text\":\"hi\"}}}"));
        Map<?, ?> result = (Map<?, ?>) resp.get("result");
        assertEquals(false, result.get("isError"));
        List<?> content = (List<?>) result.get("content");
        assertEquals("{\"echo\": \"hi\"}", ((Map<?, ?>) content.get(0)).get("text"));
    }

    @Test
    void toolsCall_unknownTool_shouldReturnIsError() throws Exception {
        var svc = serviceWithEchoTool();
        var resp = svc.handle(mapper.readTree(
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"nope\",\"arguments\":{}}}"));
        Map<?, ?> result = (Map<?, ?>) resp.get("result");
        assertEquals(true, result.get("isError"));
    }

    @Test
    void notification_shouldReturnNull() throws Exception {
        var svc = serviceWithEchoTool();
        assertNull(svc.handle(mapper.readTree(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}")));
    }
}
