package com.planet.evolution.ai;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import jakarta.annotation.PreDestroy;

/**
 * 双池隔离的 AI 执行器：
 * <ul>
 *   <li>高优先级玩家指令池（2 线程，有界队列 64）：绝不被后台编年史堵塞；</li>
 *   <li>低优先级背景叙事池（1 线程，有界队列 200，discard-oldest 策略）：过载时丢弃最旧背景叙事。</li>
 * </ul>
 */
@Component
public class NarrativeExecutor {

    private static final Logger log = LoggerFactory.getLogger(NarrativeExecutor.class);

    private static final int COMMAND_QUEUE_CAPACITY = 64;
    private static final int BACKGROUND_QUEUE_CAPACITY = 200;

    private final ExecutorService commandPool = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(COMMAND_QUEUE_CAPACITY),
            runnable -> {
                Thread t = new Thread(runnable, "ai-command");
                t.setDaemon(true);
                return t;
            },
            (task, executor) -> log.warn("AI 指令池队列已满，拒绝一条任务"));

    private final ThreadPoolExecutor backgroundPool = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(BACKGROUND_QUEUE_CAPACITY),
            runnable -> {
                Thread t = new Thread(runnable, "ai-narration");
                t.setDaemon(true);
                return t;
            },
            (task, executor) -> {
                if (!executor.isShutdown()) {
                    executor.getQueue().poll();
                    log.debug("AI 叙事队列已满，丢弃最旧一条背景叙事并写入新任务");
                    executor.execute(task);
                }
            });

    /** 提交低优先级背景叙事任务（兼容旧调用），立即返回。 */
    public void submit(Runnable task) {
        if (task == null) {
            return;
        }
        try {
            backgroundPool.execute(task);
        } catch (RejectedExecutionException e) {
            log.warn("后台叙事任务提交被拒：{}", e.getMessage());
        }
    }

    /** 提交高优先级玩家指令任务。 */
    public void submitCommand(Runnable task) {
        if (task == null) {
            return;
        }
        commandPool.execute(task);
    }

    /** 提交高优先级玩家指令任务并返回 Future。 */
    public <T> Future<T> submitCommand(Callable<T> task) {
        return commandPool.submit(task);
    }

    @PreDestroy
    public void shutdown() {
        commandPool.shutdown();
        backgroundPool.shutdown();
    }
}
