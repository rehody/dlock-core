package io.github.rehody.dlock

import io.github.rehody.dlock.configs.LockNamespace
import java.time.Duration

interface LockExecutor {

    fun <T> withLock(
        namespace: LockNamespace,
        key: String,
        action: () -> T
    ): T

    suspend fun <T> withLock(
        namespace: LockNamespace,
        key: String,
        action: suspend () -> T
    ): T

    fun <T> withLock(
        namespace: LockNamespace,
        key: String,
        waitTime: Duration,
        leaseTime: Duration?,
        action: () -> T
    ): T
}
