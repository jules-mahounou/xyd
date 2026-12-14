package tech.xydhub.xyd.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tech.xydhub.xyd.BuildConfig
import java.net.HttpURLConnection
import java.net.URL

/**
 * Domaines (serveurs FTP) qui hébergent l'APK et le fichier de version.
 *
 * La liste vient de l'admin (page « Serveurs », lue via Supabase) et est gardée en cache sur le téléphone,
 * avec en dernier recours le domaine intégré à l'app. Ordre : chaque serveur principal (par priorité),
 * suivi de ses serveurs de secours.
 *
 * Pour une mise à jour, l'app interroge tous les domaines en parallèle (+ Supabase), retient la version
 * la plus récente trouvée, et télécharge l'APK depuis le premier domaine qui la propose (puis les suivants
 * si celui-ci ne répond pas).
 */
object Mirrors {
    private const val KEY = "mirrors"
    private val builtIn: String = URL(BuildConfig.BETA_FEED_URL).let { "${it.protocol}://${it.host}" }

    /** Domaines connus, dans l'ordre d'essai. */
    fun list(ctx: Context): List<String> {
        val cached = ctx.getSharedPreferences("xyd", Context.MODE_PRIVATE).getString(KEY, null)
        val urls = cached?.let { runCatching { order(JSONArray(it)) }.getOrNull() }.orEmpty()
        // Domaine intégré seulement si l'admin n'a fourni aucune liste : un serveur désactivé dans l'admin n'est plus interrogé.
        return urls.ifEmpty { listOf(builtIn) }.map { it.trimEnd('/') }.distinct()
    }

    /** Met la liste à jour depuis Supabase (silencieux si injoignable : on garde le cache). */
    suspend fun refresh(ctx: Context) {
        if (!Supabase.configured) return
        runCatching {
            val body = Supabase.public("/rest/v1/rpc/public_mirrors")
            JSONArray(body) // valide
            ctx.getSharedPreferences("xyd", Context.MODE_PRIVATE).edit().putString(KEY, body).apply()
        }
    }

    /** Principaux par priorité, chacun suivi de ses secours (récursivement). */
    private fun order(a: JSONArray): List<String> {
        val all = (0 until a.length()).map { a.getJSONObject(it) }
        val byParent = all.groupBy { it.optString("fallback_of").takeIf { p -> p.isNotBlank() && p != "null" } }
        val ids = all.map { it.getString("id") }.toSet()
        val out = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        fun visit(o: JSONObject) {
            val id = o.getString("id")
            if (!seen.add(id)) return
            out += o.getString("url")
            byParent[id].orEmpty().sortedBy { it.optInt("priority") }.forEach(::visit)
        }
        // Racines : sans secours, ou dont le principal n'est plus actif.
        all.filter { val p = it.optString("fallback_of"); p.isBlank() || p == "null" || p !in ids }
            .sortedBy { it.optInt("priority") }.forEach(::visit)
        all.forEach(::visit)
        return out
    }

    /** Lit <domaine>/<feed> sur chaque domaine, en parallèle (6 s max chacun). */
    suspend fun feeds(ctx: Context, feed: String): List<Pair<String, AppVersion>> = coroutineScope {
        list(ctx).map { base ->
            async(Dispatchers.IO) {
                runCatching {
                    val c = URL("$base/$feed?t=${System.currentTimeMillis()}").openConnection() as HttpURLConnection
                    try {
                        c.connectTimeout = 6000; c.readTimeout = 6000
                        c.setRequestProperty("Cache-Control", "no-cache")
                        if (c.responseCode !in 200..299) return@runCatching null
                        val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                        base to parse(o, base)
                    } finally {
                        c.disconnect()
                    }
                }.getOrNull()
            }
        }.awaitAll().filterNotNull()
    }

    private fun parse(o: JSONObject, base: String): AppVersion {
        var apk = o.optString("apk_url")
        if (!apk.startsWith("http")) apk = "$base/${apk.trimStart('/').ifBlank { "xyd.apk" }}"
        // Un domaine ne peut proposer qu'un APK hébergé chez lui.
        if (runCatching { URL(apk).host != URL(base).host }.getOrDefault(true)) apk = "$base/xyd.apk"
        return AppVersion(
            versionCode = o.getInt("version_code"),
            versionName = o.optString("version_name"),
            minVersionCode = o.optInt("min_version_code", 0),
            apkUrl = apk,
            changelog = if (o.isNull("changelog")) "" else o.optString("changelog"),
            sizeBytes = o.optLong("size_bytes", 0),
            imageUrl = o.optString("image_url").takeIf { it.startsWith("http") },
            mediaType = o.optString("media_type", "image").ifBlank { "image" },
            videoUrl = o.optString("video_url").takeIf { it.startsWith("http") },
        )
    }

    /**
     * Meilleure version disponible : la plus récente parmi Supabase et tous les domaines.
     * Les APK de cette version sont listés dans l'ordre d'essai (domaines dans l'ordre, puis Supabase).
     */
    suspend fun best(ctx: Context, feed: String, fromSupabase: AppVersion?): AppVersion? = withContext(Dispatchers.IO) {
        // Supabase fait foi : un domaine ne peut pas annoncer une version plus récente que celle publiée.
        val fromMirrors = feeds(ctx, feed).filter { fromSupabase == null || it.second.versionCode <= fromSupabase.versionCode }
        val all = fromMirrors.map { it.second } + listOfNotNull(fromSupabase)
        val top = all.maxByOrNull { it.versionCode } ?: return@withContext null
        val same = all.filter { it.versionCode == top.versionCode }
        val ref = fromSupabase?.takeIf { it.versionCode == top.versionCode } ?: same.first()
        ref.copy(
            minVersionCode = same.maxOf { it.minVersionCode },
            apkUrls = same.map { it.apkUrl }.filter { it.isNotBlank() }.distinct(),
            apkUrl = same.first().apkUrl.ifBlank { ref.apkUrl },
        )
    }
}
