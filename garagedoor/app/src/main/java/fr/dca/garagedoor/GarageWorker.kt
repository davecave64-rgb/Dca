package fr.dca.garagedoor

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Relit l'état de la porte toutes les 15 min, appli fermée, pour compléter le journal. */
class GarageWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val prefs = Prefs(applicationContext)
        prefs.garage?.let { d ->
            runCatching { MerossClient(prefs).isOn(d) }
            runCatching { MerossCloud.disconnect() }
        }
        return Result.success()
    }

    companion object {
        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<GarageWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork("garage_state", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
