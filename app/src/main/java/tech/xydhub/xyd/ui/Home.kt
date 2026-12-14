package tech.xydhub.xyd.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import tech.xydhub.xyd.data.Playable
import tech.xydhub.xyd.data.Progress
import tech.xydhub.xyd.data.Repo
import tech.xydhub.xyd.data.Title
import tech.xydhub.xyd.download.DlStatus
import tech.xydhub.xyd.download.DownloadItem
import tech.xydhub.xyd.download.Downloads

/** Feuilles ouvrables depuis l'accueil. */
private const val SHEET_DOWNLOADS = "#downloads"
private const val SHEET_SETTINGS = "#settings"
private const val SHEET_REQUEST = "#request"
private const val SHEET_SEARCH = "#search"

/** Filtres en haut de l'accueil : "all", "serie", "film" ou "cat:<id>". */
private const val F_ALL = "all"
private const val F_SERIES = "serie"
private const val F_FILMS = "film"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onPlay: (String) -> Unit) {
    val act = LocalContext.current as Activity
    LaunchedEffect(Unit) { act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }

    val session by Repo.session.collectAsStateWithLifecycle()
    val catalog by Repo.catalog.collectAsStateWithLifecycle()
    val categories by Repo.categories.collectAsStateWithLifecycle()
    val ads by Repo.ads.collectAsStateWithLifecycle()
    val progress by Repo.progress.collectAsStateWithLifecycle()
    val hidden by Repo.hiddenResume.collectAsStateWithLifecycle()
    val loading by Repo.loading.collectAsStateWithLifecycle()
    val error by Repo.error.collectAsStateWithLifecycle()
    val accountStatus by Repo.accountStatus.collectAsStateWithLifecycle()
    val downloads by Downloads.items.collectAsStateWithLifecycle()
    val events by Repo.events.collectAsStateWithLifecycle()
    val ctxEv = LocalContext.current
    // Rappels des soirées auxquelles on est inscrit (reprogrammés après chaque mise à jour, ex. horaire modifié).
    LaunchedEffect(events) { tech.xydhub.xyd.events.EventReminder.sync(ctxEv, events) }

    // Valeur = id d'un titre, ou SHEET_DOWNLOADS / SHEET_SETTINGS / SHEET_REQUEST.
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf(F_ALL) }
    var resumeMenu by rememberSaveable { mutableStateOf<String?>(null) } // mediaId
    val download = rememberDownloader()

    // Rangées de l'admin : titres et annonces résolus dans l'ordre choisi, catégories vides masquées.
    val allRows = remember(catalog, categories, ads) {
        val byId = catalog.associateBy { it.id }
        categories.map { c ->
            c to when (c.auto) {
                // Sections automatiques (créées par l'admin à la place des rangées fixes « Séries » / « Films »).
                "series" -> catalog.filter { !it.isFilm }
                "films" -> catalog.filter { it.isFilm }
                else -> c.items.mapNotNull { k -> if (k.startsWith("a:")) ads[k.removePrefix("a:")]?.asTitle() else byId[k] }
            }
        }.filter { it.second.isNotEmpty() }
    }
    val ctx = LocalContext.current
    // Toucher une carte : fiche d'une série / d'un film ; une annonce ouvre son lien (sans lien : rien).
    val open: (Title) -> Unit = { t ->
        val ad = t.ad
        if (ad == null) sheet = t.id
        else ad.link?.let { url ->
            runCatching {
                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
    val catFilter = filter.removePrefix("cat:").takeIf { filter.startsWith("cat:") }
    // Les annonces ne restent que sur « Tout ».
    val keep: (Title) -> Boolean = when (filter) {
        F_SERIES -> { t -> !t.isFilm && t.ad == null }
        F_FILMS -> { t -> t.isFilm }
        else -> { _ -> true }
    }
    val catTitles = allRows.firstOrNull { it.first.id == catFilter }?.second
    val visible = remember(catalog, filter, catTitles) { catTitles ?: catalog.filter(keep) }
    val rows = remember(allRows, filter) {
        if (catFilter != null) emptyList()
        else allRows.map { (c, l) -> c to l.filter(keep) }.filter { it.second.isNotEmpty() }
    }
    val newEps by Repo.newEpisodes.collectAsStateWithLifecycle()
    val resume = remember(catalog, progress, hidden, filter, catTitles, newEps) {
        Repo.continueWatching(catalog, progress, hidden, newEps)
            .filter { (p, _) -> if (catTitles != null) catTitles.any { it.id == p.title.id } else keep(p.title) }
    }
    // À la une : titres marqués dans l'admin, sinon les 3 plus récents.
    val hero = remember(visible) {
        val real = visible.filter { it.ad == null }
        real.filter { it.featured }.take(6).ifEmpty { real.sortedByDescending { it.createdAt }.take(3) }
    }
    val active = downloads.values.count { it.status == DlStatus.RUNNING || it.status == DlStatus.QUEUED }

    val header: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = statusBarTop() + 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Logo(30.dp)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { sheet = SHEET_SEARCH }) {
                Icon(Icons.Filled.Search, "Rechercher", tint = Color.White)
            }
            IconButton(onClick = { sheet = SHEET_REQUEST }) {
                Icon(Icons.Filled.Edit, "Soumettre une requête", tint = Color.White)
            }
            IconButton(onClick = { sheet = SHEET_DOWNLOADS }) {
                BadgedBox(badge = { if (active > 0) Badge(containerColor = Xyd.Grey) { Text("$active", color = Xyd.Black) } }) {
                    Icon(XIcons.Download, "Téléchargements", tint = Color.White)
                }
            }
            IconButton(onClick = { sheet = SHEET_SETTINGS }) {
                Icon(Icons.Filled.Settings, "Réglages", tint = Color.White)
            }
        }
    }
    val chips: @Composable () -> Unit = {
        val options = buildList {
            add(F_ALL to "Tout")
            if (catalog.any { !it.isFilm }) add(F_SERIES to "Séries")
            if (catalog.any { it.isFilm }) add(F_FILMS to "Films")
            // Pastille de filtre seulement pour les sections titrées qui ont des séries / films.
            allRows.filter { (c, l) -> c.auto == null && c.showTitle && l.any { it.ad == null } }.forEach { (c, _) -> add("cat:${c.id}" to c.name) }
        }
        // Fond de chaque filtre : le dernier contenu ajouté de ce qu'il filtre (flouté sous du verre).
        val newest: (List<Title>) -> String? = { l -> l.filter { it.ad == null }.maxByOrNull { it.createdAt }?.let { it.backdrop ?: it.poster } }
        val coverOf: (String) -> String? = { key ->
            when (key) {
                F_ALL -> newest(catalog)
                F_SERIES -> newest(catalog.filter { !it.isFilm })
                F_FILMS -> newest(catalog.filter { it.isFilm })
                // Section : son premier élément (le dernier ajouté passe en tête dans l'admin).
                else -> allRows.firstOrNull { "cat:${it.first.id}" == key }?.second?.firstOrNull { it.ad == null }?.let { it.backdrop ?: it.poster }
            }
        }
        if (options.size > 2) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(options, key = { it.first }) { (key, label) ->
                    val on = filter == key
                    FilterPill(label, coverOf(key), on) { filter = if (on && key != F_ALL) F_ALL else key }
                }
            }
        }
    }

    // Barre du bas : visible dès que l'en-tête (et ses boutons) a quitté l'écran.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val dockVisible by remember { derivedStateOf { listState.firstVisibleItemIndex > 0 } }
    var dockOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(dockVisible) { if (!dockVisible) dockOpen = false }
    val dens = LocalDensity.current
    // Flou progressif du contenu derrière la barre : léger fermée, plus fort ouverte.
    val blurPx by androidx.compose.animation.core.animateFloatAsState(
        when { !dockVisible -> 0f; dockOpen -> with(dens) { 13.dp.toPx() }; else -> with(dens) { 6.dp.toPx() } },
        androidx.compose.animation.core.tween(320), label = "dock-blur",
    )
    var listSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    // Bande de flou plus haute que la barre : la transition net → flou s'étale en douceur.
    val bandPx = with(dens) { (DOCK_HEIGHT + 90.dp).toPx() } + WindowInsets.navigationBars.getBottom(dens)
    val blurEffect = remember(listSize, (blurPx / 2f).toInt()) {
        progressiveBlurEffect(listSize.width.toFloat(), listSize.height.toFloat(), bandPx, blurPx)
    }

    PullToRefreshBox(isRefreshing = loading, onRefresh = { Repo.refresh() }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize()
                .onSizeChanged { listSize = it }
                .graphicsLayer { renderEffect = blurEffect },
            state = listState,
        ) {
            when {
                catalog.isEmpty() && session != null && (loading || error == null) -> {
                    item { header() }
                    item { SkeletonHome() }
                }
                hero.isNotEmpty() -> {
                    item(key = "hero-$filter") {
                    Hero(
                        titles = hero, downloads = downloads, header = header,
                        onInfo = { sheet = it.id },
                        onAction = { t ->
                            val target = Repo.resumeTarget(t) ?: return@Hero
                            primaryAction(target, downloads[target.mediaId], onPlay, download)
                        },
                    )
                    }
                    // Filtres sous la bannière (plus par-dessus l'image).
                    item(key = "chips") { chips() }
                }
                else -> {
                    item { header() }
                    item { chips() }
                }
            }

            // Soirée ciné à venir ou en cours (vue « Tout » seulement).
            val ev = events.firstOrNull()
            if (ev != null && filter == F_ALL && catFilter == null) {
                item(key = "event-" + ev.id) { EventSection(ev, downloads, onPlay) }
            }

            if (resume.isNotEmpty()) {
                item { SectionTitle("Continuer à regarder") }
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(resume, key = { it.first.mediaId }) { (p, prog) ->
                            ResumeCard(
                                p, prog, downloads[p.mediaId],
                                newCount = p.title.seasons.sumOf { s -> s.episodes.count { it.id in newEps } },
                                onClick = { if (Downloads.isReady(p.mediaId)) onPlay(p.mediaId) else sheet = p.title.id },
                                onMenu = { resumeMenu = p.mediaId },
                            )
                        }
                    }
                }
            }

            rows.forEach { (c, list) ->
                // Section sans titre (réglée dans l'admin) : juste un peu d'air au-dessus du visuel.
                item(key = "cat-" + c.id) { if (c.showTitle) SectionTitle(c.name) else Spacer(Modifier.height(18.dp)) }
                item(key = "row-" + c.id) {
                    // Style choisi dans l'admin pour cette section.
                    when {
                        c.sectionStyle == "banner" -> BannerRow(list, open)
                        c.cardStyle == "accordion" -> AccordionRow(list, open)
                        c.cardStyle == "warp" -> WarpCarousel(list, open)
                        c.cardStyle == "halo" -> HaloReel(list, open)
                        c.cardStyle == "zoom" -> ZoomSlider(list, open)
                        c.ranked -> RankedRow(list, c.numberPosition, open)
                        else -> PosterRow(list, open)
                    }
                }
            }

            when {
                // Filtre catégorie, Séries ou Films : grille complète.
                catTitles != null || filter == F_SERIES || filter == F_FILMS -> {
                    val label = when {
                        catTitles != null -> allRows.first { it.first.id == catFilter }.first.name
                        filter == F_SERIES -> "Toutes les séries"
                        else -> "Tous les films"
                    }
                    if (visible.isNotEmpty()) {
                        item { SectionTitle(label) }
                        posterGrid(visible, open)
                    }
                }
                // Les rangées « Séries » / « Films » sont gérées comme sections dans l'admin : rien à ajouter ici.
                categories.any { it.auto != null } -> {}
                else -> {
                    val series = visible.filter { !it.isFilm }
                    val films = visible.filter { it.isFilm }
                    if (series.isNotEmpty()) {
                        item { SectionTitle("Séries") }
                        item { PosterRow(series) { sheet = it.id } }
                    }
                    if (films.isNotEmpty()) {
                        item { SectionTitle("Films") }
                        item { PosterRow(films) { sheet = it.id } }
                    }
                }
            }

            if (catalog.isEmpty() && session != null && !loading && error != null) {
                item {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 120.dp, start = 32.dp, end = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Logo(64.dp)
                        Spacer(Modifier.height(20.dp))
                        Text(error ?: "Aucun contenu pour le moment", color = Xyd.Muted, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(16.dp))
                        OutlinedButton(onClick = { Repo.refresh() }) { Text("Réessayer", color = Xyd.Grey) }
                    }
                }
            } else if (catalog.isEmpty() && session != null && !loading) {
                item {
                    Text(
                        "Aucun contenu pour le moment", color = Xyd.Muted, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 80.dp),
                    )
                }
            }

            // Fin de page : la traînée bleue est l'arrière-plan du bas du contenu (bottom 0).
            // Elle défile avec la page : invisible en haut, visible en arrivant tout en bas,
            // derrière le bloc « Il te manque une série ? ».
            item(key = "page-bottom") {
                Box(Modifier.fillMaxWidth()) {
                    AuroraBand(Modifier.align(Alignment.BottomCenter), height = 210.dp)
                    Column(Modifier.fillMaxWidth()) {
                        if (session != null && catalog.isNotEmpty()) RequestCta { sheet = SHEET_REQUEST }
                        Spacer(Modifier.fillMaxWidth().navigationBarsPadding().height(110.dp))
                    }
                }
            }
        }

        BottomDock(
            visible = dockVisible && sheet == null,
            expanded = dockOpen,
            onToggle = { dockOpen = !dockOpen },
            activeDownloads = active,
            onSearch = { dockOpen = false; sheet = SHEET_SEARCH },
            onRequest = { dockOpen = false; sheet = SHEET_REQUEST },
            onDownloads = { dockOpen = false; sheet = SHEET_DOWNLOADS },
            onSettings = { dockOpen = false; sheet = SHEET_SETTINGS },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    resumeMenu?.let { id ->
        val entry = resume.firstOrNull { it.first.mediaId == id }
        if (entry == null) {
            resumeMenu = null
        } else {
            ResumeMenuSheet(
                p = entry.first, d = downloads[id],
                onDismiss = { resumeMenu = null },
                onPlay = { resumeMenu = null; if (Downloads.isReady(id)) onPlay(id) else sheet = entry.first.title.id },
                onInfo = { resumeMenu = null; sheet = entry.first.title.id },
            )
        }
    }

    when (val s = sheet) {
        null -> {}
        SHEET_DOWNLOADS -> DownloadsSheet(onPlay = { sheet = null; onPlay(it) }, onDismiss = { sheet = null })
        SHEET_SETTINGS -> SettingsSheet(onDismiss = { sheet = null })
        SHEET_REQUEST -> RequestSheet(onDismiss = { sheet = null })
        SHEET_SEARCH -> SearchSheet(catalog, onOpen = { sheet = it.id }, onDismiss = { sheet = null })
        else -> catalog.firstOrNull { it.id == s }?.let { t ->
            TitleSheet(t, onPlay = { sheet = null; onPlay(it) }, download = download, onDismiss = { sheet = null })
        } ?: run { sheet = null }
    }

    if (session == null) {
        AuthSheet()
    } else if (accountStatus == "blocked") {
        AccountGate()
    }
}

/** Bas de l'accueil : invitation à demander un film / une série ou à donner son avis. */
@Composable
private fun RequestCta(onClick: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 20.dp).padding(top = 28.dp).fillMaxWidth()
            .clip(RoundedCornerShape(14.dp)).background(Xyd.Card)
            .border(1.dp, Xyd.Line, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Il te manque une série, un film ?", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Xyd.Text)
            Text(
                "Demande-le, donne ton avis ou signale un problème.",
                fontSize = 13.sp, color = Xyd.Muted, lineHeight = 18.sp, modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            "Soumettre",
            Modifier.clip(RoundedCornerShape(10.dp)).background(Xyd.Grey).padding(horizontal = 14.dp, vertical = 8.dp),
            color = Xyd.Black, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        )
    }
}

/** Compte suspendu par l'administrateur : écran verrouillé avec actualisation. */
@Composable
private fun AccountGate() {
    val loading by Repo.loading.collectAsStateWithLifecycle()
    XSheet(onDismiss = {}, locked = true) {
        Column(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Logo(52.dp)
            Spacer(Modifier.height(16.dp))
            Text("Accès suspendu", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Ton accès à xyd a été suspendu par l'administrateur.",
                color = Xyd.Grey, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 20.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
            Spacer(Modifier.height(24.dp))
            Button(
                onClick = { Repo.refresh() }, enabled = !loading,
                modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Xyd.Grey, contentColor = Xyd.Black),
            ) { Text(if (loading) "Vérification…" else "Actualiser", fontWeight = FontWeight.SemiBold) }
            OutlinedButton(
                onClick = { Repo.signOut() }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                shape = RoundedCornerShape(12.dp),
            ) { Text("Se déconnecter", color = Xyd.Grey) }
        }
    }
}

// ---------------------------------------------------------------- Bannière « à la une »

@Composable
private fun Hero(
    titles: List<Title>,
    downloads: Map<String, DownloadItem>,
    header: @Composable () -> Unit,
    onInfo: (Title) -> Unit,
    onAction: (Title) -> Unit,
) {
    val pager = rememberPagerState { titles.size }
    // Défilement automatique toutes les 7 s (suspendu pendant un glissement).
    LaunchedEffect(pager, titles.size) {
        if (titles.size < 2) return@LaunchedEffect
        while (true) {
            delay(7_000)
            if (!pager.isScrollInProgress) pager.animateScrollToPage((pager.currentPage + 1) % titles.size)
        }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(0.7f)) {
        HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
            val t = titles[page]
            Box(Modifier.fillMaxSize()) {
                RemoteImage(t.poster ?: t.backdrop, Modifier.fillMaxSize())
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(0f to Color(0x99000000), 0.25f to Color.Transparent, 0.55f to Color.Transparent, 1f to Xyd.Black)
                    )
                )
                HeroInfo(t, downloads, onInfo, onAction, Modifier.align(Alignment.BottomCenter))
            }
        }
        Column(Modifier.align(Alignment.TopStart).fillMaxWidth()) {
            header()
        }
        if (titles.size > 1) {
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(titles.size) { i ->
                    Box(
                        Modifier.size(if (i == pager.currentPage) 16.dp else 6.dp, 6.dp).clip(CircleShape)
                            .background(if (i == pager.currentPage) Xyd.Grey else Color(0x55FFFFFF))
                    )
                }
            }
        }
    }
}

@Composable
private fun HeroInfo(
    t: Title,
    downloads: Map<String, DownloadItem>,
    onInfo: (Title) -> Unit,
    onAction: (Title) -> Unit,
    modifier: Modifier,
) {
    val progress by Repo.progress.collectAsStateWithLifecycle()
    val target = remember(t, progress) { Repo.resumeTarget(t) }
    val d = target?.let { downloads[it.mediaId] }
    Column(modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // Pas de nom ici : l'affiche le contient déjà.
        val meta = listOfNotNull(
            if (t.isFilm) "Film" else "Série",
            t.year.takeIf { it > 0 }?.toString(),
            if (t.isFilm) fmtDuration(t.durationS).ifBlank { null }
            else "${t.seasons.size} saison${if (t.seasons.size > 1) "s" else ""}",
        )
        Text(meta.joinToString(" · "), color = Xyd.Grey, fontSize = 13.sp)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val pos = target?.let { progress[it.mediaId] }
            val (icon, label) = when (d?.status) {
                DlStatus.DONE -> Icons.Filled.PlayArrow to (if ((pos?.positionMs ?: 0) > 5_000 && pos?.finished != true) "Reprendre" else "Lecture")
                DlStatus.RUNNING -> XIcons.Pause to "${(d!!.fraction * 100).toInt()} %"
                DlStatus.QUEUED -> XIcons.Pause to "En attente"
                DlStatus.PAUSED -> XIcons.Download to "Reprendre"
                DlStatus.FAILED -> XIcons.Download to "Réessayer"
                null -> XIcons.Download to "Télécharger"
            }
            SurgeButton(
                label = label, onClick = { onAction(t) }, icon = icon, height = 44.dp,
                fill = when (d?.status) { DlStatus.DONE -> 1f; DlStatus.RUNNING, DlStatus.PAUSED -> d!!.fraction; else -> 0f },
                active = d?.status == DlStatus.RUNNING || d?.status == DlStatus.QUEUED,
                moving = d?.status == DlStatus.RUNNING,
            )
            Button(
                onClick = { onInfo(t) },
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0x55FFFFFF), contentColor = Color.White),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Icon(Icons.Filled.Info, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text("Infos", fontWeight = FontWeight.SemiBold)
            }
        }
        if (target?.episode != null) {
            Text(target.label, color = Xyd.Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------------------------------------------------------------- Chargement fluide

@Composable
private fun SkeletonHome() {
    Column {
        Box(Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth().aspectRatio(0.85f).clip(RoundedCornerShape(16.dp)).shimmer())
        repeat(2) {
            Box(Modifier.padding(start = 20.dp, top = 20.dp, bottom = 12.dp).size(140.dp, 18.dp).clip(RoundedCornerShape(6.dp)).shimmer())
            Row(Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                repeat(3) { Box(Modifier.width(118.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).shimmer()) }
            }
        }
    }
}

// ---------------------------------------------------------------- Rangées & grilles

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 12.dp),
        color = Xyd.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun Poster(t: Title, modifier: Modifier, onClick: (Title) -> Unit) {
    Column(modifier.clickable { onClick(t) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp))) {
            RemoteImage(t.poster ?: t.backdrop, Modifier.fillMaxSize())
            if (t.poster == null && t.backdrop == null) {
                Text(t.name, Modifier.align(Alignment.Center).padding(8.dp), color = Xyd.Grey, fontWeight = FontWeight.SemiBold)
            }
        }
        Text(t.name, Modifier.padding(top = 6.dp), color = Xyd.Text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Filtre de l'accueil : tuile en verre sur l'image floutée du dernier contenu qu'elle filtre,
 * avec à droite ce même visuel net, posé légèrement incliné comme les fiches des dossiers
 * de téléchargement. Active : liseré blanc, halo bleu (même bleu que les boutons « Surge »).
 */
@Composable
private fun FilterPill(label: String, cover: String?, on: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val dim by androidx.compose.animation.core.animateFloatAsState(if (on) 0.30f else 0.58f, label = "pill-dim")
    val lift by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, label = "pill-lift")
    Box(
        Modifier.height(46.dp)
            .then(if (on) Modifier.drawBehind {
                drawRoundRect(
                    Brush.radialGradient(listOf(Color(0x664C6BFF), Color.Transparent), radius = size.width * 0.8f),
                    topLeft = androidx.compose.ui.geometry.Offset(-8.dp.toPx(), -6.dp.toPx()),
                    size = androidx.compose.ui.geometry.Size(size.width + 16.dp.toPx(), size.height + 12.dp.toPx()),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(16.dp.toPx()),
                )
            } else Modifier)
            .clip(shape)
            .background(Xyd.Card)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (cover != null) RemoteImage(cover, Modifier.matchParentSize().blur(12.dp))
        // Verre : voile + reflet en haut.
        Box(
            Modifier.matchParentSize().background(Color.Black.copy(alpha = dim))
                .background(Brush.verticalGradient(0f to Color.White.copy(alpha = if (on) 0.20f else 0.09f), 0.5f to Color.Transparent)),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                Modifier.padding(start = 14.dp, end = if (cover != null) 10.dp else 14.dp),
                color = Color.White, fontSize = 15.sp,
                fontWeight = if (on) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1,
            )
            if (cover != null) {
                // Visuel net du dernier contenu : fiche inclinée qui dépasse vers le bas, comme dans les dossiers.
                Box(Modifier.width(58.dp).height(46.dp)) {
                    Box(
                        Modifier.width(60.dp).height(40.dp)
                            .graphicsLayer {
                                translationY = (12f - 6f * lift) * density
                                translationX = 4f * density
                                rotationZ = -7f + 3f * lift
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
                                shadowElevation = 6f * density
                                this.shape = RoundedCornerShape(6.dp); clip = true
                            }
                            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(6.dp)),
                    ) { RemoteImage(cover, Modifier.matchParentSize()) }
                }
            }
        }
        // Liseré par-dessus tout.
        Box(Modifier.matchParentSize().border(if (on) 1.3.dp else 1.dp, Color.White.copy(alpha = if (on) 0.85f else 0.12f), shape))
    }
}

/** Annonce dans une rangée d'affiches : même hauteur que les affiches, largeur selon son format. */
@Composable
private fun AdPoster(t: Title, onClick: (Title) -> Unit) {
    val ad = t.ad ?: return
    // Hauteur des affiches ; un format très large (bandeau) est plafonné en largeur et devient plus bas.
    val w = minOf(118.dp * 1.5f * ad.aspect, 300.dp)
    Box(
        Modifier.width(w).aspectRatio(ad.aspect).then(if (ad.free) Modifier else Modifier.clip(RoundedCornerShape(10.dp)))
            .clickable(enabled = ad.link != null) { onClick(t) },
    ) {
        // Titre / description / bouton éventuels sont écrits sur le média (AdMedia).
        AdMedia(ad, Modifier.fillMaxSize())
    }
}

/**
 * Style de section « Bannière » : visuels pleine largeur, à leur format (un seul = toute la largeur,
 * plusieurs = défilement horizontal avec le suivant qui dépasse). Tout le visuel est cliquable.
 */
@Composable
private fun BannerRow(titles: List<Title>, onClick: (Title) -> Unit) {
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val w = if (titles.size == 1) maxWidth - 32.dp else maxWidth - 56.dp
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(titles, key = { it.id }) { t ->
                val aspect = t.ad?.aspect ?: (16f / 9f)
                val clickable = t.ad == null || t.ad.link != null
                Box(
                    Modifier.width(w).aspectRatio(aspect).then(if (t.ad?.free == true) Modifier else Modifier.clip(RoundedCornerShape(14.dp)))
                        .then(if (clickable) Modifier.clickable { onClick(t) } else Modifier),
                ) {
                    if (t.ad != null) AdMedia(t.ad, Modifier.fillMaxSize())
                    else RemoteImage(t.backdrop ?: t.poster, Modifier.fillMaxSize())
                    if (t.ad == null) {
                        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color(0xB3000000))))
                        Text(t.name, Modifier.align(Alignment.BottomStart).padding(14.dp), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterRow(titles: List<Title>, onClick: (Title) -> Unit) {
    val flip = rememberFlipState()
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(titles, key = { it.id }) { t ->
            if (t.ad != null) AdPoster(t, onClick)
            else if (t.isFilm) Poster(t, Modifier.width(118.dp), onClick)
            else Column(Modifier.zIndex(if (flip.value == t.id) 1f else 0f).width(118.dp).flipGestures(t, flip, onClick)) {
                FlipSeriesPoster(t, flip.value == t.id, onOpen = { flip.value = null; onClick(t) }, Modifier.fillMaxWidth())
                Text(t.name, Modifier.padding(top = 6.dp), color = Xyd.Text, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Une seule série retournée à la fois ; elle se remet d'elle-même au bout de 8 s. */
@Composable
private fun rememberFlipState(): androidx.compose.runtime.MutableState<String?> {
    val flip = remember { mutableStateOf<String?>(null) }
    LaunchedEffect(flip.value) { if (flip.value != null) { delay(8000); flip.value = null } }
    return flip
}

/** Appui long : retourne la série (avec vibration). Toucher : ouvre la fiche, ou remet la carte si elle est retournée. */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.flipGestures(t: Title, flip: androidx.compose.runtime.MutableState<String?>, onClick: (Title) -> Unit): Modifier =
    composed {
        val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        combinedClickable(
            onClick = { if (flip.value == t.id) flip.value = null else onClick(t) },
            onLongClick = {
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                flip.value = if (flip.value == t.id) null else t.id
            },
        )
    }

/** Grille 3 colonnes insérée dans la LazyColumn (une ligne = un item). */
private fun androidx.compose.foundation.lazy.LazyListScope.posterGrid(titles: List<Title>, onClick: (Title) -> Unit) {
    items(titles.chunked(3), key = { row -> "grid-" + row.first().id }) { row ->
        Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            row.forEach { t -> Poster(t, Modifier.weight(1f), onClick) }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** Rangée « classement » : grand numéro à gauche de l'affiche (Top 10). */
@Composable
private fun RankedRow(titles: List<Title>, numberPosition: String = "bottom-start", onClick: (Title) -> Unit) {
    // Numéro : en haut ou en bas, à gauche ou à droite de l'affiche (réglé dans l'admin).
    val top = numberPosition.startsWith("top")
    val end = numberPosition.endsWith("end")
    val flip = rememberFlipState()
    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        itemsIndexed(titles, key = { _, t -> t.id }) { i, t ->
            Box(Modifier.zIndex(if (flip.value == t.id) 1f else 0f).width(if (i + 1 >= 10) 186.dp else 160.dp).then(if (t.isFilm || t.ad != null) Modifier.clickable(enabled = t.ad == null || t.ad.link != null) { onClick(t) } else Modifier.flipGestures(t, flip, onClick))) {
                Text(
                    "${i + 1}",
                    Modifier.align(
                        when {
                            top && end -> Alignment.TopEnd
                            top -> Alignment.TopStart
                            end -> Alignment.BottomEnd
                            else -> Alignment.BottomStart
                        },
                    ).offset(y = if (top) (-22).dp else 18.dp),
                    color = Color(0xFF3A3A3A), fontSize = 112.sp, fontWeight = FontWeight.Black,
                    letterSpacing = (-6).sp, maxLines = 1, softWrap = false,
                )
                if (!t.isFilm && t.ad == null) {
                    FlipSeriesPoster(t, flip.value == t.id, onOpen = { flip.value = null; onClick(t) }, Modifier.align(if (end) Alignment.CenterStart else Alignment.CenterEnd).width(110.dp))
                } else Box(Modifier.align(if (end) Alignment.CenterStart else Alignment.CenterEnd).width(110.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp))) {
                    RemoteImage(t.poster ?: t.backdrop, Modifier.fillMaxSize())
                    if (t.poster == null && t.backdrop == null) {
                        Text(t.name, Modifier.align(Alignment.Center).padding(8.dp), color = Xyd.Grey, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Continuer à regarder

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ResumeCard(p: Playable, prog: Progress, d: DownloadItem?, newCount: Int = 0, onClick: () -> Unit, onMenu: () -> Unit) {
    Column(Modifier.width(260.dp).combinedClickable(onClick = onClick, onLongClick = onMenu)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp))) {
            RemoteImage(p.title.backdrop ?: p.title.poster, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))))
            Box(
                Modifier.align(Alignment.Center).size(44.dp).clip(CircleShape).background(Color(0x99000000)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(if (d?.status == DlStatus.DONE) Icons.Filled.PlayArrow else XIcons.Download, null, tint = Xyd.Text)
            }
            if (prog.positionMs > 0) {
                SurgeBar(prog.fraction, moving = false, modifier = Modifier.align(Alignment.BottomCenter), height = 3.dp)
            }
            if (newCount > 0) NewBadge(if (newCount == 1) "Nouvel épisode" else "$newCount nouveaux épisodes", Modifier.align(Alignment.TopStart).padding(8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text(p.title.name, color = Xyd.Text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p.episode != null) {
                    Text(
                        (if (prog.positionMs == 0L) "À suivre · " else "") + p.label,
                        color = Xyd.Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onMenu, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.MoreVert, "Options", tint = Xyd.Muted, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** Pastille bleue « Nouvel épisode ». */
@Composable
fun NewBadge(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF2F5BFF)).padding(horizontal = 7.dp, vertical = 3.dp),
        color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1,
    )
}

/** Menu d'un élément de « Continuer à regarder » (appui long ou ⋮). */
@Composable
private fun ResumeMenuSheet(p: Playable, d: DownloadItem?, onDismiss: () -> Unit, onPlay: () -> Unit, onInfo: () -> Unit) {
    XSheet(onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 16.dp)) {
            Row(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                RemoteImage(p.title.backdrop ?: p.title.poster, Modifier.width(96.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)))
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(p.title.name, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (p.episode != null) Text(p.label, color = Xyd.Muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            MenuRow(if (d?.status == DlStatus.DONE) Icons.Filled.PlayArrow else XIcons.Download,
                if (d?.status == DlStatus.DONE) "Lire" else "Télécharger / voir", onClick = onPlay)
            MenuRow(Icons.Filled.Info, "Infos et épisodes", onClick = onInfo)
            MenuRow(Icons.Filled.Check, if (p.episode != null) "Marquer cet épisode comme vu" else "Marquer comme vu") {
                Repo.markWatched(p); onDismiss()
            }
            MenuRow(Icons.Filled.Close, "Retirer de « Continuer à regarder »") {
                Repo.hideFromContinue(p.title.id); onDismiss()
            }
            if (d != null) {
                MenuRow(Icons.Filled.Delete, "Supprimer le téléchargement", danger = true) {
                    Downloads.remove(p.mediaId); onDismiss()
                }
            }
        }
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, danger: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (danger) Xyd.Danger else Xyd.Grey, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, color = if (danger) Xyd.Danger else Xyd.Text, fontSize = 15.sp)
    }
}
