package com.example.pocketdroid.runtime

import android.content.Context
import com.example.pocketdroid.LogStore

class AlpineDiagnostics(
    context: Context,
    private val executor: ProotExecutor = ProotExecutor(context),
) {
    suspend fun runSmokeTest(): Result<Int> {
        return try {
            LogStore.append(TAG, "Running Alpine smoke test under proot...", LogStore.Level.INFO)
            val exitCode = executor.execBlocking(
                tag = TAG,
                shellCommand = "uname -a && cat /etc/alpine-release && id && ls -la /",
            )
            val level = if (exitCode == 0) LogStore.Level.INFO else LogStore.Level.WARN
            LogStore.append(TAG, "Smoke test exited with code $exitCode", level)
            Result.success(exitCode)
        } catch (e: Exception) {
            LogStore.append(TAG, "Smoke test failed: ${e.message}", LogStore.Level.ERROR)
            Result.failure(e)
        }
    }

    companion object {
        private const val TAG = "AlpineTest"
    }
}
