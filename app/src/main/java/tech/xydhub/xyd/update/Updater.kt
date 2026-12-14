package tech.xydhub.xyd.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Télécharge l'APK de mise à jour et lance l'installeur système. */
object Updater {
    sealed interface State {
        data object Idle : State
        data class Downloading(val fraction: Float) : State
        data object Ready : State
        data class Error(val message: String) : State
    }

    val state = MutableStateFlow<State>(State.Idle)

    private fun apkFile(ctx: Context) = File(File(ctx.cacheDir, "update").apply { mkdirs() }, "xyd.apk")

    /** Taille du fichier distant (en-tête Content-Length d'une requête HEAD) ; 0 si inconnue. */
    suspend fun remoteSize(url: String): Long = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            try {
                c.requestMethod = "HEAD"; c.connectTimeout = 10_000; c.readTimeout = 10_000
                if (c.responseCode in 200..299) c.contentLengthLong.coerceAtLeast(0) else 0L
            } finally { c.disconnect() }
        }.getOrDefault(0L)
    }

    /** Essaie chaque domaine dans l'ordre jusqu'à ce qu'un APK soit téléchargé en entier. */
    suspend fun download(ctx: Context, urls: List<String>) {
        if (state.value is State.Downloading) return
        var last: Exception? = null
        for (u in urls.distinct()) {
            try {
                fetch(ctx, u)
                verify(ctx)
                state.value = State.Ready
                install(ctx)
                return
            } catch (e: Exception) {
                last = e
            }
        }
        state.value = State.Error(last?.message ?: "Échec du téléchargement")
    }

    suspend fun download(ctx: Context, url: String) = download(ctx, listOf(url))

    private suspend fun fetch(ctx: Context, url: String) {
        state.value = State.Downloading(0f)
        run {
            withContext(Dispatchers.IO) {
                val out = apkFile(ctx)
                val tmp = File(out.path + ".tmp")
                val c = URL(url).openConnection() as HttpURLConnection
                try {
                    c.connectTimeout = 20_000
                    c.readTimeout = 30_000
                    // Évite un APK périmé servi par un cache intermédiaire.
                    c.setRequestProperty("Cache-Control", "no-cache")
                    if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
                    val total = c.contentLengthLong
                    var read = 0L
                    c.inputStream.use { input ->
                        tmp.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                o.write(buf, 0, n)
                                read += n
                                if (total > 0) state.value = State.Downloading(read.toFloat() / total)
                            }
                        }
                    }
                } finally {
                    c.disconnect()
                }
                out.delete()
                if (!tmp.renameTo(out)) throw IOException("Écriture impossible")
            }
        }
    }

    /**
     * Refuse tout APK qui n'est pas xyd signé avec la même clé que l'app installée
     * (domaine expiré racheté, serveur piraté…) : il est effacé et le domaine suivant est essayé.
     */
    @Suppress("DEPRECATION")
    private fun verify(ctx: Context) {
        val f = apkFile(ctx)
        val pm = ctx.packageManager
        fun sigs(info: android.content.pm.PackageInfo?): Set<String> {
            if (info == null) return emptySet()
            val raw = if (android.os.Build.VERSION.SDK_INT >= 28) {
                val si = info.signingInfo ?: return emptySet()
                if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
            } else info.signatures
            return raw.orEmpty().map { java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
        }
        val flag = if (android.os.Build.VERSION.SDK_INT >= 28) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES else android.content.pm.PackageManager.GET_SIGNATURES
        val apk = pm.getPackageArchiveInfo(f.path, flag)
        if (apk != null && android.os.Build.VERSION.SDK_INT < 28) {
            apk.applicationInfo?.sourceDir = f.path; apk.applicationInfo?.publicSourceDir = f.path
        }
        val mine = sigs(pm.getPackageInfo(ctx.packageName, flag))
        val theirs = sigs(apk)
        val ok = apk != null && apk.packageName == ctx.packageName && mine.isNotEmpty() && theirs.isNotEmpty() && theirs.any { it in mine }
        if (!ok) {
            f.delete()
            throw IOException("Fichier refusé : ce n'est pas une mise à jour officielle de xyd")
        }
    }

    /** true si Android autorise déjà xyd à installer des applications. */
    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(ctx: Context) {
        ctx.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    fun install(ctx: Context) {
        val f = apkFile(ctx)
        if (!f.exists()) return
        if (!canInstall(ctx)) {
            openInstallPermission(ctx)
            return
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Nettoie l'APK téléchargé une fois la mise à jour installée. */
    fun cleanup(ctx: Context) {
        if (state.value !is State.Downloading) File(ctx.cacheDir, "update").deleteRecursively()
    }
}
