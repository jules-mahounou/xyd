package tech.xydhub.xyd

import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tech.xydhub.xyd.data.Repo
import tech.xydhub.xyd.download.Downloads
import tech.xydhub.xyd.player.Pip
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import tech.xydhub.xyd.ui.HomeScreen
import tech.xydhub.xyd.ui.Images
import tech.xydhub.xyd.ui.PlayerScreen
import tech.xydhub.xyd.ui.UpdateGate
import tech.xydhub.xyd.ui.Xyd
import tech.xydhub.xyd.ui.XydTheme
import tech.xydhub.xyd.update.Updater

/** Une seule activité, deux écrans (Accueil / Lecteur), tout le reste en bottom sheets. */
class MainActivity : ComponentActivity() {
    private var watcher: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        Images.trim(this)
        setContent {
            XydTheme {
                var playing by rememberSaveable { mutableStateOf<String?>(null) }
                // Lecteur réduit en mini-fenêtre flottante au-dessus de l'accueil.
                var mini by rememberSaveable { mutableStateOf(false) }
                val inPip by Pip.active.collectAsStateWithLifecycle()
                // Surface : couleur de texte par défaut = blanc partout (sinon noir sur noir hors des sheets).
                Surface(Modifier.fillMaxSize(), color = Xyd.Black, contentColor = Xyd.Text) {
                Box(Modifier.fillMaxSize()) {
                    val current = playing
                    // L'accueil reste dessous pendant la mini-fenêtre (mais pas dans la fenêtre Android).
                    if (current == null || (mini && !inPip)) {
                        HomeScreen(onPlay = { playing = it; mini = false })
                    }
                    // Le lecteur garde la même place dans l'arbre : il continue de jouer en passant en mini-fenêtre.
                    if (current != null) {
                        BackHandler(enabled = !mini) { mini = true }
                        PlayerScreen(
                            mediaId = current,
                            mini = mini,
                            onPlay = { playing = it; mini = false },
                            onMinimize = { mini = true },
                            onExpand = { mini = false },
                            onClose = { playing = null; mini = false },
                        )
                    }
                    if (!inPip) UpdateGate()
                }
                }
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ entre seul en fenêtre (setAutoEnterEnabled) ; avant, on le fait ici.
        if (Build.VERSION.SDK_INT < 31) Pip.enter(this)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        Pip.active.value = isInPictureInPictureMode
    }

    override fun onStart() {
        super.onStart()
        Repo.refresh()
        Downloads.resumePending(this)
        // Écoute des mises à jour : au retour au premier plan puis toutes les 10 min tant que l'app est visible.
        watcher?.cancel()
        watcher = lifecycleScope.launch {
            while (isActive) {
                Repo.checkUpdate()
                if (Repo.update.value == null) Updater.cleanup(this@MainActivity)
                delay(10 * 60 * 1000L)
            }
        }
    }

    override fun onStop() {
        watcher?.cancel()
        Repo.syncProgressLater()
        super.onStop()
    }
}
