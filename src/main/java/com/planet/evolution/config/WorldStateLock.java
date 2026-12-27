package com.planet.evolution.config;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

/**
 * 统一的世界状态读写锁（公平模式，防止写饥饿）。
 *
 * <p>约定：
 * <ul>
 *   <li>纯查询 / 快照（世界状态、区域、科技树、存档快照）使用读锁；</li>
 *   <li>所有状态变更（tick、研究、跳过时代、重置世界、指令落地、存档恢复）使用写锁；</li>
 *   <li>严禁在持有读锁时尝试获取写锁（会导致死锁）；</li>
 *   <li>持有写锁时允许重入写锁，也允许同线程降级获取读锁。</li>
 * </ul>
 */
@Component
public class WorldStateLock {

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    /** 在读锁保护下执行有返回值的只读操作。 */
    public <T> T withReadLock(Supplier<T> action) {
        lock.readLock().lock();
        try {
            return action.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** 在读锁保护下执行无返回值的只读操作。 */
    public void withReadLock(Runnable action) {
        lock.readLock().lock();
        try {
            action.run();
        } finally {
            lock.readLock().unlock();
        }
    }

    /** 在写锁保护下执行有返回值的状态变更操作。 */
    public <T> T withWriteLock(Supplier<T> action) {
        lock.writeLock().lock();
        try {
            return action.get();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** 在写锁保护下执行无返回值的状态变更操作。 */
    public void withWriteLock(Runnable action) {
        lock.writeLock().lock();
        try {
            action.run();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** 在指定超时内尝试获取读锁。 */
    public boolean tryReadLock(long timeout, TimeUnit unit) throws InterruptedException {
        return lock.readLock().tryLock(timeout, unit);
    }

    /** 释放读锁。 */
    public void unlockRead() {
        lock.readLock().unlock();
    }

    /** 在指定超时内尝试获取写锁。 */
    public boolean tryWriteLock(long timeout, TimeUnit unit) throws InterruptedException {
        return lock.writeLock().tryLock(timeout, unit);
    }

    /** 释放写锁。 */
    public void unlockWrite() {
        lock.writeLock().unlock();
    }
}
