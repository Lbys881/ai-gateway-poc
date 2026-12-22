package com.example.aigateway.service.provider;

import com.example.aigateway.dto.ChatRequest;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.*;

/**
 * ChatRequest 包装 - 统一请求格式（支持 tools 等额外字段）
 *
 * 把原 ChatRequest（DTO 用）和这个 Wrapper（HTTP 请求体序列化用）分开，
 * 各自独立演化。Wrapper 多了 tools/tool_choice 字段用于 Function Calling。
 */
@Data
public class ChatRequestWrapper {
    private String model;
    private List<Map<String, Object>> messages;
    private Double temperature;
    @JsonProperty("top_p") private Double topP;
    @JsonProperty("max_tokens") private Integer maxTokens;
    private Boolean stream;
    private List<String> stop;
    /** Function Calling 工具列表 */
    private List<Map<String, Object>> tools;
    /** 强制调用哪个工具：auto / none / {function: {name: xxx}} */
    @JsonProperty("tool_choice") private Object toolChoice;

    /** 从 ChatRequest DTO 转换 */
    public static ChatRequestWrapper from(ChatRequest req) {
        ChatRequestWrapper w = new ChatRequestWrapper();
        w.model = req.getModel();
        w.messages = new ArrayList<>();
        for (var m : req.getMessages()) {
            Map<String, Object> mm = new LinkedHashMap<>();
            mm.put("role", m.getRole());
            mm.put("content", m.getContent());
            w.messages.add(mm);
        }
        w.temperature = req.getTemperature();
        w.topP = req.getTopP();
        w.maxTokens = req.getMaxTokens();
        w.stream = req.getStream();
        w.stop = req.getStop();
        return w;
    }
}
