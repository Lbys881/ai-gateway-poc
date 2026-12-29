package com.example.aigateway.service.queue;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.*;

/**
 * 请求优先级队列 + 超时自动取消
 *
 * 面试话术:
 * "AI 场景特殊——用户同时发来 10 个请求，聊天要秒回，文档分析可以等。
 *  我这个实现用 PriorityBlockingQueue，按优先级分 3 级：
 *  - HIGH：/v1/chat/completions 前台实时请求（P1）
 *  - NORMAL：/v1/agent/chat 多轮对话（P2）
 *  - LOW：/v1/rag/ingest 批量入库（P3）
 *  每个请求带 SLA 超时时间，超过自动取消释放 Worker。
 *  生产接 Disruptor 或 Pulsar/RabbitMQ 做消息队列削峰。"
 */
@Slf4j
@Component
public class PriorityRequestQueue {

    public enum Priority { HIGH, NORMAL, LOW }

    private static final int MAX_QUEUE_SIZE = 10000;
    private static final int DEFAULT_TIMEOUT_MS = 30_000;

    private final PriorityBlockingQueue<QueuedRequest> queue = new PriorityBlockingQueue<>();
    private final Semaphore permits;  // 控制并发 Worker 数
    /** 全局共享的超时调度器，避免每次 submit 都新建线程池 */
    private final ScheduledExecutorService timeoutScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "request-queue-timeout");
        t.setDaemon(true);
        return t;
    });

    public PriorityRequestQueue() {
        this.permits = new Semaphore(20);  // 20 个 Worker
    }

    @PreDestroy
    public void shutdown() {
        timeoutScheduler.shutdownNow();
    }

    /** 提交请求到队列 */
    public CompletableFuture<QueuedRequest> submit(Priority priority, String endpoint) {
        if (queue.size() >= MAX_QUEUE_SIZE) {
            log.warn("[queue] overflow, rejecting");
            CompletableFuture<QueuedRequest> f = new CompletableFuture<>();
            f.completeExceptionally(new IllegalStateException("queue full"));
            return f;
        }

        QueuedRequest req = new QueuedRequest(UUID.randomUUID().toString(),
                priority, endpoint, DEFAULT_TIMEOUT_MS);
        CompletableFuture<QueuedRequest> future = new CompletableFuture<>();

        // 超时自动取消
        timeoutScheduler.schedule(() -> {
            if (!future.isDone()) {
                future.completeExceptionally(new TimeoutException("request timeout"));
                log.warn("[queue] request timeout: id={}", req.id);
            }
        }, DEFAULT_TIMEOUT_MS, TimeUnit.MILLISECONDS);

        queue.offer(req);
        return future;
    }

    /** 取一个请求（Worker 调用）；队列为空时归还 permit，避免名额泄漏 */
    public QueuedRequest poll() throws InterruptedException {
        if (!permits.tryAcquire(5, TimeUnit.SECONDS)) {
            return null;
        }
        QueuedRequest req = queue.poll();
        if (req == null) {
            permits.release();
            return null;
        }
        return req;
    }

    /** 队列状态 */
    public Map<String, Object> status() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("queueSize", queue.size());
        result.put("permitsAvailable", permits.availablePermits());
        result.put("permitsTotal", 20);
        result.put("maxQueueSize", MAX_QUEUE_SIZE);

        // 按优先级统计
        Map<String, Integer> byPriority = new LinkedHashMap<>();
        for (Priority p : Priority.values()) byPriority.put(p.name(), 0);
        for (QueuedRequest req : queue) {
            byPriority.merge(req.priority.name(), 1, Integer::sum);
        }
        result.put("byPriority", byPriority);

        return result;
    }

    public record QueuedRequest(String id, Priority priority, String endpoint, long timeoutMs,
                                long enqueueTime) implements Comparable<QueuedRequest> {
        public QueuedRequest(String id, Priority priority, String endpoint, long timeoutMs) {
            this(id, priority, endpoint, timeoutMs, System.currentTimeMillis());
        }

        @Override
        public int compareTo(QueuedRequest o) {
            int p = this.priority.compareTo(o.priority);
            if (p != 0) return p;
            return Long.compare(this.enqueueTime, o.enqueueTime);  // FIFO within same priority
        }
    }
}
