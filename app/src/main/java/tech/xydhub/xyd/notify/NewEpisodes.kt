package tech.xydhub.xyd.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import tech.xydhub.xyd.MainActivity
import tech.xydhub.xyd.R
import tech.xydhub.xyd.data.Repo

/**
 * Notification « Nouvel épisode » sans Firebase : Android réveille l'app environ toutes les 6 h
 * (avec internet, même app fermée) ; elle demande à Supabase les épisodes des séries commencées
 * et prévient pour chaque épisode ajouté depuis, une seule fois.
 */
object NewEpisodes {
    private const val JOB_ID = 4807
    private const val CHANNEL = "new_episodes"

    /** Programme (ou annule) la vérification périodique selon le réglage. Sans effet si déjà programmée. */
    fun schedule(ctx: Context) {
        val js = ctx.getSystemService(JobScheduler::class.java) ?: return
        if (!Repo.episodeAlerts.value) { js.cancel(JOB_ID); return }
        if (js.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(ctx, NewEpisodesJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(6 * 60 * 60 * 1000L, 60 * 60 * 1000L)
            .setPersisted(true) // survit au redémarrage du téléphone
            .build()
        runCatching { js.schedule(job) }
    }

    fun notify(ctx: Context, a: Repo.EpisodeAlert) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Nouveaux épisodes", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(
            ctx, a.titleId.hashCode(),
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_xyd)
            .setContentTitle(if (a.count == 1) "Nouvel épisode de ${a.series}" else "${a.count} nouveaux épisodes de ${a.series}")
            .setContentText(if (a.count == 1) a.label else "Dont ${a.label}")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_RECOMMENDATION)
            .build()
        runCatching { nm.notify(a.titleId.hashCode(), n) }
    }
}

class NewEpisodesJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        work = scope.launch {
            val ok = runCatching {
                Repo.pendingEpisodeAlerts().forEach { NewEpisodes.notify(applicationContext, it) }
            }.isSuccess
            jobFinished(params, !ok) // échec réseau : Android réessaie plus tard
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        work?.cancel()
        return true
    }
}
