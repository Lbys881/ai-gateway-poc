package com.example.aigateway.service.functioncalling;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 内置工具初始化 - 启动时自动注册 3 个示例工具
 *
 * 面试话术:
 * "内置三个 Tool：天气查询（HTTP 调 wttr.in）、计算器（简单表达式 eval）、时间查询。
 *  Function Calling 的核心是循环：模型返回 tool_calls → 逐个 execute → 把结果作为 tool role
 *  消息追加到 messages → 再调用模型直到不再返回 tool_calls。"
 */
@Slf4j
@Component
public class BuiltinFunctionInitializer {

    private final FunctionRegistry registry;

    public BuiltinFunctionInitializer(FunctionRegistry registry) {
        this.registry = registry;
    }

    @PostConstruct
    public void init() {
        registerWeatherTool();
        registerCalculatorTool();
        registerTimeTool();
        log.info("[function] initialized {} built-in tools", registry.size());
    }

    /** 天气查询 - 调 wttr.in 公共 API */
    private void registerWeatherTool() {
        registry.register(
                new FunctionDefinition("get_weather",
                        "查询指定城市的当前天气",
                        Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "city", Map.of("type", "string",
                                                "description", "城市名，如 北京、上海、Shenzhen"),
                                        "unit", Map.of("type", "string", "enum", List.of("c", "f"),
                                                "description", "温度单位：c=摄氏, f=华氏")
                                ),
                                "required", List.of("city")
                        )
                ),
                args -> {
                    String city = (String) args.get("city");
                    String unit = (String) args.getOrDefault("unit", "c");
                    String url = "https://wttr.in/" + city + "?format=j1";

                    OkHttpClient client = new OkHttpClient.Builder()
                            .connectTimeout(5, TimeUnit.SECONDS)
                            .readTimeout(5, TimeUnit.SECONDS)
                            .build();

                    Request req = new Request.Builder().url(url).get().build();
                    try (Response resp = client.newCall(req).execute()) {
                        if (!resp.isSuccessful()) {
                            return "{\"error\": \"weather api failed: " + resp.code() + "\"}";
                        }
                        // wttr.in 返回格式简化处理
                        return resp.body().string();
                    } catch (Exception e) {
                        return "{\"error\": \"" + e.getMessage() + "\"}";
                    }
                }
        );
    }

    /** 计算器 - 安全的简单表达式计算 */
    private void registerCalculatorTool() {
        registry.register(
                new FunctionDefinition("calculate",
                        "计算一个简单的数学表达式，支持 + - * / () 和数字",
                        Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "expression", Map.of("type", "string",
                                                "description", "数学表达式，如 2 + 3 * 4, (10 - 2) / 3")
                                ),
                                "required", List.of("expression")
                        )
                ),
                args -> {
                    String expr = (String) args.get("expression");
                    try {
                        // 安全校验：只允许数字和运算符
                        if (!expr.matches("^[0-9+\\-*/().\\s]+$")) {
                            return "{\"error\": \"invalid expression, only digits and +-*/() allowed\"}";
                        }
                        // 用 JavaScript eval 安全执行（通过 OkHttp 调一个简单实现，这里用简化的）
                        double result = safeEval(expr);
                        return "{\"expression\": \"" + expr + "\", \"result\": " + result + "}";
                    } catch (Exception e) {
                        return "{\"error\": \"" + e.getMessage() + "\"}";
                    }
                }
        );
    }

    /** 时间查询 */
    private void registerTimeTool() {
        registry.register(
                new FunctionDefinition("get_current_time",
                        "获取当前时间",
                        Map.of(
                                "type", "object",
                                "properties", Map.of(
                                        "timezone", Map.of("type", "string",
                                                "description", "时区，如 Asia/Shanghai, UTC, 不填默认 Asia/Shanghai")
                                )
                        )
                ),
                args -> {
                    String tz = (String) args.getOrDefault("timezone", "Asia/Shanghai");
                    String time = LocalDateTime.now().toString();
                    return "{\"time\": \"" + time + "\", \"timezone\": \"" + tz + "\"}";
                }
        );
    }

    /** 安全的简单表达式求值（递归下降） */
    private double safeEval(String expr) {
        expr = expr.replaceAll("\\s+", "");
        return new EvalParser(expr).parseExpression();
    }

    private static class EvalParser {
        private final String s;
        private int p;

        EvalParser(String s) { this.s = s; this.p = 0; }

        double parseExpression() {
            double result = parseTerm();
            while (p < s.length() && (s.charAt(p) == '+' || s.charAt(p) == '-')) {
                char op = s.charAt(p++);
                double right = parseTerm();
                result = (op == '+') ? result + right : result - right;
            }
            return result;
        }

        double parseTerm() {
            double result = parseFactor();
            while (p < s.length() && (s.charAt(p) == '*' || s.charAt(p) == '/')) {
                char op = s.charAt(p++);
                double right = parseFactor();
                result = (op == '*') ? result * right : result / right;
            }
            return result;
        }

        double parseFactor() {
            if (p < s.length() && s.charAt(p) == '(') {
                p++;
                double val = parseExpression();
                if (p < s.length() && s.charAt(p) == ')') p++;
                return val;
            }
            int start = p;
            while (p < s.length() && (Character.isDigit(s.charAt(p)) || s.charAt(p) == '.')) p++;
            return Double.parseDouble(s.substring(start, p));
        }
    }
}
