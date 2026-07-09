package io.github.rehody.dlock

import io.github.rehody.dlock.configs.LockNamespace
import io.github.rehody.dlock.configs.LockProperties
import io.github.rehody.dlock.exceptions.LockConfigurationException
import io.github.rehody.dlock.exceptions.LockInterruptedException
import io.github.rehody.dlock.exceptions.LockTimeoutException
import kotlinx.coroutines.future.await
import org.redisson.api.RLock
import org.redisson.api.RedissonClient
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class RedissonLockExecutor(
    private val redissonClient: RedissonClient,
    private val properties: LockProperties
) : LockExecutor {

    private val coroutineLockIdGenerator = AtomicLong(100_000L)

    override fun <T> withLock(
        namespace: LockNamespace,
        key: String,
        action: () -> T
    ): T = withLock(
        namespace = namespace,
        key = key,
        waitTime = properties.defaultWaitTime,
        leaseTime = properties.defaultLeaseTime,
        action = action
    )

    override suspend fun <T> withLock(
        namespace: LockNamespace,
        key: String,
        action: suspend () -> T
    ): T {
        val lockKey = assembleLockKey(namespace, key)
        val lock = redissonClient.getLock(lockKey)
        val virtualThreadId = coroutineLockIdGenerator.incrementAndGet()

        val acquired = lock.tryLockAsync(
            properties.defaultWaitTime.toMillis(),
            properties.defaultLeaseTime?.toMillis() ?: -1L,
            TimeUnit.MILLISECONDS,
            virtualThreadId
        ).await()

        if (!acquired) {
            throw LockTimeoutException("Lock acquiring timeout for key '$lockKey'")
        }

        return try {
            action()
        } finally {
            lock.unlockAsync(virtualThreadId).await()
        }
    }

    override fun <T> withLock(
        namespace: LockNamespace,
        key: String,
        waitTime: Duration,
        leaseTime: Duration?,
        action: () -> T
    ): T {
        validateWaitTime(waitTime)
        validateLeaseTime(leaseTime)

        val lockKey = assembleLockKey(namespace, key)
        val lock = redissonClient.getLock(lockKey)

        if (!acquire(lock, lockKey, waitTime, leaseTime)) {
            throw LockTimeoutException("Lock acquiring timeout for key '$lockKey'")
        }

        return try {
            action()
        } finally {
            if (lock.isHeldByCurrentThread) {
                lock.unlock()
            }
        }
    }

    private fun acquire(
        lock: RLock,
        lockKey: String,
        waitTime: Duration,
        leaseTime: Duration?
    ): Boolean {
        return try {
            val waitMillis = waitTime.toMillis()
            if (leaseTime == null) {
                lock.tryLock(waitMillis, TimeUnit.MILLISECONDS)
            } else {
                lock.tryLock(waitMillis, leaseTime.toMillis(), TimeUnit.MILLISECONDS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw LockInterruptedException("Lock interrupted for key '$lockKey'")
        }
    }

    private fun validateWaitTime(waitTime: Duration) {
        requireLockConfig(!waitTime.isNegative) { "waitTime must not be negative" }
    }

    private fun validateLeaseTime(leaseTime: Duration?) {
        requireLockConfig(leaseTime == null || leaseTime.isPositive) { "leaseTime must be positive" }
    }

    private fun assembleLockKey(namespace: LockNamespace, key: String): String {
        val normalizedKey = key.trim()
        requireLockConfig(normalizedKey.isNotBlank()) { "Lock key must not be blank" }
        return "${properties.keyPrefix}:${namespace.value}:$normalizedKey"
    }

    private inline fun requireLockConfig(condition: Boolean, lazyMessage: () -> String) {
        if (!condition) {
            throw LockConfigurationException(lazyMessage())
        }
    }
}