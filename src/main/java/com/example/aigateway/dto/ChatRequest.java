package com.example.aigateway.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;
import java.util.Map;

/**
 * 统一的 ChatCompletion 请求体（OpenAI 兼容格式）
 *
 * 面试话术:
 * "对外暴露 /v1/chat/completions，跟 OpenAI 协议保持一致，
 *  这样上层应用不用改代码就能切模型。
 *  内部根据 provider 做字段级转换——比如 deepseek 不需要某些参数，我们就过滤掉。"
 */
@Data
public class ChatRequest {

    /** 模型名，如 deepseek-chat / gpt-4o-mini */
    private String model;

    /** 消息列表 */
    private List<Message> messages;

    /** 温度 0-2 */
    private Double temperature;

    /** P nucleus 采样 */
    @JsonProperty("top_p")
    private Double topP;

    /** 最大 token 数 */
    @JsonProperty("max_tokens")
    private Integer maxTokens;

    /** 是否流式 */
    private Boolean stream = false;

    /** 停止序列 */
    private List<String> stop;

    /** 额外参数透传 */
    private Map<String, Object> extra;

    @Data
    public static class Message {
        private String role;    // system / user / assistant
        private Object content; // String 或 List<ContentPart>
    }

    @Data
    public static class ContentPart {
        private String type; // text / image_url
        private String text;
        @JsonProperty("image_url")
        private ImageUrl imageUrl;
    }

    @Data
    public static class ImageUrl {
        private String url;
    }
}
