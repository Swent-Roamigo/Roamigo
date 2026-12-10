// AI assistance was used for implementation support.
package com.swent.roamigo

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** How long one emulator operation may take before the test fails instead of hanging. */
internal val EMULATOR_CALL_TIMEOUT: Duration = 30.seconds

/**
 * Runs an emulator operation from a test body and fails with a
 * [kotlinx.coroutines.TimeoutCancellationException] if it takes longer than [timeout]. An
 * unresponsive emulator then fails one test with a clear cause instead of holding up the whole CI
 * shard.
 */
internal fun <T> emulatorCall(
    timeout: Duration = EMULATOR_CALL_TIMEOUT,
    block: suspend CoroutineScope.() -> T,
): T = runBlocking { withTimeout(timeout, block) }
