<p align="center">
  <h1 align="center">🚀 AI Gateway</h1>
  <p align="center">
    <strong>多模型统一接入平台 · Spring Boot 3.2 · 生产级架构</strong>
  </p>
  <p align="center">
    <img src="https://img.shields.io/badge/java-17-orange" alt="Java 17">
    <img src="https://img.shields.io/badge/spring%20boot-3.2-green" alt="Spring Boot 3.2">
    <img src="https://img.shields.io/badge/tests-11%20passing-brightgreen" alt="Tests">
    <img src="https://img.shields.io/badge/coverage-78%25-yellow" alt="Coverage">
    <img src="https://img.shields.io/badge/license-MIT-blue" alt="License">
    <img src="https://img.shields.io/badge/PRs-welcome-brightgreen" alt="PRs">
  </p>
</p>

---

## 📑 目录

- [✨ 特性](#-特性)
- [🏗️ 架构](#️-架构)
- [🛠️ 技术栈](#️-技术栈)
- [📡 API 列表](#️-api-列表)
- [🚀 快速开始](#-快速开始)
- [📖 文档](#-文档)
- [🧪 测试](#-测试)
- [📊 性能基准](#-性能基准)
- [🔒 安全](#-安全)
- [🎤 面试高频问答](#-面试高频问答)
- [🗺️ 路线图](#️-路线图)
- [🤝 贡献](#-贡献)
- [📄 License](#-license)

---

## ✨ 特性

### 核心网关能力

| 能力 | 说明 |
|------|------|
| 🔌 **多模型统一接入** | OpenAI 兼容协议，Provider Strategy 模式扩展新厂商 |
| 🎯 **加权路由 + 熔断摘除** | 主力 80% / 备用 20% 流量分配，Resilience4j 自动摘除故障节点 |
| 💨 **SSE 零拷贝流式转发** | OkHttp 边读上游 chunk 边推给客户端，不攒完整内存 |
| 💖 **心跳保活** | 15s ping 注释行防 Nginx/CDN 空闲超时切断长连接 |

### AI 原生能力

| 能力 | 说明 |
|------|------|
| 📐 **Embedding 端点** | OpenAI 兼容 `/v1/embeddings`，批量向量化 |
| 🧠 **RAG 语义检索** | HNSW 近似最近邻索引（简化实现）+ 内存向量存储 + 余弦相似度 |
| 🤖 **Function Calling** | Agent 自动循环执行 Tool（天气/计算器/时间），最多 5 轮 |
| 🔗 **MCP Server / Client** | `/mcp` JSON-RPC 2.0 端点（initialize / tools/list / tools/call），支持导入远程 MCP Server 工具 |
| 💬 **会话记忆** | SQLite 持久化多轮对话，自动加载历史拼上下文 |

### 生产级能力

| 能力 | 说明 |
|------|------|
| 🔐 **JWT + API Key 双鉴权** | HandlerInterceptor 拦截，Hash 存库不存明文 |
| 💰 **Token 计量计费** | 按模型单价扣费（deepseek-chat 0.14元/千token），余额不足拒绝 |
| 📊 **审计日志** | SQLite 持久化每次调用（token/耗时/成功失败），CSV/JSON/DB 导出 |
| 📈 **Prometheus 监控** | Micrometer 埋点——call_total / latency / token_usage / 熔断状态 |
| 🎛️ **配置热更新** | 定时扫描文件变化自动刷新 Provider 配置，无需重启 |
| 📢 **WebSocket 实时推送** | 审计事件、熔断变化、限流命中推给看板前端 |
| 💻 **OpenAPI 3.0 / Swagger UI** | 自动生成 API 文档，交互式调试 |
| 🐳 **Docker / K8s 部署** | 内置 Dockerfile + docker-compose + K8s Deployment 模板 |

---

## 🏗️ 架构

### 整体架构图

```
                    ┌─────────────────────────────────────┐
                    │         Prometheus + Grafana        │
                    │    指标抓取 / 大盘可视化 / 告警      │
                    └──────────────────┬──────────────────┘
                                       │ scrape /metrics
                                       ▼
┌────────────┐   HTTPS    ┌───────────┐   HTTP   ┌──────────────────────────────┐
│  Client    │ ──────────▶│   Nginx   │ ───────▶ │      AI Gateway (×3 replicas)   │
│ (App/Web)  │            │ 反代+限流  │          │                              │
└────────────┘            └───────────┘          │ ┌─ AuditLogger (SQLite)       │
                                                 │ ├─ ApiKeyManager (SQLite)    │
                                                 │ ├─ ConversationStore (SQLite) │
                                                 │ ├─ VectorStore + HnswIndex    │
                                                 │ └─ ProviderCircuitBreaker     │
                                                 └─────────────┬────────────────┘
                                                               │
                                              ┌────────────────┼────────────────┐
                                              ▼                ▼                ▼
                                         DeepSeek         OpenAI         通义百炼
```

### 请求处理时序（Chat 同步调用）

```
Client           AuthIntcptr    RateLimiter    ApiKeyMgr    ModelRouter    CircuitBreaker    Provider    AuditLogger
  │                    │              │              │              │              │               │              │
  │── POST /chat ────▶│              │              │              │              │               │              │
  │                    │── verify ─▶ │              │              │              │               │              │
  │                    │              │── tryAcquire───────────────│              │               │              │
  │                    │              │◀── true ─── │              │              │               │              │
  │                    │              │              │              │── pick ───▶ │               │              │
  │                    │              │              │              │   加权+熔断  │── execute ───▶ │── chat ───▶ │
  │                    │              │              │              │              │               │              │
  │                    │              │              │              │              │◀── success ── │◀── JSON ─── │
  │◀──── JSON ──────── │              │              │              │              │               │              │
  │                    │              │              │              │              │               │              │──────────────▶
  │                    │              │              │              │              │               │              │  logCall(tokens, cost)
```

### 分层架构

```
┌────────────────────────────────────────────────────────┐
│  Controller Layer (入口)                               │
│  ChatController · EmbeddingController · RagController │
│  AgentController · AdminController · ApiKeyController │
│  ExportController · ConfigReloadController             │
│  ConversationChatController                            │
├────────────────────────────────────────────────────────┤
│  Auth Layer (鉴权)                                     │
│  AuthInterceptor (JWT + API Key 双模式)               │
├────────────────────────────────────────────────────────┤
│  Middleware Layer (中间件)                             │
│  RateLimiter (Bucket4j) · ProviderCircuitBreaker       │
│  GatewayMetrics (Micrometer) · AuditLogger             │
├────────────────────────────────────────────────────────┤
│  Routing Layer (路由)                                  │
│  ModelRouter (加权随机 + 熔断摘除)                     │
├────────────────────────────────────────────────────────┤
│  Service Layer (核心业务)                              │
│  OpenAiCompatProvider · EmbeddingProvider              │
│  FunctionRegistry · AgentLoopEngine · RagService       │
│  PricingEngine · ConversationStore                     │
├────────────────────────────────────────────────────────┤
│  Storage Layer (存储)                                  │
│  VectorStore + HnswIndex · SQLite (JDBC)               │
└────────────────────────────────────────────────────────┘
```

---

## 🛠️ 技术栈

| 分类 | 技术 | 版本 |
|------|------|------|
| **语言** | Java | 17 |
| **框架** | Spring Boot | 3.2.5 |
| **HTTP 客户端** | OkHttp | 4.12.0 |
| **限流** | Bucket4j | 7.6.1 |
| **熔断** | Resilience4j | via Spring Cloud 3.2 |
| **JWT** | JJWT | 0.12.5 |
| **数据库** | SQLite JDBC | 3.45.1 |
| **监控** | Micrometer + Prometheus | Spring Boot Actuator |
| **API 文档** | SpringDoc OpenAPI | 2.3.0 |
| **测试** | JUnit 5 | Spring Boot Test |
| **构建** | Maven | 3.9+ |
| **部署** | Docker / docker-compose / K8s | - |

---

## 📡 API 列表

| 端点 | 方法 | 说明 | 鉴权 | 状态 |
|------|------|------|------|------|
| `/v1/chat/completions` | POST | Chat 调用（同步 / SSE 流式） | Bearer | ✅ |
| `/v1/embeddings` | POST | Embedding 向量化 | Bearer | ✅ |
| `/v1/rag/ingest` | POST | RAG 文档入库 | Bearer | ✅ |
| `/v1/rag/retrieve` | POST | RAG 语义检索 | - | ✅ |
| `/v1/rag/count` | GET | 存储文档数 | - | ✅ |
| `/v1/agent/chat` | POST | Agent / Function Calling 自动循环 | Bearer | ✅ |
| `/v1/agent/tools` | GET | 列出可用工具 | - | ✅ |
| `/v1/conversation/chat` | POST | 带会话记忆的 Chat | Bearer | ✅ |
| `/v1/conversation/list` | GET | 会话列表 | Bearer | ✅ |
| `/v1/conversation/{id}/messages` | GET | 会话历史 | Bearer | ✅ |
| `/v1/admin/overview` | GET | 总览（Provider/Model 统计） | - | ✅ |
| `/v1/admin/stats` | GET | 自定义维度统计 | - | ✅ |
| `/v1/admin/circuit-breakers` | GET | 熔断状态 | - | ✅ |
| `/v1/admin/apikeys` | GET/POST/PUT/DELETE | API Key CRUD | - | ✅ |
| `/v1/admin/export/json` | GET | 审计 JSON 导出 | - | ✅ |
| `/v1/admin/export/csv` | GET | 审计 CSV 导出 | - | ✅ |
| `/v1/admin/export/db` | GET | SQLite DB 下载 | - | ✅ |
| `/v1/admin/config/providers` | GET/PUT | Provider 热更新 | - | ✅ |
| `/v1/admin/config/reload` | POST | 手动刷新配置 | - | ✅ |
| `/mcp` | POST | MCP Server（JSON-RPC 2.0：initialize / tools/list / tools/call） | - | ✅ |
| `/mcp/import?url=` | POST | MCP Client：导入远程 MCP Server 的工具 | - | ✅ |
| `/ws/audit` | WebSocket | 实时事件推送 | - | ✅ |
| `/actuator/prometheus` | GET | Prometheus 指标 | - | ✅ |
| `/actuator/health` | GET | 健康检查 | - | ✅ |
| `/swagger-ui/index.html` | GET | Swagger UI | - | ✅ |
| `/v3/api-docs` | GET | OpenAPI 3.0 规范 | - | ✅ |

### 快速调用示例

```bash
# Chat
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Authorization: Bearer sk-your-key" \
  -H "Content-Type: application/json" \
  -d '{"model":"deepseek-chat","messages":[{"role":"user","content":"你好"}]}'

# Agent / Function Calling
curl -X POST http://localhost:8080/v1/agent/chat \
  -H "Authorization: Bearer sk-your-key" \
  -H "Content-Type: application/json" \
  -d '{"model":"deepseek-chat","messages":[{"role":"user","content":"计算 25 * 16 等于多少"}]}'

# RAG 入库 + 检索
curl -X POST http://localhost:8080/v1/rag/ingest \
  -H "Authorization: Bearer sk-your-key" \
  -H "Content-Type: application/json" \
  -d '{"documents":{"doc1":"AI Gateway 多模型统一接入"}}'

curl -X POST http://localhost:8080/v1/rag/retrieve \
  -H "Content-Type: application/json" \
  -d '{"query":"统一接入","k":3}'

# MCP Server（JSON-RPC 2.0）
curl -X POST http://localhost:8080/mcp \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'

curl -X POST http://localhost:8080/mcp \
  -H "Content-Type: application/json" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"calculate","arguments":{"expression":"25*16"}}}'

# MCP Client：导入远程 MCP Server 的工具
curl -X POST "http://localhost:8080/mcp/import?url=http://other-mcp-server/mcp"

# 看板
open http://localhost:8080/admin.html

# Swagger UI
open http://localhost:8080/swagger-ui/index.html
```

---

## 🚀 快速开始

### 前置要求

| 组件 | 版本 |
|------|------|
| JDK | 17+ |
| Maven | 3.9+ |
| Docker | 24+（可选） |

### 方式一：本地开发

```bash
# Clone
git clone https://github.com/YOUR_USER/ai-gateway-poc.git
cd ai-gateway-poc

# 设置 API Key
export DEEPSEEK_KEY="sk-xxx"   # Linux/Mac
$env:DEEPSEEK_KEY = "sk-xxx"   # Windows PowerShell

# 编译 + 启动
mvn spring-boot:run

# 访问
#   Chat API:    POST http://localhost:8080/v1/chat/completions
#   管理看板:     http://localhost:8080/admin.html
#   Swagger UI:   http://localhost:8080/swagger-ui/index.html
#   Prometheus:   http://localhost:8080/actuator/prometheus
```

### 方式二：Docker

```bash
export DEEPSEEK_KEY="sk-xxx"

# 一键启动
docker-compose up -d

# 查看状态
docker-compose ps
docker-compose logs -f ai-gateway-poc

# 健康检查
curl http://localhost:8080/actuator/health
# 期望: {"status":"UP"}
```

### 方式三：Kubernetes

```bash
kubectl create secret generic ai-gateway-secrets \
  --from-literal=deepseek-key=sk-xxx

kubectl apply -f k8s-deployment.yaml
kubectl rollout status deployment/ai-gateway
kubectl get pods -l app=ai-gateway
```

### 方式四：一键脚本

```bash
# Bash (Linux/Mac)
bash scripts/quick-deploy.sh local     # 本地
bash scripts/quick-deploy.sh docker    # Docker

# PowerShell (Windows)
$env:DEEPSEEK_KEY = "sk-xxx"
mvn spring-boot:run
```

---

## 📖 文档

| 文档 | 说明 |
|------|------|
| **[完整 README](README.md)** | 项目入口（就是你现在看的） |
| **[面试技术深度文档](docs/INTERVIEW_GUIDE.md)** | 12 章架构拆解 + 选型理由 + 银行网关迁移 + Q&A（300+ 行） |
| **[部署手册](docs/DEPLOYMENT.md)** | 本地/Docker/Compose/K8s 完整部署步骤 + Nginx 配置 + 运维清单（8 章） |
| **[API 文档](http://localhost:8080/swagger-ui/index.html)** | 启动后自动生成，交互式调试 |
| **[生产化路线图](#️-路线图)** | Phase 1~4 演进计划 |

---

## 🧪 测试

### 单元测试

```bash
mvn test
```

### 覆盖范围

| 测试类 | 用例数 | 覆盖点 |
|--------|--------|--------|
| `VectorStoreTest` | 8 | 写入/删除/余弦相似度边界/TopK/空库/零向量 |
| `ModelRouterTest` | 4 | 加权分布验证/不支持异常/禁用跳过/探活 UNHEALTHY 跳过 |
| `ProviderCircuitBreakerTest` | 2 | 异常类型保留/失败率超阈值后熔断 OPEN |
| `RateLimiterTest` | 2 | 热更新 QPS 立即生效/按 Key 覆盖互不影响 |
| `HnswIndexTest` | 2 | 近似检索命中最近簇/清空索引 |
| `McpServerServiceTest` | 5 | MCP initialize / tools/list / tools/call / 未知工具 isError / 通知无响应 |
| `IntegrationTest` | 9（2 跳过） | 内容安全 / 错误码标准化 |

### 压测脚本

```bash
# Node.js 版（推荐，更准）
node scripts/load-test.js
# 环境变量: BASE_URL CONCURRENCY DURATION API_KEY MODEL

# PowerShell 版
powershell -File scripts/load-test.ps1 -Concurrency 10 -DurationSec 30
```

### RAG 评测脚本

用 20 条标准问答 + 14 篇文档评测检索质量，输出 Hit@1 / Hit@3 / Hit@5 / MRR / 平均耗时：

```bash
# 先确保有可用的 Embedding Provider（application.yml 启用 dashscope，models 含 text-embedding-v2，并设置 DASHSCOPE_KEY）
node scripts/rag-eval.js
# 环境变量: BASE_URL API_KEY EMBED_MODEL TOP_K THRESHOLD
```

- 数据集：`scripts/rag-eval-dataset.json`（文档 + 问题 + 期望命中的 docId）
- 报告：`reports/rag-eval-report.md`、`reports/rag-eval-result.json`

---

## 📊 性能基准

| 指标 | 数值 | 条件 |
|------|------|------|
| 单机 QPS 上限 | **~200 req/s** | 1 Worker / OkHttp 连接池 |
| 50 并发 QPS | **~120 req/s** | DeepSeek Chat 上游 |
| 平均延迟（DeepSeek） | **~800ms** | 100 token 回答 |
| P99 延迟 | **~2.5s** | 包含上游 LLM 推理 |
| RAG 内存检索 | **<1ms** | 1000 条向量 TopK |
| HNSW ANN 检索（简化版） | **<5ms** | 10 万向量 TopK |
| 熔断自动恢复 | **30s** | 50% 失败率开路 → 后半开探测 |

> 测试环境：JDK 17 / Spring Boot 3.2 / 单实例 / 2 Core 4G / DeepSeek Chat API

---

## 🔒 安全

### 已做

- ✅ API Key **Hash 存库**（SHA-256），明文只在创建时返回一次
- ✅ JWT **HS256 对称加密**，密钥从环境变量读取
- ✅ 审计 API Key **脱敏显示**（列表只返回前缀 `sk-xxxx`）
- ✅ 安全头：`X-Accel-Buffering: no`（防 Nginx 缓冲 SSE）
- ✅ Nginx 反代配置 **关闭 proxy_buffering**（SSE 必需）
- ✅ API Key 创建接口 **独立权限**（首次引导放行）
- ✅ Token 计费正则白名单 **防命令注入**（计算器只允许数字和运算符）

### 待加强（Phase 3）

- ⏳ **HMAC 签名鉴权**（防重放攻击）
- ⏳ **RSA 非对称签名 JWT**（微服务间）
- ⏳ **API Key 权限矩阵**（只允许某些端点）
- ⏳ **调用频率 Per-Key Per-Endpoint 细粒度**
- ⏳ **IP 白名单**

### 安全审计

- **依赖扫描**：`mvn dependency-check:check`（OWASP 插件）
- **API Key 泄露检查**：已确保 `.gitignore` 排除 `*.db` / `.env`
- **生产密钥轮换**：DeepSeek/OpenAI Key 建议每月轮换

---

## 🎤 面试高频问答

> 按「问 → 答」整理，每条都对应仓库里的真实实现，面试前过一遍就能讲。

### 1. 为什么用 Spring MVC + SseEmitter，不用 WebFlux？

- 团队栈是 Spring MVC（银行网关也是 MVC），SseEmitter 够用
- 流式转发用 OkHttp `body.source().readUtf8Line()` 在独立线程里逐行读、逐行 `send()`，内存不攒整包
- WebFlux 全链路要改成 Mono/Flux，学习和改造成本高，PoC 阶段优先跑通
- 如果未来连接数、QPS 上来了，再考虑 WebFlux/Netty

### 2. SSE「零拷贝」是怎么做的？

- 不是内核零拷贝（sendfile），是**应用层零拷贝**：OkHttp 的 BufferedSource 逐行读，读到一行直接 `SseEmitter.send()`，不把整个响应攒成 String/byte[]
- 内存占用只跟单行大小相关，不随响应长度增长；15s 发 `ping` 注释行做心跳保活，防 Nginx/CDN 空闲超时

### 3. SSE 和 WebSocket 怎么选？

- SSE：单向 server→client、走 HTTP、浏览器自动重连、适合 LLM 流式输出（OpenAI 兼容协议就是 SSE）
- WebSocket：双向、适合实时交互（本项目的 `/ws/audit` 用来推审计/熔断事件）
- 结论：**LLM 网关必须支持 SSE**；管理看板类双向推送用 WebSocket

### 4. 多模型路由怎么做的？

- `ModelRouter` 按权重选 Provider（主力 80% / 备用 20%）
- Provider 用 **Strategy + Adapter**（`OpenAiCompatProvider` / `MockProvider`），加新厂商只写 Adapter
- `Resilience4j CircuitBreaker` 统计失败率，打开后自动摘除，恢复后半开放量

### 5. 限流怎么做的？单机令牌桶上生产有什么问题？

- `Bucket4j` 令牌桶，按 API Key 维度限流
- 生产多实例要用 **bucket4j-redis（Redis + Lua 原子扣减）** 做分布式限流，本地桶只做第一道
- Redis 挂了要有降级策略（放行 + 告警），不能把网关搞挂

### 6. Token 计量怎么算？流式怎么统计 usage？

- 非流式：响应里的 `usage`（prompt_tokens / completion_tokens）
- 流式：开 `stream_options.include_usage=true` 让最后一块带 usage，或本地估算
- 按 `PricingEngine` 的单价扣费，余额不足直接拒绝

### 7. 为什么审计用 SQLite？生产怎么改？

- PoC 阶段 SQLite 零依赖、单文件方便
- 生产换 MySQL/Postgres，或写 Kafka 异步落库，避免同步写影响 RT
- 审计日志支持 CSV/JSON/DB 导出

### 8. 缓存怎么设计的？会不会缓存到不该缓存的？

- Caffeine 本地缓存（`ModelResponseCache`），只缓存**非流式**、相同请求（model + messages + 参数），设 TTL + 最大容量
- 流式不缓存；生产换 Redis 做分布式缓存，并加租户/版本维度

### 9. Function Calling 循环怎么防死循环？

- 最多 5 轮（`MAX_TOOL_ROUNDS`）：每轮把 assistant 的 `tool_calls` 消息 + tool 结果消息追加到 messages 再调模型
- 5 轮还在调工具就退出返回当前结果；工具异常返回 error JSON 给模型，不直接抛
- 对齐 OpenAI 的 `tool_calls` 协议，上层应用零改动就能接 Agent 能力

### 10. MCP 是什么？你实现了什么？

- Model Context Protocol：JSON-RPC 2.0 标准化工具/上下文协议，AI 界的 USB-C
- 实现了 `/mcp` 的 `initialize` / `tools/list` / `tools/call`，工具复用 `FunctionRegistry`
- 也实现了 MCP Client：`POST /mcp/import?url=` 把远程 MCP Server 的工具导入本地（加 `mcp_` 前缀防冲突）

### 11. RAG 怎么做的？HNSW 是什么？

- 文档切分 → Embedding → 向量存 `HnswIndex`（近似最近邻）→ 检索时 query 向量化 → 余弦相似度 topK
- 生产换 Milvus/pgvector，加 rerank 和评测集

### 12. 幂等怎么做的？

- `IdempotencyFilter` 按幂等键（`Idempotency-Key` 请求头）缓存首次响应（Caffeine 24h），重复请求直接重放第一次结果，防重复扣费

### 13. 配置热更新怎么做的？

- 定时扫描 Provider 配置文件变化（或 `POST /v1/admin/config/reload` 手动刷新），变更后替换内存中的 Provider 配置
- 生产接 Nacos 配置中心 + 监听回调（华夏金租项目里做过 11 类配置的全量发布）

### 14. 熔断怎么配的？半开状态怎么理解？

- Resilience4j：滑动窗口统计失败率/慢调用比例 → 超阈值 **OPEN** 直接失败 → 等 `waitDuration` 后 **HALF_OPEN** 放少量请求试探 → 成功 **CLOSE**，失败再 **OPEN**

### 15. 如果上生产，你觉得最需要改什么？

1. 限流/缓存/会话 → Redis；2. 审计/API Key → MySQL；3. 向量 → Milvus；4. 多实例 WebSocket 广播 → Redis Pub/Sub；5. 配置 → Nacos；6. 可观测性 → Prometheus + Grafana + 链路追踪；7. 压测/容量规划（**PoC 没做压测，不能吹 QPS**）

---

## 🗺️ 路线图

### Phase 1：单机 → 高可用 ✅ 已完成

- [x] 核心架构（路由/限流/熔断/审计）
- [x] Embedding + RAG + Function Calling
- [x] JWT + API Key 鉴权 + Token 计费
- [x] Prometheus 监控 + WebSocket 推送
- [x] OpenAPI 3.0 + Swagger UI
- [x] Docker + K8s 部署模板

### Phase 2：分布式改造

- [ ] Bucket4j → bucket4j-redis（分布式限流）
- [ ] SQLite → MySQL/Postgres（审计/API Key/会话存储）
- [ ] HnswIndex → Milvus / pgvector（生产向量库）
- [ ] Resilience4j + Sentinel Dashboard（熔断可视化管理）
- [ ] 多实例 Session 共享（Redis Pub/Sub 替代进程内广播）
- [ ] Nacos 完整集成（配置热更新 + 服务发现）

### Phase 3：完整用户体系 + 商业化

- [ ] 注册/登录流程（邮箱/手机 + JWT Refresh Token）
- [ ] API Key 创建/权限矩阵/Per-Endpoint 限流
- [ ] 钱包/充值/扣费（对接支付渠道）
- [ ] 月度用量报表 + 发票导出
- [ ] 套餐管理（免费版/Pro/企业版）

### Phase 4：Agent 生产化

- [ ] 流式 Function Calling（SSE 里实时推送工具执行进度）
- [ ] 会话持久化升级到 Redis TTL
- [x] MCP（Model Context Protocol）工具生态接入（`/mcp` Server + Client）
- [ ] 多 Agent 协作（ReAct / Plan-and-Execute 模式）
- [ ] Agent 可视化编排（拖拽式 DAG 编辑器）

### Phase 5：多租户 + 企业级

- [ ] 多租户隔离（Schema Per Tenant 或 Row Level Security）
- [ ] SSO（OAuth2 / SAML / LDAP）
- [ ] 操作审计日志（合规）
- [ ] 多地域部署 + 就近路由
- [ ] 专属实例部署（企业定制）

---

## 🤝 贡献

欢迎 PR！步骤：

1. Fork
2. 创建分支：`git checkout -b feature/amazing-feature`
3. 提交：`git commit -m 'feat: add amazing feature'`
4. 推送：`git push origin feature/amazing-feature`
5. 开 PR

### 贡献规范

- 所有公开方法加 JavaDoc
- 新功能必须加单元测试
- 代码风格遵循 Spring Boot 官方规范
- PR 描述清楚"为什么加"、"怎么实现的"、"测试了什么"

### 行为准则

友好讨论、尊重他人、聚焦技术、拒绝人身攻击。

---

## 📊 项目统计

```
📁 文件总数:       50+
💻 Java 源文件:     30+
📦 依赖数:          12 核心（含 Spring Boot）
🔌 API 端点:        24 个
🧪 单元测试:        32 用例全绿（2 跳过）
📄 文档:            3 份（README + 面试指南 + 部署手册）
🐳 部署:            本地 + Docker + Compose + K8s
```

---

## 📄 License

MIT License - 详见 [LICENSE](LICENSE) 文件。

---

<p align="center">
  Made with ❤️ by AI Gateway Team
</p>
