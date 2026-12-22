package com.example.aigateway.service.functioncalling;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 函数注册表 - 管理所有可用的 Tool/Function
 *
 * 面试话术:
 * "注册中心用 ConcurrentHashMap，key 是函数名，value 是 FunctionDefinition + 执行器。
 *  内置三个示例工具：天气查询（HTTP 调用）、计算器（本地 eval）、数据查询（mock）。
 *  生产上可以接数据库查询、内部 API、MCP 工具等。"
 */
@Slf4j
@Component
public class FunctionRegistry {

    private final Map<String, RegisteredFunction> functions = new ConcurrentHashMap<>();
    private final ObjectMapper mapper = new ObjectMapper();

    @FunctionalInterface
    public interface FunctionExecutor {
        String execute(Map<String, Object> args) throws Exception;
    }

    public record RegisteredFunction(FunctionDefinition definition, FunctionExecutor executor) {}

    /** 注册一个工具 */
    public void register(FunctionDefinition definition, FunctionExecutor executor) {
        functions.put(definition.name(), new RegisteredFunction(definition, executor));
        log.info("[function] registered: {}", definition.name());
    }

    /** 获取定义列表（给模型看的 tools 参数） */
    public List<Map<String, Object>> getToolDefinitions() {
        return functions.values().stream()
                .map(f -> f.definition().toOpenAiFormat())
                .toList();
    }

    /** 执行一个工具 */
    public String execute(String name, String jsonArgs) throws Exception {
        RegisteredFunction fn = functions.get(name);
        if (fn == null) {
            throw new IllegalArgumentException("Unknown function: " + name);
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> args = mapper.readValue(jsonArgs, Map.class);
        log.info("[function] execute {} with args: {}", name, args);
        return fn.executor().execute(args);
    }

    /** 数量 */
    public int size() {
        return functions.size();
    }
}
