package com.planet.evolution.config;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

import org.springframework.stereotype.Component;

/** 统一的世界状态读写锁（公平模式，防止写饥饿；严禁读锁升级写锁）。 */
@Component
public class WorldStateLock {

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    public <T> T withReadLock(Supplier<T> action) {
        lock.readLock().lock();
        try { return action.get(); } finally { lock.readLock().unlock(); }
    }

    public void withReadLock(Runnable action) {
        lock.readLock().lock();
        try { action.run(); } finally { lock.readLock().unlock(); }
    }

    public <T> T withWriteLock(Supplier<T> action) {
        lock.writeLock().lock();
        try { return action.get(); } finally { lock.writeLock().unlock(); }
    }

    public void withWriteLock(Runnable action) {
        lock.writeLock().lock();
        try { action.run(); } finally { lock.writeLock().unlock(); }
    }

    public boolean tryReadLock(long timeout, TimeUnit unit) throws InterruptedException {
        return lock.readLock().tryLock(timeout, unit);
    }

    public void unlockRead() { lock.readLock().unlock(); }

    public boolean tryWriteLock(long timeout, TimeUnit unit) throws InterruptedException {
        return lock.writeLock().tryLock(timeout, unit);
    }

    public void unlockWrite() { lock.writeLock().unlock(); }

    public boolean tryAcquireRead(long waitMs, long retryMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + waitMs;
        do { if (tryReadLock(retryMs, TimeUnit.MILLISECONDS)) return true; }
        while (System.currentTimeMillis() < deadline);
        return false;
    }

    public boolean tryAcquireWrite(long waitMs, long retryMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + waitMs;
        do { if (tryWriteLock(retryMs, TimeUnit.MILLISECONDS)) return true; }
        while (System.currentTimeMillis() < deadline);
        return false;
    }
}
