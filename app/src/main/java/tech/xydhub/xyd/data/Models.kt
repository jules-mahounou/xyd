package tech.xydhub.xyd.data

import org.json.JSONArray
import org.json.JSONObject

data class Episode(
    val id: String,
    val number: Int,
    val name: String,
    val synopsis: String,
    val durationS: Int,
    val sizeBytes: Long,
)

data class Season(val id: String, val number: Int, val name: String, val episodes: List<Episode>)

data class Title(
    val id: String,
    val isFilm: Boolean,
    val name: String,
    val synopsis: String,
    val poster: String?,
    val backdrop: String?,
    val year: Int,
    val durationS: Int,
    val sizeBytes: Long,
    val seasons: List<Season>,
    val featured: Boolean = false,
    val createdAt: String = "",
    /** Non nul : cette « carte » est une annonce (visuel + lien), pas une série ni un film. */
    val ad: Announcement? = null,
)

/** Annonce créée dans l'admin : visuel portrait / carré / paysage, lien facultatif. */
data class Announcement(
    val id: String,
    val title: String,
    val description: String,
    val image: String?,
    /** "portrait" (2:3), "square" (1:1), "landscape" (16:9) ou "wide" (bandeau 4:1). */
    val ratio: String,
    val link: String?,
    /** "image", "gif" ou "video". Pour une vidéo, `image` est sa vignette. */
    val mediaType: String = "image",
    val video: String? = null,
    /** Afficher titre / description / bouton par-dessus le média (false : le visuel contient déjà tout). */
    val showText: Boolean = true,
    /** Position du texte : "left", "center" ou "right". */
    val textPosition: String = "left",
    /** "light" : texte clair sur voile sombre ; "dark" : texte sombre, sans voile (visuel clair). */
    val textTheme: String = "light",
    /** Texte du bouton (vide = pas de bouton ; le visuel reste cliquable s'il y a un lien). */
    val cta: String = "",
    /** Format « libre » : proportions réelles du visuel (largeur / hauteur), mesurées par l'admin. */
    val naturalAspect: Float = 0f,
) {
    /** Format libre : visuel entier, non recadré, sans arrondi ajouté (ses bords font partie du dessin). */
    val free: Boolean get() = ratio == "free"

    /** Largeur / hauteur du visuel. */
    val aspect: Float get() = when (ratio) {
        "portrait" -> 2f / 3f; "square" -> 1f; "wide" -> 4f
        "free" -> naturalAspect.takeIf { it in 0.2f..8f } ?: (16f / 9f)
        else -> 16f / 9f
    }

    /** Y a-t-il quelque chose à écrire sur le média ? */
    val hasOverlay: Boolean get() = showText && (title.isNotBlank() || description.isNotBlank() || cta.isNotBlank())

    /** Carte d'une rangée : réutilise les rendus des titres (id préfixé « a: »). */
    fun asTitle() = Title(
        id = "a:$id", isFilm = false, name = title, synopsis = description, poster = image, backdrop = image,
        year = 0, durationS = 0, sizeBytes = 0, seasons = emptyList(), ad = this,
    )
}

/** Rangée de l'accueil définie dans l'admin (Top 10, Anime…). `titleIds` déjà triés. */
data class Category(
    val id: String,
    val name: String,
    val ranked: Boolean,
    val titleIds: List<String>,
    /** Style des cartes choisi dans l'admin : "poster" (affiches), "accordion" (accordéon paysage), "warp" (carrousel incurvé),
     *  "halo" (affiches en halo animé), "zoom" (cartes en escalier). */
    val cardStyle: String = "poster",
    /** Style de section (pour l'instant "row" : rangée horizontale). */
    val sectionStyle: String = "row",
    /** Position des grands numéros d'une section classée : bottom-start, top-start, bottom-end, top-end. */
    val numberPosition: String = "bottom-start",
    /** false : section sans titre (visuel seul, ex. une bannière d'annonce). */
    val showTitle: Boolean = true,
    /** Section automatique : "series" (toutes les séries) ou "films" (tous les films) ; null = choisie à la main. */
    val auto: String? = null,
    /** Ordre de la section, titres et annonces mêlés : id d'un titre ou « a:<id> » d'une annonce. */
    val items: List<String> = titleIds,
)

/** Un élément lisible : un film, ou un épisode d'une série. `mediaId` = id du film ou de l'épisode. */
data class Playable(val title: Title, val season: Season?, val episode: Episode?) {
    val mediaId: String get() = episode?.id ?: title.id
    val sizeBytes: Long get() = episode?.sizeBytes ?: title.sizeBytes
    val durationS: Int get() = episode?.durationS ?: title.durationS
    val shortLabel: String get() = if (episode != null) "S${season!!.number} · É${episode.number}" else "Film"
    val label: String
        get() = if (episode != null) "$shortLabel — ${episode.name}" else title.name
}

data class Progress(val positionMs: Long, val durationMs: Long, val updatedAt: Long) {
    val fraction: Float get() = if (durationMs <= 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    val finished: Boolean get() = fraction >= 0.95f
}

data class Session(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val userId: String,
    val email: String,
    val name: String,
)

data class AppVersion(
    val versionCode: Int,
    val versionName: String,
    val minVersionCode: Int,
    val apkUrl: String,
    val changelog: String,
    /** Taille de l'APK (0 = inconnue : demandée au serveur au moment d'afficher). */
    val sizeBytes: Long = 0,
    /** Visuel portrait d'annonce de la version, en haut du modal (vignette si c'est une vidéo). */
    val imageUrl: String? = null,
    /** "image", "gif" ou "video". */
    val mediaType: String = "image",
    val videoUrl: String? = null,
    /** APK de cette version sur chaque domaine qui la propose, dans l'ordre d'essai. */
    val apkUrls: List<String> = emptyList(),
)

/** Type de requête envoyée depuis l'accueil (clé stockée en base → libellé affiché). */
enum class RequestKind(val key: String, val label: String, val chip: String, val hint: String) {
    REQUEST("request", "Demande de série / film", "Série / film", "Quelle série ou quel film veux-tu voir sur xyd ?"),
    FEEDBACK("feedback", "Avis", "Avis", "Ton avis sur le design, le fonctionnement, ce qui te plaît ou pas…"),
    BUG("bug", "Problème", "Problème", "Décris le problème : ce que tu faisais, ce qui s'est passé…"),
    OTHER("other", "Autre", "Autre", "Ta demande, ta question, ton idée…"),
    /** Envoyé depuis le lecteur (« Signaler la vidéo »), pas proposé dans le formulaire de l'accueil. */
    VIDEO("video", "Vidéo signalée", "Vidéo", ""),
    ;
    companion object { fun of(key: String) = entries.firstOrNull { it.key == key } ?: OTHER }
}

/** Requête d'un utilisateur. `status` : new / seen / done. `reply` : réponse de l'admin. */
data class UserRequest(
    val id: String,
    val kind: RequestKind,
    val message: String,
    val status: String,
    val reply: String?,
    val createdAt: String,
)

/** Personne affichée (pseudo + photo facultative). */
data class Person(val name: String, val avatar: String?)

/** Soirée ciné programmée dans l'admin. */
data class CineEvent(
    val id: String,
    val title: String,
    val description: String,
    val startsAt: Long,
    val endsAt: Long,
    val cover: String?,
    val mediaId: String?,
    val count: Int,
    val joined: Boolean,
    val people: List<Person>,
) {
    fun live(now: Long = System.currentTimeMillis()) = now in startsAt until endsAt
}

object Parse {
    fun events(json: String): List<CineEvent> {
        val a = org.json.JSONArray(json.ifBlank { "[]" }.let { if (it.trim() == "null") "[]" else it })
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            runCatching {
                CineEvent(
                    id = o.getString("id"),
                    title = o.optString("title"),
                    description = o.optString("description"),
                    startsAt = java.time.OffsetDateTime.parse(o.getString("starts_at")).toInstant().toEpochMilli(),
                    endsAt = java.time.OffsetDateTime.parse(o.getString("ends_at")).toInstant().toEpochMilli(),
                    cover = o.optString("cover_url").takeIf { it.startsWith("http") },
                    mediaId = o.optString("media_id").takeIf { it.length > 30 },
                    count = o.optInt("count"),
                    joined = o.optBoolean("joined"),
                    people = o.optJSONArray("people")?.let { p ->
                        (0 until p.length()).map { i ->
                            p.optJSONObject(i)?.let { Person(it.optString("n"), it.optString("a").takeIf { a -> a.startsWith("http") }) }
                                ?: Person(p.optString(i), null)
                        }
                    }.orEmpty(),
                )
            }.getOrNull()
        }
    }

    fun announcements(json: String): List<Announcement> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Announcement(
                id = o.getString("id"),
                title = o.optString("title"),
                description = o.optString("description"),
                image = o.optString("image_url").takeIf { it.isNotBlank() && it != "null" },
                ratio = o.optString("ratio", "landscape"),
                link = o.optString("link_url").takeIf { it.startsWith("http://") || it.startsWith("https://") },
                mediaType = o.optString("media_type", "image").ifBlank { "image" },
                video = o.optString("video_url").takeIf { it.startsWith("http") },
            ).let { a ->
                val l = o.optJSONObject("layout") ?: return@let a
                a.copy(
                    showText = l.optBoolean("showText", true),
                    textPosition = l.optString("position", "left").ifBlank { "left" },
                    textTheme = l.optString("theme", "light").ifBlank { "light" },
                    cta = l.optString("cta"),
                    naturalAspect = l.optDouble("aspect", 0.0).toFloat(),
                )
            }
        }
    }

    fun categories(json: String): List<Category> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val links = o.optJSONArray("title_categories") ?: JSONArray()
            val adLinks = o.optJSONArray("announcement_categories") ?: JSONArray()
            val style = o.optJSONObject("style")
            val mixed = ((0 until links.length()).map { links.getJSONObject(it).let { l -> l.optInt("position") to l.getString("title_id") } } +
                (0 until adLinks.length()).map { adLinks.getJSONObject(it).let { l -> l.optInt("position") to "a:" + l.getString("announcement_id") } })
                .sortedBy { it.first }.map { it.second }
            Category(
                items = mixed,
                showTitle = style?.optBoolean("showTitle", true) ?: true,
                auto = style?.optString("auto")?.takeIf { it == "series" || it == "films" },
                cardStyle = style?.optString("card")?.takeIf { it.isNotBlank() } ?: "poster",
                sectionStyle = style?.optString("section")?.takeIf { it.isNotBlank() } ?: "row",
                numberPosition = style?.optJSONObject("number")?.optString("position")?.takeIf { it.isNotBlank() } ?: "bottom-start",
                id = o.getString("id"),
                name = o.optString("name"),
                ranked = o.optBoolean("ranked"),
                titleIds = (0 until links.length()).map { links.getJSONObject(it) }
                    .sortedBy { it.optInt("position") }
                    .map { it.getString("title_id") },
            )
        }
    }

    private fun JSONObject.str(k: String) = if (isNull(k)) "" else optString(k)
    private fun JSONObject.strOrNull(k: String) = if (isNull(k)) null else optString(k).ifBlank { null }

    fun requests(json: String): List<UserRequest> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            UserRequest(
                id = o.getString("id"),
                kind = RequestKind.of(o.optString("kind")),
                message = o.str("message"),
                status = o.optString("status", "new"),
                reply = o.strOrNull("reply"),
                createdAt = o.optString("created_at"),
            )
        }
    }

    fun catalog(json: String): List<Title> {
        val arr = JSONArray(json)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val seasons = o.optJSONArray("seasons") ?: JSONArray()
            Title(
                id = o.getString("id"),
                isFilm = o.optString("kind") == "film",
                name = o.str("name"),
                synopsis = o.str("synopsis"),
                poster = o.strOrNull("poster_url"),
                backdrop = o.strOrNull("backdrop_url"),
                year = o.optInt("year"),
                durationS = o.optInt("duration_s"),
                sizeBytes = o.optLong("size_bytes"),
                featured = o.optBoolean("featured"),
                createdAt = o.optString("created_at"),
                seasons = (0 until seasons.length()).map { j ->
                    val s = seasons.getJSONObject(j)
                    val eps = s.optJSONArray("episodes") ?: JSONArray()
                    Season(
                        id = s.getString("id"),
                        number = s.optInt("number"),
                        name = s.str("name"),
                        episodes = (0 until eps.length()).map { k ->
                            val e = eps.getJSONObject(k)
                            Episode(
                                id = e.getString("id"),
                                number = e.optInt("number"),
                                name = e.str("name"),
                                synopsis = e.str("synopsis"),
                                durationS = e.optInt("duration_s"),
                                sizeBytes = e.optLong("size_bytes"),
                            )
                        }.sortedBy { it.number },
                    )
                }.sortedBy { it.number },
            )
        }
    }
}
