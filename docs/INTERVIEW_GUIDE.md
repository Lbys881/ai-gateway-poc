# AI Gateway 面试技术深度文档

> 本文档把 PoC 的每一个设计决策、踩坑点、可扩展方向都写清楚。面试时直接对照背。

---

## 一、为什么选这个项目当敲门砖

### 1.1 大厂 AI 平台岗到底在找什么

扒了字节 Agent 平台、阿里百炼、百度千帆、华为 ModelArts 的 JD，共同关键词：

| JD 关键词 | 本项目对应 |
|----------|-----------|
| 多模型统一接入 | ✅ ModelRouter 加权路由 + Provider Strategy |
| 高并发/流式 | ✅ SSE 零拷贝转发 + OkHttp 连接池 |
| 调用计量/审计 | ✅ SQLite AuditLogger 持久化 Token 消耗 |
| 稳定性/熔断 | ✅ Resilience4j CircuitBreaker Provider 级熔断 |
| Embedding / RAG | ✅ 完整的 Embedding 端点 + 内存 VectorStore + 余弦相似度 |
| Agent / Function Calling | ✅ AgentLoopEngine + FunctionRegistry + 3 个内置 Tool |
| 生产化部署 | ✅ Dockerfile + docker-compose.yml + 健康检查 |

### 1.2 和 One API 的关系

One API 是 Go 写的 AI Gateway，20k+ star。我参考它的架构但用 Java 重写：
- One API 用 SQLite + Gin + GORM → 我用 Spring Boot 3.2 + OkHttp + JDBC SQLite
- One API 功能全（渠道管理、用户体系、计费）→ 我只做核心链路（路由+限流+审计+熔断+RAG），保持精简
- **面试话术**："参考 One API 三层架构，用 Java + Spring Boot 重写了核心链路，适合 Java 后端技术栈的团队快速集成"

---

## 二、核心架构拆解（面试 10 分钟讲解版）

### 2.1 整体调用链

```
POST /v1/chat/completions
    │
    ├─ 1. ChatController.extractApiKey()    ← 鉴权（Bearer Token）
    │
    ├─ 2. RateLimiter.tryAcquire(apiKey)     ← Bucket4j 令牌桶，每个 Key 独立桶
    │      └─ false → 429 Too Many Requests
    │
    ├─ 3. ModelRouter.pick(model)            ← 三步过滤：
    │      ├─ 按 enabled=true 过滤
    │      ├─ 按 model ∈ providers.models 过滤
    │      ├─ 按 circuitBreaker.isAvailable() 跳过 OPEN 的
    │      └─ 加权随机 → 返回 Provider
    │
    ├─ 4. ProviderCircuitBreaker.execute()    ← Resilience4j 熔断保护
    │      └─ OPEN 状态直接抛 CallNotPermittedException
    │
    ├─ 5. OpenAiCompatProvider.chat()        ← OkHttp 调上游
    │
    ├─ 6. AuditLogger.logCall()              ← 审计落库
    │
    └─ 返回 JSON / SSE 流
```

### 2.2 每个组件的设计决策

#### RateLimiter — 为什么选 Bucket4j 不选 Sentinel 不选 Redisson

| 方案 | 优劣 | 选型 |
|------|------|------|
| Bucket4j | 最轻量，Jar 只有几百 KB，无外部依赖 | ✅ PoC 首选 |
| Sentinel | 功能最全，Dashboard + Nacos 动态规则，但重（2MB Jar + Dashboard） | 生产集群选，PoC 过重 |
| Redisson RRateLimiter | 分布式但强依赖 Redis，PoC 不想引外部依赖 | 多实例部署时才需要 |

**面试话术**："PoC 选 Bucket4j 够用，单机进程内零外部依赖。生产集群我会换 bucket4j-redis 扩展或 Sentinel——和我银行网关项目里用 Sentinel 做全局限流的经验一致，思路是通的。"

#### ModelRouter — 为什么不只是随机或轮询

| 策略 | 优劣 |
|------|------|
| 随机 | 均匀分发，但不区分 Provider 吞吐能力 |
| 轮询 | 均匀有序，但某个 Provider 扛不住会崩 |
| 加权随机 | ✅ 主力 80% + 备用 20%，按吞吐能力分配 |
| Least-Connections | 理论最优，但需要维护每个 Provider 的活跃连接数，复杂 |

**面试话术**："加权随机够用了——主力 Provider 权重 80，备用权重 20。后续要加负载感知的话，把权重改成动态值就行（比如根据最近 1 分钟的 P99 耗时调整）。"

#### Resilience4j CircuitBreaker — 熔断状态机

```
CLOSED ──(失败率 > 50%)──▶ OPEN ──(30s 等待)──▶ HALF_OPEN ──(5 次探测全成功)──▶ CLOSED
                              │                                      │
                              │                                      └──(任一探测失败)──▶ OPEN
                              │
                              └──(调用直接被拒绝，抛 CallNotPermittedException)
```

默认配置：
- 滑动窗口 20 次请求（不是固定时间窗口）
- 失败率阈值 50%（>10 次失败就开路）
- OPEN 等待 30s
- HALF_OPEN 探测 5 次

**面试话术**："用滑动窗口不用固定窗口——避免窗口期边界的'请求集中涌入'问题。失败率 50% 不是 100%——因为 AI 场景里 Provider 偶发超时很正常，50% 是个平衡点：既不会因为偶尔超时就摘除，也不会让半死的 Provider 继续坑流量。"

#### AuditLogger — 为什么选 SQLite 不选 H2

| 对比 | SQLite | H2 |
|------|--------|-----|
| 持久化 | 文件真实落盘，重启不丢 | 默认内存模式，文件模式也可以 |
| 依赖 | sqlite-jdbc 3MB | h2 2MB |
| 部署 | 零配置，JDBC URL 直接用 | 需要启动 H2 Server 或内嵌 |
| 适用场景 | 单机嵌入式，桌面应用 | 开发测试，内存数据库 |

**面试话术**："选 SQLite 因为它是真正的嵌入式数据库——文件存在 `data/audit.db`，用 `jdbc:sqlite:data/audit.db` 就能连。不用启动任何服务，一个 Jar 就搞定。生产换 MySQL/Postgres 时，只要把 JDBC URL 换掉，SQL 语句基本兼容。"

#### SSE 流式转发 — OkHttp 为什么比 RestTemplate / WebClient 好

| HTTP 客户端 | SSE 支持 | 优势 |
|------------|---------|------|
| RestTemplate | ❌ | 阻塞，不支持流式 |
| WebClient | ✅ Flux | 响应式，Spring 5+ 支持，但学习曲线陡 |
| **OkHttp** | ✅ enqueue + BufferedReader.readLine() | **简单直接，一行一行读，容易控制** |

**面试话术**："OkHttp 用 enqueue 异步调用，拿到 Response 后 `response.body().byteStream()` 转成 BufferedReader，`readLine()` 一行一行读上游 SSE chunk。每读到一个 `data: {...}\n\n` 就去掉 `data:` 前缀直接 `SseEmitter.send()`。整个过程不缓存完整响应，所以叫零拷贝。同时加了心跳线程——每 15 秒发一个 `: ping` 注释行，防止被 Nginx/CDN 的空闲连接超时切断。"

#### VectorStore — 为什么用内存不用 Milvus / pgvector

| 向量库 | 优劣 |
|--------|------|
| 内存 ConcurrentHashMap | ✅ PoC 零依赖，余弦相似度自己写 |
| Milvus | 生产级，支持亿级向量 + ANN 索引，但太重 |
| pgvector | PostgreSQL 扩展，SQL 友好，但需要 Postgres |
| Elasticsearch kNN | 分布式，但 ES 本身也不轻 |

**面试话术**："PoC 用内存版就够——ConcurrentHashMap 存 docId → VectorEntry，余弦相似度 TopK 检索 1000 条数据毫秒级返回。生产换 Milvus/ES kNN 时，只需要把 VectorStore 接口的实现换掉，RagService 层不用改。这和我银行网关项目里'先用 AFE 引擎内置流控快速验证，生产换 Sentinel Dashboard'是同一个思路——先最小可行版本跑通链路，再按需升级。"

---

## 三、Function Calling / Agent 引擎设计

### 3.1 OpenAI Function Calling 协议

```json
// 1. 请求时传入 tools 列表
{
  "model": "gpt-4o",
  "messages": [{"role": "user", "content": "北京今天天气如何？"}],
  "tools": [
    {
      "type": "function",
      "function": {
        "name": "get_weather",
        "description": "查询指定城市的当前天气",
        "parameters": {
          "type": "object",
          "properties": {
            "city": {"type": "string", "description": "城市名"}
          },
          "required": ["city"]
        }
      }
    }
  ],
  "tool_choice": "auto"
}

// 2. 模型返回 tool_calls
{
  "choices": [{
    "message": {
      "role": "assistant",
      "content": null,
      "tool_calls": [{
        "id": "call_abc123",
        "function": {
          "name": "get_weather",
          "arguments": "{\"city\": \"北京\"}"
        }
      }]
    }
  }]
}

// 3. 执行工具后追加 tool role 消息
{
  "role": "tool",
  "tool_call_id": "call_abc123",
  "content": "{\"temperature\": 25, \"condition\": \"晴\"}"
}

// 4. 再次调用模型，直到模型不再返回 tool_calls
```

### 3.2 Agent 循环引擎核心代码

```java
// AgentLoopEngine.run() 核心循环
for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
    // 1. 调模型
    JsonNode resp = provider.chat(picked, wrapper);
    
    // 2. 检查 tool_calls
    JsonNode toolCalls = resp.path("choices").get(0).path("message").path("tool_calls");
    if (toolCalls.isMissingNode() || toolCalls.isEmpty()) {
        break;  // 循环结束
    }
    
    // 3. 逐个执行 tool_call
    for (JsonNode tc : toolCalls) {
        String name = tc.path("function").path("name").asText();
        String args = tc.path("function").path("arguments").asText();
        String result = functionRegistry.execute(name, args);
    }
    
    // 4. 追加 assistant + tool 消息到 messages
    appendRoundMessages(wrapper, assistantMsg, toolResults);
}
```

### 3.3 内置三个 Tool 的实现

| 工具 | 实现方式 | 安全考虑 |
|------|---------|---------|
| get_weather | OkHttp 调 wttr.in 公共 API | 只请求公开接口，不执行任意 URL |
| calculate | 递归下降解析器自己实现表达式求值 | 正则校验 `^[0-9+\-*/().\s]+$`，拒绝任何非数字非运算符字符，防止命令注入 |
| get_current_time | 直接调 LocalDateTime.now() | 纯本地操作 |

**面试话术**："递归下降计算器是手写的——只有 30 行，比 ScriptEngine 安全 100 倍。ScriptEngine 虽然也能算表达式，但如果用户输入 `Runtime.exec('rm -rf /')` 就炸了。正则白名单只允许数字和 `+-*/()`，从根本上杜绝注入。"

### 3.4 为什么限制 MAX_TOOL_ROUNDS = 5

防止死循环：模型不断返回 tool_calls，工具执行结果又触发新的 tool_calls。5 轮够用——大部分实际场景 2-3 轮就结束了。

---

## 四、RAG 完整链路

### 4.1 入库流程

```
POST /v1/rag/ingest
{
  "model": "text-embedding-v2",
  "documents": {
    "doc1": "AI Gateway 统一接入多个大模型 Provider",
    "doc2": "RAG 通过向量检索增强大模型生成"
  }
}
```

1. 解析 documents Map
2. 批量调 EmbeddingProvider.embed() → 拿到 List<double[]>
3. 遍历 documents.entries() → vectorStore.upsert(docId, vector, content)

### 4.2 检索流程

```
POST /v1/rag/retrieve
{
  "query": "怎么接入多个模型",
  "k": 5,
  "threshold": 0.5
}
```

1. query → Embedding → queryVec (double[])
2. vectorStore.search(queryVec, 5) → 遍历所有存的向量算余弦相似度
3. 过滤 score < 0.5 的（阈值防止噪声）
4. 返回 TopK 结果

### 4.3 余弦相似度公式

```
cos(θ) = (A·B) / (|A| × |B|)

A·B = Σ(aᵢ × bᵢ)     // 点积
|A| = √Σaᵢ²          // L2 范数
```

值在 [-1, 1] 区间：1 表示完全相同，0 表示正交无关，-1 表示方向相反。

### 4.4 RAG + Chat 怎么结合（扩展点）

当前 PoC 是 RAG 和 Chat 独立端点。实际 Agent 场景需要：
1. 用户 query → Embedding → RAG 检索 TopK 文档
2. 把检索到的文档拼到 Prompt 的 system message 里
3. 带 context 的 Prompt → Chat → 更准确的回答

**生产化扩展**：加一个 `/v1/rag/chat` 端点，内部串 RAG 检索 + Chat 调用。

---

## 五、OkHttp 生产化配置详解

### 5.1 最终配置

```java
new OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS)   // TCP 连接超时
    .readTimeout(120, TimeUnit.SECONDS)     // 流式长连接读超时
    .writeTimeout(30, TimeUnit.SECONDS)     // 写请求体超时
    .connectionPool(new ConnectionPool(50, 5, TimeUnit.MINUTES))  // 连接池
    .protocols(List.of(Protocol.HTTP_2, Protocol.HTTP_1_1))      // HTTP/2 优先
    .build();
```

### 5.2 为什么 readTimeout 要 120 秒

AI 场景下，上游 Provider 生成一个 2000 token 的回答可能需要 30-60 秒。默认 10 秒的 readTimeout 会导致流还没读完就超时断开。120 秒是上限——再长说明 Provider 真的挂了。

### 5.3 为什么加 ConnectionPool(50, 5min)

每个 TCP 连接有 TIME_WAIT 状态（默认 60 秒），频繁短连接会打满端口。连接池 keep-alive 5 分钟，最多 50 个连接复用：
- 减少 TLS 握手开销（TLS 握手 ~200ms，TCP 复用 ~10ms）
- 避免 TIME_WAIT 堆积
- 50 个连接对单机 10 QPS 完全够用

### 5.4 SSE 心跳实现

```java
Thread heartbeat = new Thread(() -> {
    while (!Thread.currentThread().isInterrupted()) {
        Thread.sleep(15000);
        emitter.send(SseEmitter.event().comment("ping"));
    }
}, "sse-heartbeat-" + provider.getName());
heartbeat.setDaemon(true);
```

发的是 SSE comment 行（以 `:` 开头），客户端不会收到——纯服务端 Nginx/CDN 感知，防止空闲超时。15 秒间隔：Nginx 默认 `proxy_read_timeout` 是 60 秒，15 秒远低于这个阈值。

---

## 六、SQLite 审计表结构与查询

### 6.1 表结构

```sql
CREATE TABLE call_log (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    timestamp INTEGER NOT NULL,          -- epoch millis，方便时间范围查询
    api_key TEXT NOT NULL,               -- 调用方 Key
    model TEXT NOT NULL,                 -- 模型名
    provider TEXT NOT NULL,              -- 选中的 Provider
    endpoint TEXT NOT NULL,              -- chat / stream / embeddings / agent
    prompt_tokens INTEGER DEFAULT 0,     -- Prompt token 消耗
    completion_tokens INTEGER DEFAULT 0, -- Completion token 消耗
    cost_ms INTEGER DEFAULT 0,           -- 总耗时
    success INTEGER DEFAULT 1,           -- 1=成功 0=失败
    error_msg TEXT                        -- 失败原因
);

CREATE INDEX idx_api_key ON call_log(api_key);
CREATE INDEX idx_timestamp ON call_log(timestamp);
CREATE INDEX idx_model ON call_log(model);
```

### 6.2 看板核心 SQL

```sql
-- 按 Provider 分组的今日统计
SELECT provider as dim,
       COUNT(*) as call_count,
       SUM(prompt_tokens + completion_tokens) as total_tokens,
       AVG(cost_ms) as avg_cost_ms,
       SUM(CASE WHEN success = 1 THEN 1 ELSE 0 END) as success_count,
       SUM(CASE WHEN success = 0 THEN 1 ELSE 0 END) as fail_count
FROM call_log
WHERE timestamp >= {today_start} AND timestamp <= {now}
GROUP BY provider
ORDER BY call_count DESC;
```

SQLite 的 SQL 语法和 MySQL/Postgres 99% 兼容。迁移到 MySQL 只要换 JDBC 驱动和方言配置。

---

## 七、单元测试覆盖

### 7.1 VectorStore 测试（8 用例）

| 用例 | 验证点 |
|------|--------|
| testUpsertAndSize | 写入 + 覆盖写入 |
| testDelete | 删除后 size 归零 |
| testCosineSimilarityIdentical | 完全相同向量相似度 ≈ 1.0 |
| testCosineSimilarityOrthogonal | 正交向量相似度 ≈ 0.0 |
| testCosineSimilarityOpposite | 反向向量相似度 ≈ -1.0 |
| testTopK | 取 TopK 且降序排列 |
| testEmptyStore | 空库返回空列表 |
| testZeroVector | 零向量相似度安全返回 |

### 7.2 ModelRouter 测试（3 用例）

| 用例 | 验证点 |
|------|--------|
| testWeightedPickDistribution | 1000 次采样验证 80:20 分布 |
| testNoProviderSupportsModel | 不支持的模型抛异常 |
| testDisabledProviderSkipped | disabled 的 Provider 不参与路由 |

---

## 八、生产化路线图（面试被问"后续怎么改"直接背）

### Phase 1：单机 → 高可用

| 改造 | 原因 |
|------|------|
| SQLite → MySQL/Postgres | SQLite 单写锁不支持多实例 |
| Bucket4j → bucket4j-redis | 分布式限流，多实例共享桶状态 |
| CircuitBreaker 加告警 | 开路 1 分钟以上发钉钉/飞书通知 |
| SSE 断线重连 | 客户端保存 lastEventId，重连时从断点续传 |
| Nacos 配置热更 Provider | Provider 列表和权重不用重启服务就能改 |

### Phase 2：加监控

| 改造 | 原因 |
|------|------|
| Micrometer + Prometheus 指标 | 每个 Provider 的 QPS/P99/错误率暴露成 metric |
| Grafana 看板 | Prometheus 数据可视化，大盘一眼看健康度 |
| 分布式追踪（SkyWalking） | 跨服务调用链路追踪 |

### Phase 3：完整计费 + 用户体系

| 改造 | 原因 |
|------|------|
| API Key 管理（创建/禁用/限额） | 当前 anonymous 放行，生产必须鉴权 |
| Token 计价表（按模型配置单价） | 不同模型 token 价格差 10 倍以上 |
| 钱包/余额/扣费 | 先充值后调用，超余额自动限流 |
| 调用套餐（包月/按次） | 灵活的商业化模式 |

### Phase 4：Agent 生产化

| 改造 | 原因 |
|------|------|
| 会话持久化（Redis/DB） | 多轮对话记忆，重启不丢 |
| 流式 Function Calling | 当前 Agent 是同步循环，流式场景需要逐步流式输出工具调用进度 |
| MCP 工具协议接入 | 支持 Model Context Protocol，工具生态开放 |
| Agent 编排（多 Agent 协作） | ReAct / Plan-and-Execute / 反思等模式 |

---

## 九、简历写法建议

### 9.1 项目经历

> **AI Gateway 多模型统一接入平台 | 独立开发 | 2026.12 - 至今**
>
> 参考 One API 架构，基于 Spring Boot 3.2 + Java 17 自研多模型统一接入网关，核心功能覆盖：
>
> 🔹 **多 Provider 路由与熔断**：策略模式扩展新模型厂商，加权随机分发流量（主力 80% / 备用 20%），Resilience4j 滑动窗口熔断（50% 失败率开路，30s 后半开探测恢复）自动摘除故障 Provider
>
> 🔹 **SSE 零拷贝流式转发**：OkHttp 异步调用 + BufferedReader.readLine() 边读上游 chunk 边推给 SseEmitter，不缓存完整响应内存；15 秒心跳保活防止 Nginx/CDN 断开长连接
>
> 🔹 **Embedding / RAG 语义检索**：OpenAI 兼容 `/v1/embeddings` 端点，内存向量存储（ConcurrentHashMap + 余弦相似度 TopK），文档入库→向量化→检索完整链路
>
> 🔹 **Function Calling / Agent 引擎**：AgentLoopEngine 自动循环执行 Tool，内置天气查询、递归下降计算器、时间查询 3 个示例工具；正则白名单防护命令注入
>
> 🔹 **Token 计量与熔断保护**：SQLite 持久化每次调用的 prompt/completion token、耗时、成功失败，看板实时统计；每个 Provider 独立 Bucket4j 令牌桶限流
>
> **技术栈**：Spring Boot 3.2、OkHttp、Bucket4j、Resilience4j、SQLite JDBC、JUnit 5、Docker

### 9.2 亮点数字

- 代码量：~2500 行 Java（含测试）
- 单元测试：VectorStore 8 用例 + ModelRouter 3 用例全绿
- 端点数量：10 个（Chat / Embedding / RAG / Agent / Admin）
- 文件数：25 个（17 Java + 2 HTML + README + Dockerfile + docker-compose）
- 依赖数：6 个核心（Spring Boot + OkHttp + Bucket4j + Resilience4j + SQLite + Lombok）

### 9.3 面试 Q&A 准备

| 面试官问题 | 答法 |
|----------|------|
| 为什么自己写向量相似度不用库？ | 余弦相似度公式就 5 行代码，内存版本无外部依赖。生产换 Milvus 接口一致。 |
| 限流用 Redis 怎么做？ | bucket4j-redis 扩展——Lua 脚本保证原子性，Provider name + apiKey 当 Redis Key。 |
| SSE 断线了客户端怎么续？ | OpenAI 协议支持 `Last-Event-ID` header，服务端根据 id 定位断点继续发。PoC 还没做，生产 Phase 1 加。 |
| 熔断 HALF_OPEN 状态如果 5 次有 1 次失败？ | 立即切回 OPEN，重新等 30 秒再试。这是 Resilience4j 默认配置。 |
| SQLite 并发写入安全吗？ | 单写锁——同一时刻只能一个写请求，读不阻塞。PoC 单机够用，生产换 MySQL。 |
| Agent 循环最多 5 轮怎么定的？ | 经验值——实际场景 2-3 轮就结束。如果业务需要更多可以配置化。 |
| 为什么 OkHttp 不用 WebClient？ | WebClient 响应式需要 Mono/Flux 知识，调试不如 OkHttp 直观。OkHttp enqueue 写 SSE 一行一行读特别清晰。 |
| 限流桶容量为什么是 20？ | 默认 QPS 10，桶容量 20 允许突发两倍。银行网关 AFE 引擎也是这个配置。 |

---

## 十、项目 GitHub 结构

```
ai-gateway-poc/
├── Dockerfile
├── docker-compose.yml
├── README.md
├── pom.xml
├── src/
│   ├── main/java/com/example/aigateway/
│   │   ├── AiGatewayApplication.java
│   │   ├── config/
│   │   │   ├── CorsConfig.java
│   │   │   └── ProviderProperties.java
│   │   ├── controller/
│   │   │   ├── AdminController.java           ← 看板 API
│   │   │   ├── AgentController.java           ← Agent/Function Calling
│   │   │   ├── ChatController.java            ← Chat 端点（已接审计+熔断）
│   │   │   ├── EmbeddingController.java       ← Embedding 端点
│   │   │   ├── FunctionCallingController.java ← FC 独立端点（已被 AgentController 替代）
│   │   │   └── RagController.java             ← RAG 端点
│   │   ├── dto/
│   │   │   └── ChatRequest.java
│   │   └── service/
│   │       ├── audit/AuditLogger.java                    ← SQLite 审计
│   │       ├── circuitbreaker/ProviderCircuitBreaker.java ← Resilience4j 熔断
│   │       ├── functioncalling/
│   │       │   ├── AgentLoopEngine.java                  ← Agent 循环核心
│   │       │   ├── BuiltinFunctionInitializer.java       ← 3 个内置 Tool
│   │       │   ├── FunctionDefinition.java               ← 函数定义
│   │       │   └── FunctionRegistry.java                  ← 函数注册表
│   │       ├── provider/
│   │       │   ├── ChatRequestWrapper.java                ← HTTP 请求体包装
│   │       │   ├── EmbeddingProvider.java                 ← Embedding 上游调用
│   │       │   └── OpenAiCompatProvider.java              ← Chat 上游调用
│   │       ├── rag/
│   │       │   ├── RagService.java                        ← RAG 服务
│   │       │   └── VectorStore.java                       ← 内存向量存储
│   │       ├── ratelimit/RateLimiter.java                 ← Bucket4j 限流
│   │       └── router/ModelRouter.java                    ← 加权路由+熔断摘除
│   ├── main/resources/
│   │   ├── application.yml
│   │   └── static/
│   │       ├── admin.html                  ← 管理看板
│   │       └── test.html                   ← 测试页
│   └── test/java/
│       └── com/example/aigateway/
│           ├── rag/VectorStoreTest.java    ← 8 个测试用例
│           └── router/ModelRouterTest.java ← 3 个测试用例
└── data/
    └── audit.db                            ← SQLite DB（运行后自动生成）
```

---

## 十一、和银行网关经验的迁移表

| 银行网关场景 | AI Gateway 对应 | 面试话术 |
|-------------|----------------|---------|
| AFE 引擎多协议适配（HTTP/TCP/SSL） | Provider Strategy 多模型适配（DeepSeek/OpenAI/通义） | "多通道适配思路通的，银行网关是协议维度，AI Gateway 是模型维度" |
| AFE 内置流控规则引擎 | Bucket4j 令牌桶 + Resilience4j 熔断 | "限流选型思路一致——PoC 轻量版用 Bucket4j，生产和银行网关一样上 Sentinel" |
| K8s Pod IP 漂移导致僵尸实例 | Provider 熔断自动摘除故障节点 | "都是健康发现+自动摘除，银行网关用注册中心心跳，AI Gateway 用 CircuitBreaker 失败率" |
| Nacos 配置热更业务路由 | Nacos 热更 Provider 列表（Phase 1） | "都是配置驱动路由变更，不用重启服务" |
| AK/SK + 证书链统一鉴权 | API Key + HMAC 签名鉴权（Phase 3） | "鉴权模型一致——Key 身份认证 + 签名防篡改" |
| 流水日志记录每次调用耗时/状态 | AuditLogger 记录 token/耗时/成功率 | "调用审计是网关必备能力，银行网关记流水，AI Gateway 记 token" |
| DMZ 双中心部署 | Docker 多实例 + Nginx 负载均衡 | "高可用思路通的——双活/主备都可以" |

---

## 十二、启动与测试清单

### 12.1 本地启动

```powershell
# 1. 配 Key
$env:DEEPSEEK_KEY = "sk-xxx"

# 2. 启动
cd ai-gateway-poc
mvn spring-boot:run

# 3. 访问
# 看板: http://localhost:8080/admin.html
# 测试页: http://localhost:8080/test.html
```

### 12.2 Docker 启动

```powershell
$env:DEEPSEEK_KEY = "sk-xxx"
docker-compose up -d
# http://localhost:8080/admin.html
```

### 12.3 快速测试（curl.exe）

```powershell
# Chat
curl.exe -X POST http://localhost:8080/v1/chat/completions -H "Authorization: Bearer test" -H "Content-Type: application/json" -d "{\"model\":\"deepseek-chat\",\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}]}"

# Embedding
curl.exe -X POST http://localhost:8080/v1/embeddings -H "Authorization: Bearer test" -H "Content-Type: application/json" -d "{\"model\":\"deepseek-chat\",\"input\":[\"hello\"]}"

# Agent（需要上游支持 Function Calling）
curl.exe -X POST http://localhost:8080/v1/agent/chat -H "Authorization: Bearer test" -H "Content-Type: application/json" -d "{\"model\":\"deepseek-chat\",\"messages\":[{\"role\":\"user\",\"content\":\"计算 25 * 16 等于多少\"}]}"

# RAG 入库
curl.exe -X POST http://localhost:8080/v1/rag/ingest -H "Authorization: Bearer test" -H "Content-Type: application/json" -d "{\"model\":\"deepseek-chat\",\"documents\":{\"doc1\":\"AI Gateway 多模型统一接入\",\"doc2\":\"RAG 向量检索增强生成\"}}"

# RAG 检索
curl.exe -X POST http://localhost:8080/v1/rag/retrieve -H "Content-Type: application/json" -d "{\"query\":\"统一接入\",\"k\":3}"

# 看板数据
curl.exe http://localhost:8080/v1/admin/overview
```

---

*文档版本：2026-12-21*
*对应项目版本：ai-gateway-poc 0.1.0*
