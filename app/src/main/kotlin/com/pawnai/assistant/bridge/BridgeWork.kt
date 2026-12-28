package com.pawnai.assistant.bridge

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pawnai.assistant.pawn
import com.pawnai.assistant.phonebridge.PhoneBridgeException
import java.util.concurrent.TimeUnit

/** Drains the outbox to pawn-server. Transient failures retry with exponential backoff. */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.pawn
        app.alerts.sync(minAgeMs = 60_000)
        return try {
            app.bridge.upload()
            Result.success()
        } catch (e: PhoneBridgeException) {
            if (e.transient && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
        }
    }

    companion object { const val MAX_ATTEMPTS = 8 }
}

/** Runs the live-tool commands waiting on the server (woken by UnifiedPush). */
class CommandWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val bridge = applicationContext.pawn.bridge
        return try {
            bridge.drainCommands()
            Result.success()
        } catch (e: PhoneBridgeException) {
            // Commands live 45 s: retry only quickly and briefly.
            if (e.transient && runAttemptCount < 2) Result.retry() else Result.failure()
        }
    }
}

object BridgeWork {
    private const val PERIODIC = "bridge-upload-periodic"
    private const val NOW = "bridge-upload-now"
    private const val COMMANDS = "bridge-commands"
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Every 15 minutes (WorkManager's minimum) while the bridge is on. */
    fun schedule(context: Context) {
        val req = PeriodicWorkRequestBuilder<UploadWorker>(15, TimeUnit.MINUTES)
            .setConstraints(online)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, req)
    }

    /** Right away (new SMS / call, "Send now", a category change). Expedited when quota allows. */
    fun now(context: Context, delaySeconds: Long = 0) {
        val req = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(online)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .apply {
                if (delaySeconds > 0) setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                else setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
    }

    /** A push said "cmd": fetch and run commands right away. Appended so a running drain finishes first. */
    fun commands(context: Context) {
        val req = OneTimeWorkRequestBuilder<CommandWorker>()
            .setConstraints(online)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(COMMANDS, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
    }

    fun cancel(context: Context) {
        WorkManager.getInstance(context).apply { cancelUniqueWork(PERIODIC); cancelUniqueWork(NOW) }
    }
}
