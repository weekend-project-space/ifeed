package org.bitmagic.ifeed.infrastructure.util;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * @author yangrd
 * @date 2025/11/10
 **/
@Slf4j
public final class TaskUtils {

    private TaskUtils() {
    }

    /**
     * 带超时控制的批量任务执行
     * <p>
     * 功能：
     * 1. 提交任务并收集 Future
     * 2. 指定超时后仅取消本批任务，并移除本批已取消的排队任务
     * 3. 自动清理超时监控线程
     *
     * @param executor 线程池
     * @param tasks    任务列表（每个任务是一个 Runnable）
     * @param timeout  超时时间
     * @param unit     时间单位
     * @param latch    任务计数器（用于等待）
     * @param success  成功计数器
     * @param failed   失败计数器
     * @return 所有 Future 列表
     */
    public static List<Future<?>> executeWithTimeout(
            ExecutorService executor,
            List<Runnable> tasks,
            long timeout,
            TimeUnit unit,
            CountDownLatch latch,
            AtomicInteger success,
            AtomicInteger failed) {

        if (timeout <= 0) {
            throw new IllegalArgumentException("Batch timeout must be positive");
        }
        if (tasks.isEmpty()) return List.of();

        ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(
                r -> {
                    Thread t = new Thread(r, "timeout-watcher-" + System.nanoTime());
                    t.setDaemon(true);
                    return t;
                }
        );
        AtomicInteger remaining = new AtomicInteger(tasks.size());
        List<FutureTask<Void>> futures = new ArrayList<>(tasks.size());
        for (Runnable task : tasks) {
            futures.add(new FutureTask<Void>(task, null) {
                @Override
                protected void done() {
                    try {
                        get();
                        success.incrementAndGet();
                    } catch (CancellationException e) {
                        failed.incrementAndGet();
                    } catch (ExecutionException e) {
                        failed.incrementAndGet();
                        log.error("Task execution failed", e.getCause());
                    } catch (InterruptedException e) {
                        failed.incrementAndGet();
                        Thread.currentThread().interrupt();
                    } finally {
                        latch.countDown();
                        if (remaining.decrementAndGet() == 0) watcher.shutdownNow();
                    }
                }
            });
        }

        watcher.schedule(() -> {
            log.warn("Task batch TIMEOUT after {} {}. Cancelling batch tasks...", timeout, unit);
            futures.forEach(f -> f.cancel(true));
            if (executor instanceof ThreadPoolExecutor pool) {
                futures.forEach(pool::remove);
            }
        }, timeout, unit);

        try {
            futures.forEach(executor::execute);
        } catch (RuntimeException e) {
            futures.forEach(future -> future.cancel(true));
            watcher.shutdownNow();
            throw e;
        }
        return List.copyOf(futures);
    }
}
