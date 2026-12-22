package com.example.aigateway.service.functioncalling;

import java.util.List;
import java.util.Map;

/**
 * 函数定义 - 对齐 OpenAI Function Calling 协议
 *
 * 面试话术:
 * "工具（Function）先注册成 FunctionDefinition，包含 name/description/parameters(JSON Schema)。
 *  模型返回 tool_calls 后，按 name 找对应 Function 执行，结果再喂回模型继续推理。"
 */
public record FunctionDefinition(
        String name,
        String description,
        Map<String, Object> parameters  // JSON Schema
) {
    public Map<String, Object> toOpenAiFormat() {
        return Map.of(
                "type", "function",
                "function", Map.of(
                        "name", name,
                        "description", description,
                        "parameters", parameters
                )
        );
    }

    /** 构造一个最小可用的 parameters schema */
    public static Map<String, Object> stringParamSchema(String description) {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "param", Map.of(
                                "type", "string",
                                "description", description
                        )
                ),
                "required", List.of("param")
        );
    }
}
