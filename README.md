# AI Gateway PoC

> Spring Boot 3.2 搭的轻量 AI 网关，多模型统一接入 / SSE 流式 / Token 计量。
> 参考 One API 设计思路，不引 Spring AI，保持轻量。

## 架构

```
客户端 ──HTTP+SSE──▶ /v1/chat/completions ──▶ 限流(1) ──▶ 路由(2) ──▶ Provider Adapter(3)
                                                          │           │
                                                          │           ├── OpenAI / DeepSeek ...
                                                          │           └── SSE 直接透传
                                                          │
                                                          └── Token 统计 + 降级回退
```

1. **限流** - Bucket4j 令牌桶，每个 API Key 独立 bucket
2. **路由** - 按 model 名过滤 + 加权随机选择 provider
3. **Provider** - 统一 OpenAI 兼容协议，OkHttp 做底层调用

## 快速开始

```bash
# 1. 加 API Key
set DEEPSEEK_KEY=sk-xxx
set OPENAI_KEY=sk-xxx

# 2. 跑起来
cd ai-gateway-poc
mvn spring-boot:run

# 3. 同步调用
curl -X POST http://localhost:8080/v1/chat/completions ^
  -H "Content-Type: application/json" ^
  -H "Authorization: Bearer test-key" ^
  -d "{\"model\":\"deepseek-chat\",\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}]}"

# 4. 流式 (浏览器或 Postman)
curl -X POST http://localhost:8080/v1/chat/completions ^
  -H "Content-Type: application/json" ^
  -H "Authorization: Bearer test-key" ^
  -d "{\"model\":\"deepseek-chat\",\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}],\"stream\":true}"
```

## 目录结构

```
src/main/java/com/example/aigateway/
├── AiGatewayApplication.java     # 启动类
├── config/
│   └── ProviderProperties.java   # application.yml 绑定
├── dto/
│   └── ChatRequest.java           # 统一请求体
├── controller/
│   └── ChatController.java        # /v1/chat/completions
├── service/
│   ├── provider/
│   │   └── OpenAiCompatProvider.java  # OkHttp 调用 + SSE 转发
│   ├── router/
│   │   └── ModelRouter.java       # 模型路由 + 加权随机
│   └── ratelimit/
│       └── RateLimiter.java       # Bucket4j 令牌桶
```

## 待办（Day 4-7）

- [ ] Token 统计（非流式 + 流式 delta 累加）
- [ ] 降级重试（主通道挂切备通道）
- [ ] 简单监控埋点
- [ ] 多 Provider Adapter 细分（DeepSeek / OpenAI 各一个类）
