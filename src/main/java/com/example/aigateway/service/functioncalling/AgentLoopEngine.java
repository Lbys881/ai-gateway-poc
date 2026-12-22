package com.example.aigateway.service.functioncalling;

import com.example.aigateway.config.ProviderProperties;
import com.example.aigateway.dto.ChatRequest;
import com.example.aigateway.service.provider.ChatRequestWrapper;
import com.example.aigateway.service.provider.OpenAiCompatProvider;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * Agent 循环引擎 - Function Calling 的核心调度逻辑
 *
 * 面试话术:
 * "把原来散在 Controller 里的 Function Calling 循环抽到独立 Engine 类里，
 *  Controller 只做参数校验和鉴权，Engine 负责循环调用模型→执行工具→回填结果。
 *  这样后面加多轮对话记忆、加 Streaming Function Calling 都只改 Engine。"
 */
@Slf4j
@Component
public class AgentLoopEngine {

    private final OpenAiCompatProvider provider;
    private final FunctionRegistry functionRegistry;

    /** 最大工具调用轮次，防止死循环 */
    private static final int MAX_TOOL_ROUNDS = 5;

    public AgentLoopEngine(OpenAiCompatProvider provider, FunctionRegistry functionRegistry) {
        this.provider = provider;
        this.functionRegistry = functionRegistry;
    }

    /**
     * 执行 Agent 循环
     * @param picked 选中的 Provider
     * @param request 原始 ChatRequest
     * @param apiKey 调用方 Key（用于限流/审计）
     * @return 最终模型响应
     */
    public JsonNode run(ProviderProperties.Provider picked,
                        ChatRequest request,
                        String apiKey) throws Exception {

        // 转成带 tools 的 wrapper
        ChatRequestWrapper wrapper = ChatRequestWrapper.from(request);
        wrapper.setStream(false);

        // 注入工具
        List<Map<String, Object>> tools = functionRegistry.getToolDefinitions();
        wrapper.setTools(tools);
        wrapper.setToolChoice("auto");

        log.info("[agent] starting loop model={} tools={}", request.getModel(), tools.size());

        JsonNode lastResp = null;

        for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
            // 调模型
            lastResp = provider.chat(picked, wrapper);

            // 检查 tool_calls
            JsonNode choices = lastResp.path("choices");
            if (choices.isEmpty()) break;

            JsonNode message = choices.get(0).path("message");
            JsonNode toolCalls = message.path("tool_calls");

            if (toolCalls.isMissingNode() || toolCalls.isEmpty()) {
                // 模型不再要调工具
                log.info("[agent] finished at round={}", round);
                break;
            }

            log.info("[agent] round={} executing {} tool_calls", round, toolCalls.size());

            // 执行每个 tool_call，收集结果
            List<Map<String, Object>> toolResults = new ArrayList<>();
            for (JsonNode toolCall : toolCalls) {
                String callId = toolCall.path("id").asText();
                String funcName = toolCall.path("function").path("name").asText();
                String funcArgs = toolCall.path("function").path("arguments").asText("{}");

                String toolResult;
                try {
                    toolResult = functionRegistry.execute(funcName, funcArgs);
                } catch (Exception e) {
                    toolResult = "{\"error\": \"" + e.getMessage() + "\"}";
                }
                toolResults.add(Map.of("callId", callId, "result", toolResult, "name", funcName));
            }

            // 构造下一轮的 messages：追加 assistant（带 tool_calls）+ 各个 tool 结果
            appendRoundMessages(wrapper, message, toolResults);
        }

        return lastResp;
    }

    /** 把一轮 tool 调用的上下文追加到 messages */
    private void appendRoundMessages(ChatRequestWrapper wrapper,
                                     JsonNode assistantMessage,
                                     List<Map<String, Object>> toolResults) {
        List<Map<String, Object>> messages = wrapper.getMessages();

        // 1. 追加 assistant 消息（包含 tool_calls）
        Map<String, Object> assistant = new LinkedHashMap<>();
        assistant.put("role", "assistant");
        assistant.put("content", assistantMessage.path("content").asText(""));
        // 带上 tool_calls 原始 JSON
        List<Map<String, Object>> toolCallsList = new ArrayList<>();
        JsonNode tcs = assistantMessage.path("tool_calls");
        if (tcs.isArray()) {
            for (JsonNode tc : tcs) {
                Map<String, Object> tcMap = new LinkedHashMap<>();
                tcMap.put("id", tc.path("id").asText());
                Map<String, Object> func = new LinkedHashMap<>();
                func.put("name", tc.path("function").path("name").asText());
                func.put("arguments", tc.path("function").path("arguments").asText());
                tcMap.put("function", func);
                toolCallsList.add(tcMap);
            }
        }
        assistant.put("tool_calls", toolCallsList);
        messages.add(assistant);

        // 2. 追加每个 tool 结果
        for (Map<String, Object> r : toolResults) {
            Map<String, Object> toolMsg = new LinkedHashMap<>();
            toolMsg.put("role", "tool");
            toolMsg.put("tool_call_id", r.get("callId"));
            toolMsg.put("content", r.get("result"));
            messages.add(toolMsg);
        }
    }
}
