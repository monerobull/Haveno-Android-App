package haveno.mobile.app.session

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import haveno.mobile.app.HavenoApplication
import haveno.mobile.app.data.Mode
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.minutes

/** With Haveno on a computer nothing of ours runs in the background, so look for news every quarter of an hour. */
class SyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val graph = (applicationContext as HavenoApplication).hub.graph ?: return Result.success()
        if (graph.settings.now.mode == Mode.Remote) graph.session.checkOnce(8.minutes)
        return Result.success() // the next round comes by itself
    }

    companion object {
        fun schedule(context: Context, on: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!on) { work.cancelUniqueWork(NAME); return }
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build())
        }
        private const val NAME = "remote-check"
    }
}
