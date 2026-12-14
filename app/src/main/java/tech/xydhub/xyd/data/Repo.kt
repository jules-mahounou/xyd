package tech.xydhub.xyd.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tech.xydhub.xyd.BuildConfig
import tech.xydhub.xyd.download.Downloads
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime

enum class OrientationMode(val label: String) { AUTO("Auto"), PORTRAIT("Portrait"), LANDSCAPE("Paysage") }

/** État global de l'app (process-scoped). Pas de DI, pas de ViewModel : tout tient ici. */
object Repo {
    lateinit var ctx: Context
        private set
    private lateinit var prefs: SharedPreferences
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _session = MutableStateFlow<Session?>(null)
    val session: StateFlow<Session?> = _session

    private val _catalog = MutableStateFlow<List<Title>>(emptyList())
    val catalog: StateFlow<List<Title>> = _catalog
    private val _categories = MutableStateFlow<List<Category>>(emptyList())
    val categories: StateFlow<List<Category>> = _categories
    /** Annonces publiées, par id. */
    private val _ads = MutableStateFlow<Map<String, Announcement>>(emptyMap())
    val ads: StateFlow<Map<String, Announcement>> = _ads
    /** Mon profil (pseudo + photo), chargé avec le catalogue. */
    val profile = MutableStateFlow<Person?>(null)

    /** Soirées ciné à venir ou en cours (vide si la fonctionnalité n'est pas encore en base). */
    val events = MutableStateFlow<List<CineEvent>>(emptyList())
    val loading = MutableStateFlow(false)
    /** "blocked" : compte suspendu, l'accueil affiche un écran dédié au lieu du catalogue. */
    val accountStatus = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)

    private val _progress = MutableStateFlow<Map<String, Progress>>(emptyMap())
    val progress: StateFlow<Map<String, Progress>> = _progress
    private val dirty = mutableSetOf<String>()

    private val _orientation = MutableStateFlow(OrientationMode.AUTO)
    val orientation: StateFlow<OrientationMode> = _orientation

    /** Version distante plus récente que l'APK installé (null = à jour). */
    val update = MutableStateFlow<AppVersion?>(null)

    private val catalogFile get() = File(ctx.filesDir, "catalog.json")
    private val categoriesFile get() = File(ctx.filesDir, "categories.json")

    fun init(context: Context) {
        ctx = context.applicationContext
        prefs = ctx.getSharedPreferences("xyd", Context.MODE_PRIVATE)
        _session.value = prefs.getString("session", null)?.let { runCatching { sessionFromJson(it) }.getOrNull() }
        _orientation.value = runCatching { OrientationMode.valueOf(prefs.getString("orientation", "AUTO")!!) }
            .getOrDefault(OrientationMode.AUTO)
        loadLocalProgress()
        runCatching {
            val o = JSONObject(prefs.getString("hidden_resume", "{}")!!)
            _hiddenResume.value = o.keys().asSequence().associateWith { o.getLong(it) }
        }
        _autoNext.value = prefs.getBoolean("auto_next", true)
        _wifiOnly.value = prefs.getBoolean("wifi_only", true)
        _deleteWatched.value = prefs.getBoolean("delete_watched", false)
        _episodeAlerts.value = prefs.getBoolean("episode_alerts", true)
        runCatching { if (catalogFile.exists()) _catalog.value = Parse.catalog(catalogFile.readText()) }
        runCatching {
            val o = JSONObject(prefs.getString("known_eps", "{}")!!)
            _knownEps.value = o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map(a::getString).toSet() } }
        }
        trackEpisodes()
        runCatching { if (categoriesFile.exists()) _categories.value = Parse.categories(categoriesFile.readText()) }
        Downloads.init(ctx)
    }

    // ---------- Session ----------

    fun saveSession(s: Session?) {
        _session.value = s
        prefs.edit().apply {
            if (s == null) remove("session") else putString("session", sessionToJson(s))
        }.apply()
    }

    suspend fun signIn(email: String, password: String) {
        saveSession(Supabase.signIn(email.trim(), password))
        onSignedIn()
    }

    suspend fun signUp(email: String, password: String, name: String) {
        saveSession(Supabase.signUp(email.trim(), password, name.trim()))
        onSignedIn()
    }

    private fun onSignedIn() {
        refresh()
    }

    fun signOut() {
        val s = _session.value ?: return
        scope.launch {
            runCatching { syncProgress() }
            Supabase.signOut(s)
        }
        saveSession(null)
        accountStatus.value = null
        _progress.value = emptyMap()
        dirty.clear()
        prefs.edit().remove("progress").apply()
    }

    private fun sessionToJson(s: Session) = JSONObject()
        .put("a", s.accessToken).put("r", s.refreshToken).put("e", s.expiresAt)
        .put("u", s.userId).put("m", s.email).put("n", s.name).toString()

    private fun sessionFromJson(j: String) = JSONObject(j).let {
        Session(it.getString("a"), it.getString("r"), it.getLong("e"), it.getString("u"), it.getString("m"), it.optString("n"))
    }

    // ---------- Catalogue ----------

    fun refresh() {
        if (_session.value == null || loading.value) return
        scope.launch {
            loading.value = true
            try {
                _session.value?.let { s -> runCatching { accountStatus.value = Supabase.myStatus(s.userId) } }
                val json = Supabase.fetchCatalog()
                _catalog.value = Parse.catalog(json)
                trackEpisodes()
                error.value = null
                withContext(Dispatchers.IO) { catalogFile.writeText(json) }
                // Catégories : facultatives (table absente = simplement pas de rangées personnalisées).
                // Annonces : facultatives aussi (table absente = aucune annonce).
                runCatching { _ads.value = Parse.announcements(Supabase.fetchAnnouncements()).associateBy { it.id } }
                refreshEvents()
                _session.value?.let { s -> Supabase.myProfile(s.userId)?.let { profile.value = it } }
                if (_session.value != null && !versionReported) { versionReported = Supabase.reportVersion().isSuccess }
                runCatching {
                    val cj = Supabase.fetchCategories()
                    _categories.value = Parse.categories(cj)
                    withContext(Dispatchers.IO) { categoriesFile.writeText(cj) }
                }
                syncProgress()
            } catch (e: Exception) {
                error.value = if (_catalog.value.isEmpty()) (e.message ?: "Erreur réseau") else null
            } finally {
                loading.value = false
            }
        }
    }

    /** Nouveau pseudo et/ou nouvelle photo (JPEG déjà recadré). Lève une exception lisible en cas d'échec. */
    suspend fun saveProfile(name: String?, photo: ByteArray?, removePhoto: Boolean = false) {
        val s = _session.value ?: throw Http.ApiException(401, "Non connecté")
        val old = profile.value?.avatar
        val url = photo?.let { Supabase.uploadAvatar(s.userId, it) }
        val p = try {
            Supabase.updateProfile(name, url, clearAvatar = removePhoto && url == null)
        } catch (e: Exception) {
            url?.let { Supabase.deleteAvatar(it) }
            throw e
        }
        profile.value = p
        if (p.name.isNotBlank() && p.name != s.name) saveSession(s.copy(name = p.name))
        if (old != null && old != p.avatar) Supabase.deleteAvatar(old)
        refreshEvents()
    }

    private var versionReported = false

    suspend fun refreshEvents() {
        runCatching { events.value = Parse.events(Supabase.upcomingEvents()) }
    }

    /** Inscription / désinscription à une soirée (mise à jour immédiate de l'affichage, puis confirmation serveur). */
    fun setJoined(e: CineEvent, join: Boolean, onDone: (Boolean) -> Unit = {}) {
        val s = _session.value ?: return
        val me = Person(profile.value?.name ?: s.name, profile.value?.avatar)
        events.value = events.value.map {
            if (it.id != e.id) it else it.copy(
                joined = join,
                count = (it.count + if (join) 1 else -1).coerceAtLeast(0),
                people = if (join) listOf(me) + it.people.filter { n -> n.name != me.name } else it.people.filter { n -> n.name != me.name },
            )
        }
        scope.launch {
            val ok = runCatching { if (join) Supabase.joinEvent(e.id) else Supabase.leaveEvent(e.id, s.userId) }.isSuccess
            refreshEvents()
            onDone(ok)
        }
    }

    fun playable(mediaId: String): Playable? {
        for (t in _catalog.value) {
            if (t.isFilm && t.id == mediaId) return Playable(t, null, null)
            for (s in t.seasons) for (e in s.episodes) if (e.id == mediaId) return Playable(t, s, e)
        }
        return Downloads.items.value[mediaId]?.let { Downloads.offlinePlayable(it) }
    }

    fun next(p: Playable): Playable? {
        val season = p.season ?: return null
        val ep = p.episode ?: return null
        val i = season.episodes.indexOfFirst { it.id == ep.id }
        if (i >= 0 && i + 1 < season.episodes.size) return Playable(p.title, season, season.episodes[i + 1])
        val si = p.title.seasons.indexOfFirst { it.id == season.id }
        val ns = p.title.seasons.getOrNull(si + 1) ?: return null
        return ns.episodes.firstOrNull()?.let { Playable(p.title, ns, it) }
    }

    /** Point de reprise d'une série : 1er épisode entamé non fini, sinon le suivant du dernier vu. */
    fun resumeTarget(t: Title): Playable? {
        if (t.isFilm) return Playable(t, null, null)
        val all = t.seasons.flatMap { s -> s.episodes.map { Playable(t, s, it) } }
        val prog = _progress.value
        val last = all.filter { prog[it.mediaId] != null }.maxByOrNull { prog[it.mediaId]!!.updatedAt }
            ?: return all.firstOrNull()
        return if (prog[last.mediaId]!!.finished) next(last) ?: last else last
    }

    /** « Continuer à regarder » : dernier élément entamé de chaque titre, du plus récent au plus ancien. */
    /**
     * « Continuer à regarder » : pour chaque titre, le dernier élément entamé ; si c'était un épisode
     * terminé, on propose directement l'épisode suivant. Les titres masqués réapparaissent dès qu'on
     * reprend la lecture après les avoir masqués.
     */
    fun continueWatching(
        catalog: List<Title>,
        prog: Map<String, Progress>,
        hidden: Map<String, Long> = emptyMap(),
        newEps: Set<String> = emptySet(),
    ): List<Pair<Playable, Progress>> =
        catalog.mapNotNull { t ->
            val items = if (t.isFilm) listOf(Playable(t, null, null))
            else t.seasons.flatMap { s -> s.episodes.map { Playable(t, s, it) } }
            val last = items.mapNotNull { p -> prog[p.mediaId]?.let { p to it } }
                .filter { it.second.finished || it.second.positionMs > 5_000 }
                .maxByOrNull { it.second.updatedAt } ?: return@mapNotNull null
            val hasNew = items.any { it.mediaId in newEps }
            if ((hidden[t.id] ?: 0L) >= last.second.updatedAt && !hasNew) return@mapNotNull null
            if (!last.second.finished) return@mapNotNull last
            val n = next(last.first) ?: return@mapNotNull null
            if (prog[n.mediaId]?.finished == true) return@mapNotNull null
            n to (prog[n.mediaId] ?: Progress(0, n.durationS * 1000L, last.second.updatedAt))
        }.sortedByDescending { it.second.updatedAt }

    private val _hiddenResume = MutableStateFlow<Map<String, Long>>(emptyMap())
    val hiddenResume: StateFlow<Map<String, Long>> = _hiddenResume

    /** Retire un titre de « Continuer à regarder » (jusqu'à la prochaine lecture). */
    fun hideFromContinue(titleId: String) {
        _hiddenResume.value = _hiddenResume.value + (titleId to System.currentTimeMillis())
        prefs.edit().putString("hidden_resume", JSONObject(_hiddenResume.value as Map<*, *>).toString()).apply()
    }

    /** Marque un film ou un épisode comme vu (synchronisé comme une progression normale). */
    fun markWatched(p: Playable) {
        val d = _progress.value[p.mediaId]?.durationMs?.takeIf { it > 0 } ?: (p.durationS * 1000L).coerceAtLeast(1L)
        saveProgress(p.mediaId, d, d)
        syncProgressLater()
    }

    // ---------- Progression ----------

    fun saveProgress(mediaId: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0) return
        val p = Progress(positionMs, durationMs, System.currentTimeMillis())
        _progress.value = _progress.value + (mediaId to p)
        synchronized(dirty) { dirty += mediaId }
        persistProgress()
        seenEpisode(mediaId)
    }

    // ---------- Nouveaux épisodes ----------
    // Pour chaque série commencée, on retient les épisodes qui existaient déjà ; tout épisode ajouté ensuite
    // est « nouveau » jusqu'à ce que l'utilisateur le lance.

    private val _knownEps = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    private val _newEps = MutableStateFlow<Set<String>>(emptySet())
    /** Ids des épisodes ajoutés depuis que l'utilisateur a commencé la série. */
    val newEpisodes: StateFlow<Set<String>> = _newEps

    private fun saveKnown() {
        val o = JSONObject()
        _knownEps.value.forEach { (k, v) -> o.put(k, JSONArray(v.toList())) }
        prefs.edit().putString("known_eps", o.toString()).apply()
    }

    private fun trackEpisodes() {
        val cat = _catalog.value
        if (cat.isEmpty()) return
        val prog = _progress.value
        val known = _knownEps.value.toMutableMap()
        var changed = false
        val fresh = mutableSetOf<String>()
        for (t in cat) {
            if (t.isFilm) continue
            val ids = t.seasons.flatMap { s -> s.episodes.map { it.id } }
            val k = known[t.id]
            if (k == null) {
                if (ids.any { prog.containsKey(it) }) { known[t.id] = ids.toSet(); changed = true }
            } else {
                fresh += ids.filter { it !in k && !prog.containsKey(it) }
            }
        }
        if (changed) { _knownEps.value = known; saveKnown() }
        _newEps.value = fresh
    }

    data class EpisodeAlert(val titleId: String, val series: String, val count: Int, val label: String)

    /**
     * Vérification en arrière-plan : épisodes ajoutés aux séries commencées, ni vus ni déjà notifiés.
     * Requête légère (seulement les séries suivies). Chaque épisode n'est notifié qu'une fois.
     */
    suspend fun pendingEpisodeAlerts(): List<EpisodeAlert> {
        if (_session.value == null || !_episodeAlerts.value) return emptyList()
        val known = _knownEps.value
        if (known.isEmpty()) return emptyList()
        val notified = prefs.getStringSet("notified_eps", emptySet())!!.toMutableSet()
        val prog = _progress.value
        val ids = known.keys.joinToString(",")
        val arr = JSONArray(Supabase.authedOk(
            "/rest/v1/titles?select=id,name,seasons(number,episodes(id,number,name))&published=eq.true&id=in.($ids)"
        ))
        val out = mutableListOf<EpisodeAlert>()
        for (i in 0 until arr.length()) {
            val t = arr.getJSONObject(i)
            val k = known[t.getString("id")] ?: continue
            val fresh = mutableListOf<Triple<Int, Int, String>>()
            val seasons = t.optJSONArray("seasons") ?: continue
            for (j in 0 until seasons.length()) {
                val se = seasons.getJSONObject(j)
                val eps = se.optJSONArray("episodes") ?: continue
                for (e in 0 until eps.length()) {
                    val ep = eps.getJSONObject(e)
                    val id = ep.getString("id")
                    if (id in k || id in notified || prog.containsKey(id)) continue
                    fresh += Triple(se.optInt("number"), ep.optInt("number"), ep.optString("name"))
                    notified += id
                }
            }
            if (fresh.isEmpty()) continue
            val first = fresh.minWith(compareBy({ it.first }, { it.second }))
            val label = "S${first.first} · É${first.second}" + first.third.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
            out += EpisodeAlert(t.getString("id"), t.optString("name"), fresh.size, label)
        }
        prefs.edit().putStringSet("notified_eps", notified).apply()
        return out
    }

    private fun seenEpisode(mediaId: String) {
        val t = _catalog.value.firstOrNull { t -> !t.isFilm && t.seasons.any { s -> s.episodes.any { it.id == mediaId } } } ?: return
        val k = _knownEps.value[t.id]
        if (k == null || mediaId !in k) {
            _knownEps.value = _knownEps.value + (t.id to ((k ?: t.seasons.flatMap { s -> s.episodes.map { it.id } }.toSet()) + mediaId))
            saveKnown()
        }
        if (mediaId in _newEps.value) _newEps.value = _newEps.value - mediaId
    }

    private fun persistProgress() {
        val o = JSONObject()
        _progress.value.forEach { (k, v) -> o.put(k, JSONArray().put(v.positionMs).put(v.durationMs).put(v.updatedAt)) }
        val d = JSONArray(synchronized(dirty) { dirty.toList() })
        prefs.edit().putString("progress", o.toString()).putString("dirty", d.toString()).apply()
    }

    private fun loadLocalProgress() {
        runCatching {
            val o = JSONObject(prefs.getString("progress", "{}")!!)
            _progress.value = o.keys().asSequence().associateWith { k ->
                val a = o.getJSONArray(k)
                Progress(a.getLong(0), a.getLong(1), a.getLong(2))
            }
            val d = JSONArray(prefs.getString("dirty", "[]")!!)
            for (i in 0 until d.length()) dirty += d.getString(i)
        }
    }

    /** Envoie les progressions locales modifiées puis fusionne le distant (le plus récent gagne). */
    suspend fun syncProgress() {
        val s = _session.value ?: return
        val toPush = synchronized(dirty) { dirty.toList() }
        if (toPush.isNotEmpty()) {
            val arr = JSONArray()
            toPush.forEach { id ->
                val p = _progress.value[id] ?: return@forEach
                arr.put(
                    JSONObject().put("user_id", s.userId).put("media_id", id)
                        .put("position_ms", p.positionMs).put("duration_ms", p.durationMs)
                        .put("updated_at", Instant.ofEpochMilli(p.updatedAt).toString())
                )
            }
            Supabase.pushProgress(arr.toString())
            synchronized(dirty) { dirty.removeAll(toPush.toSet()) }
        }
        val remote = JSONArray(Supabase.fetchProgress())
        val merged = _progress.value.toMutableMap()
        for (i in 0 until remote.length()) {
            val o = remote.getJSONObject(i)
            val id = o.getString("media_id")
            val at = runCatching { OffsetDateTime.parse(o.getString("updated_at")).toInstant().toEpochMilli() }.getOrDefault(0)
            val local = merged[id]
            if (local == null || at > local.updatedAt) {
                merged[id] = Progress(o.optLong("position_ms"), o.optLong("duration_ms"), at)
            }
        }
        _progress.value = merged
        trackEpisodes()
        persistProgress()
    }

    fun syncProgressLater() {
        scope.launch { runCatching { syncProgress() } }
    }

    // ---------- Réglages ----------

    // Téléchargement intelligent
    private val _autoNext = MutableStateFlow(true)
    val autoNext: StateFlow<Boolean> = _autoNext
    private val _wifiOnly = MutableStateFlow(true)
    val wifiOnly: StateFlow<Boolean> = _wifiOnly
    private val _deleteWatched = MutableStateFlow(false)
    val deleteWatched: StateFlow<Boolean> = _deleteWatched

    fun setAutoNext(v: Boolean) { _autoNext.value = v; prefs.edit().putBoolean("auto_next", v).apply() }
    fun setWifiOnly(v: Boolean) { _wifiOnly.value = v; prefs.edit().putBoolean("wifi_only", v).apply() }
    private val _episodeAlerts = MutableStateFlow(true)
    /** Notifications « Nouvel épisode » (vérification en arrière-plan). */
    val episodeAlerts: StateFlow<Boolean> = _episodeAlerts
    fun setEpisodeAlerts(v: Boolean) {
        _episodeAlerts.value = v
        prefs.edit().putBoolean("episode_alerts", v).apply()
        tech.xydhub.xyd.notify.NewEpisodes.schedule(ctx)
    }

    fun setDeleteWatched(v: Boolean) { _deleteWatched.value = v; prefs.edit().putBoolean("delete_watched", v).apply() }

    fun setOrientation(m: OrientationMode) {
        _orientation.value = m
        prefs.edit().putString("orientation", m.name).apply()
    }

    // ---------- Mises à jour ----------

    private suspend fun latestBeta(): AppVersion? {
        val r = Http.request("${BuildConfig.BETA_FEED_URL}?t=${System.currentTimeMillis()}")
        if (!r.ok) return null
        val o = org.json.JSONObject(r.body)
        return AppVersion(
            versionCode = o.getInt("version_code"),
            versionName = o.optString("version_name"),
            minVersionCode = 0,
            apkUrl = o.optString("apk_url"),
            changelog = o.optString("changelog"),
            sizeBytes = o.optLong("size_bytes", 0),
            imageUrl = o.optString("image_url").takeIf { it.startsWith("http") },
            mediaType = o.optString("media_type", "image").ifBlank { "image" },
            videoUrl = o.optString("video_url").takeIf { it.startsWith("http") },
        )
    }

    suspend fun checkUpdate() {
        if (!Supabase.configured) return
        if (!::ctx.isInitialized) return
        // Liste des domaines à jour (cache gardé si Supabase est injoignable).
        Mirrors.refresh(ctx)
        // Bêta : suit son propre fichier de version (jamais la version prod), sans mise à jour forcée.
        // Prod : Supabase + xyd.json de chaque domaine ; on garde la version la plus récente trouvée.
        val v = runCatching {
            if (BuildConfig.BETA) Mirrors.best(ctx, "xyd-beta.json", null)?.copy(minVersionCode = 0)
            else Mirrors.best(ctx, "xyd.json", runCatching { Supabase.latestVersion() }.getOrNull())
        }.getOrNull() ?: return
        update.value = if (v.versionCode > BuildConfig.VERSION_CODE && v.apkUrl.isNotBlank()) v else null
    }
}
