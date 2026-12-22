# AI Gateway 完整部署手册

## 目录
1. [部署架构](#1-部署架构)
2. [本地开发部署](#2-本地开发部署)
3. [Docker 单机部署](#3-docker-单机部署)
4. [Docker Compose 部署（含 Prometheus）](#4-docker-compose-部署含-prometheus)
5. [Kubernetes 生产部署](#5-kubernetes-生产部署)
6. [Nginx 反向代理配置](#6-nginx-反向代理配置)
7. [运维操作清单](#7-运维操作清单)
8. [常见问题排查](#8-常见问题排查)

---

## 1. 部署架构

```
                    ┌──────────────┐
                    │   Prometheus  │  ← 监控指标抓取
                    │   Grafana     │  ← 可视化大盘
                    └──────┬───────┘
                           │ scrape /metrics
                           ▼
┌─────────┐    HTTPS     ┌──────────┐    HTTP       ┌──────────────────┐
│  Client │ ───────────▶ │  Nginx   │ ─────────────▶ │  AI Gateway (×N)  │
│ (App)   │              │ (反向代理)│               │  Spring Boot 8080 │
└─────────┘              └──────────┘               └───────┬──────────┘
                                                              │
                                              ┌───────────────┼───────────────┐
                                              ▼               ▼               ▼
                                        DeepSeek      OpenAI      通义/百炼
```

---

## 2. 本地开发部署

### 2.1 环境要求

| 组件 | 版本要求 | 验证命令 |
|------|---------|---------|
| JDK | 17+ | `java -version` |
| Maven | 3.9+ | `mvn -version` |
| Git | 2.x | `git --version` |

### 2.2 步骤

```powershell
# 1. Clone
git clone https://github.com/YOUR_USER/ai-gateway-poc.git
cd ai-gateway-poc

# 2. 配置环境变量（必需）
$env:DEEPSEEK_KEY = "sk-your-deepseek-key"
# 可选
$env:OPENAI_KEY = "sk-your-openai-key"

# 3. 编译
mvn clean package -DskipTests

# 4. 启动
mvn spring-boot:run
# 或
java -jar target/ai-gateway-poc-0.1.0.jar

# 5. 验证
curl.exe http://localhost:8080/v1/admin/overview
# 浏览器打开
# http://localhost:8080/admin.html   (看板)
# http://localhost:8080/test.html    (测试页)
# http://localhost:8080/actuator/prometheus  (Prometheus 指标)
```

### 2.3 健康检查

```powershell
# 健康端点
curl.exe http://localhost:8080/actuator/health
# 期望: {"status":"UP"}

# 看板 overview 端点
curl.exe http://localhost:8080/v1/admin/overview

# API Key 列表
curl.exe http://localhost:8080/v1/admin/apikeys -H "Authorization: Bearer sk-default"
```

---

## 3. Docker 单机部署

### 3.1 步骤

```powershell
# 1. 构建镜像
docker build -t ai-gateway-poc:latest .

# 2. 创建数据目录（SQLite 持久化）
New-Item -ItemType Directory -Force data

# 3. 运行
docker run -d `
  --name ai-gateway `
  -p 8080:8080 `
  -e DEEPSEEK_KEY="sk-xxx" `
  -e JAVA_OPTS="-Xms512m -Xmx1024m" `
  -v ${PWD}/data:/app/data `
  --restart unless-stopped `
  ai-gateway-poc:latest

# 4. 查看日志
docker logs -f ai-gateway

# 5. 查看状态
docker inspect ai-gateway --format='{{.State.Health.Status}}'
```

### 3.2 环境变量

| 变量 | 必填 | 默认值 | 说明 |
|------|------|--------|------|
| DEEPSEEK_KEY | ✅ | - | DeepSeek API Key |
| OPENAI_KEY | ❌ | 空 | OpenAI 兼容端点 Key |
| DASHSCOPE_KEY | ❌ | 空 | 通义 DashScope Key |
| JAVA_OPTS | ❌ | -Xms256m -Xmx512m | JVM 参数 |
| AUDIT_SQLITE_PATH | ❌ | data/audit.db | SQLite 文件路径 |
| RATELIMIT_DEFAULT_QPS | ❌ | 10 | 默认限流 QPS |

---

## 4. Docker Compose 部署（含 Prometheus）

### 4.1 默认启动（仅 Gateway）

```powershell
$env:DEEPSEEK_KEY = "sk-xxx"
docker-compose up -d
```

### 4.2 含监控（Prometheus + Grafana）

```yaml
# docker-compose.yml 里取消 monitoring profile 的注释
prometheus:
  image: prom/prometheus:latest
  ports: ["9090:9090"]
  profiles:
    - monitoring
```

```powershell
docker-compose --profile monitoring up -d
# Prometheus: http://localhost:9090
# Gateway 指标: http://localhost:8080/actuator/prometheus
```

### 4.3 Prometheus 配置样例

```yaml
# prometheus.yml
scrape_configs:
  - job_name: 'ai-gateway'
    metrics_path: '/actuator/prometheus'
    static_configs:
      - targets: ['ai-gateway-poc:8080']
    scrape_interval: 15s
```

---

## 5. Kubernetes 生产部署

### 5.1 Deployment 模板

```yaml
# k8s-deployment.yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: ai-gateway
  labels:
    app: ai-gateway
spec:
  replicas: 3
  selector:
    matchLabels:
      app: ai-gateway
  template:
    metadata:
      labels:
        app: ai-gateway
    spec:
      containers:
      - name: ai-gateway
        image: your-registry/ai-gateway-poc:latest
        ports:
        - containerPort: 8080
        env:
        - name: DEEPSEEK_KEY
          valueFrom:
            secretKeyRef:
              name: ai-gateway-secrets
              key: deepseek-key
        - name: JAVA_OPTS
          value: "-Xms512m -Xmx1024m -XX:+UseG1GC"
        resources:
          requests:
            memory: "512Mi"
            cpu: "500m"
          limits:
            memory: "2Gi"
            cpu: "2000m"
        livenessProbe:
          httpGet:
            path: /actuator/health
            port: 8080
          initialDelaySeconds: 30
          periodSeconds: 10
        readinessProbe:
          httpGet:
            path: /actuator/health
            port: 8080
          initialDelaySeconds: 15
          periodSeconds: 5
        volumeMounts:
        - name: data
          mountPath: /app/data
      volumes:
      - name: data
        persistentVolumeClaim:
          claimName: ai-gateway-data-pvc
---
apiVersion: v1
kind: Service
metadata:
  name: ai-gateway-svc
spec:
  selector:
    app: ai-gateway
  ports:
  - port: 8080
    targetPort: 8080
  type: ClusterIP
```

### 5.2 部署命令

```bash
kubectl create secret generic ai-gateway-secrets \
  --from-literal=deepseek-key=sk-xxx

kubectl apply -f k8s-deployment.yaml

kubectl rollout status deployment/ai-gateway
kubectl get pods -l app=ai-gateway
```

---

## 6. Nginx 反向代理配置

### 6.1 基础配置（含 SSE 支持）

```nginx
# nginx.conf
server {
    listen 443 ssl http2;
    server_name api.yourdomain.com;

    # SSL 配置
    ssl_certificate     /etc/nginx/certs/fullchain.pem;
    ssl_certificate_key /etc/nginx/certs/privkey.pem;

    # 反代 AI Gateway
    location / {
        proxy_pass http://ai-gateway-svc:8080;

        # 关键！SSE 支持
        proxy_buffering off;
        proxy_cache off;
        proxy_read_timeout 300s;      # AI 流式 5 分钟超时
        proxy_send_timeout 300s;
        chunked_transfer_encoding on;

        # 转发真实客户端 IP
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;

        # 防 Nginx 缓冲 SSE
        add_header X-Accel-Buffering no always;
    }

    # Prometheus 指标（可选 IP 白名单）
    location /actuator/prometheus {
        allow 10.0.0.0/8;
        deny all;
        proxy_pass http://ai-gateway-svc:8080;
    }

    # Gzip 压缩（API 响应）
    gzip on;
    gzip_types application/json;
    gzip_min_length 1024;
}
```

### 6.2 为什么要关 proxy_buffering

SSE 流式响应 Nginx 默认会缓冲——等上游完整响应后才转发。关掉 buffering 才能做到 chunk 级实时转发。

---

## 7. 运维操作清单

### 7.1 日常运维

| 任务 | 命令 |
|------|------|
| 查看实例日志 | `docker logs -f ai-gateway` |
| 查看健康状态 | `curl http://localhost:8080/actuator/health` |
| 查看熔断状态 | `curl http://localhost:8080/v1/admin/circuit-breakers` |
| 看板总览 | `curl http://localhost:8080/v1/admin/overview` |
| 限流 QPS 调整 | 改 application.yml 或 Nacos，重启服务 |
| 新增 Provider | 改 application.yml 的 ai.providers，重启服务 |
| API Key 管理 | POST/GET/PUT/DELETE `/v1/admin/apikeys` |
| 数据库备份 | 直接拷贝 `data/audit.db`（SQLite 单文件） |

### 7.2 升级步骤

```bash
# Docker 环境
docker pull your-registry/ai-gateway-poc:new-version
docker stop ai-gateway
docker rm ai-gateway
docker run -d --name ai-gateway ...   # 同之前的参数

# 零停机（K8s Rolling Update 自动处理）
kubectl set image deployment/ai-gateway \
  ai-gateway=your-registry/ai-gateway-poc:new-version
```

### 7.3 回滚步骤

```bash
# K8s 回滚上一版本
kubectl rollout undo deployment/ai-gateway
```

---

## 8. 常见问题排查

### Q1: 启动报错 SQLite locked

**原因**：多个进程同时写同一个 SQLite 文件。
**解决**：单机部署应该只有一个实例。K8s 多副本时 SQLite 会出问题——生产换 MySQL/Postgres。

### Q2: SSE 流中途断开

**排查**：
1. 检查 Nginx `proxy_read_timeout` 是否足够长（AI 流式可能 30-60 秒）
2. 检查网关日志 `[stream] heartbeat` 心跳线程是否正常
3. 检查客户端连接是否被中间代理切断

### Q3: 熔断一直是 OPEN 状态

**排查**：
1. 看熔断日志 `[circuitbreaker] provider=xxx OPEN`
2. 检查该 Provider 的 baseUrl 和 API Key 是否正确
3. 等 30 秒（默认 wait-duration）看是否进入 HALF_OPEN
4. HALF_OPEN 时打 5 个探测请求，看是否成功

### Q4: Token 计费不准

**排查**：
1. 看审计表 `SELECT * FROM call_log WHERE id = ?`
2. usage 字段是上游 Provider 返回的——如果上游没返回 usage，token 会是 0
3. 计费公式：`(prompt + completion) / 1000 * price_per_1k`

### Q5: Docker 容器健康检查一直失败

**排查**：
1. `docker logs ai-gateway` 看启动错误
2. `docker exec -it ai-gateway sh` 进入容器手动 `curl localhost:8080/actuator/health`
3. 常见原因：API Key 没配导致启动失败

### Q6: Prometheus 抓不到指标

**排查**：
1. 浏览器打开 `http://gateway:8080/actuator/prometheus` 看是否有内容
2. application.yml 是否加了 `management.endpoints.web.exposure.include`
3. Prometheus scrape_configs 的 target 和 metrics_path 配置是否正确

---

*部署手册版本：2026-12-21*
