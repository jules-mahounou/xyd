package tech.xydhub.xyd.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

/**
 * Image dans l'image (fenêtre Android hors de l'app).
 * Le lecteur tient ces infos à jour ; l'activité s'en sert quand l'utilisateur quitte l'app.
 */
object Pip {
    const val ACTION_TOGGLE = "tech.xydhub.xyd.PIP_TOGGLE"

    /** L'activité est actuellement réduite en fenêtre Android. */
    val active = MutableStateFlow(false)

    /** Une vidéo est en cours de lecture (sinon, quitter l'app ne crée pas de fenêtre). */
    @Volatile var playing = false
    @Volatile var aspect = 16f / 9f

    fun params(act: Activity): PictureInPictureParams {
        val r = aspect.coerceIn(0.42f, 2.38f)
        val toggle = RemoteAction(
            Icon.createWithResource(act, if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play),
            if (playing) "Pause" else "Lecture", if (playing) "Pause" else "Lecture",
            PendingIntent.getBroadcast(
                act, 1, Intent(ACTION_TOGGLE).setPackage(act.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        val b = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((r * 1000).roundToInt(), 1000))
            .setActions(listOf(toggle))
        if (Build.VERSION.SDK_INT >= 31) b.setAutoEnterEnabled(playing).setSeamlessResizeEnabled(true)
        return b.build()
    }

    /** À appeler quand la lecture démarre / s'arrête ou que le format change. */
    fun update(act: Activity) {
        runCatching { act.setPictureInPictureParams(params(act)) }
    }

    /** Android < 12 : entrée manuelle quand l'utilisateur quitte l'app (bouton Accueil). */
    fun enter(act: Activity) {
        if (playing && !active.value) runCatching { act.enterPictureInPictureMode(params(act)) }
    }
}
