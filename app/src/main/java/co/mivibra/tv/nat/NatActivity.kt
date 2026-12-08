package co.mivibra.tv.nat

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import coil.compose.AsyncImage
import coil.request.ImageRequest
import co.mivibra.tv.PlayerActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * MiVibra TV nativa (Compose for TV): Inicio, Películas, Series, En vivo y Buscar.
 * Todo sale de la base SQLite por partes; en pantalla solo se dibuja lo que se ve.
 */
class NatActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { NatApp(onClose = { finish() }) }
    }
}

private val BG = Color(0xFF0D0E11)
private val ACCENT = Color(0xFFFF6A3D)
private val TABS = listOf("Inicio", "Películas", "Series", "En vivo", "Buscar")

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun NatApp(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf("") }
    var errors by remember { mutableStateOf(listOf<String>()) }
    var ver by remember { mutableIntStateOf(0) }          // sube cuando termina de cargar: las filas se vuelven a leer
    var series by remember { mutableStateOf<NatDb.Item?>(null) }

    fun reload(force: Boolean) {
        scope.launch {
            loading = "Preparando…"
            errors = withContext(Dispatchers.IO) { NatLoader.load(ctx, force) { t -> scope.launch { loading = t } } }
            loading = ""; ver++
        }
    }
    LaunchedEffect(Unit) { if (NatLoader.needsLoad(ctx)) reload(false) }

    BackHandler(enabled = series != null || tab != 0) { if (series != null) series = null else tab = 0 }

    MaterialTheme(colorScheme = darkColorScheme(primary = ACCENT, surface = BG, background = BG)) {
        Box(Modifier.fillMaxSize().background(BG)) {
            Column(Modifier.fillMaxSize()) {
                TopBar(tab, onTab = { tab = it }, onReload = { reload(true) }, onClose = onClose)
                if (loading.isNotBlank()) Text(loading, color = Color(0xFFB8BCC4), fontSize = 14.sp, modifier = Modifier.padding(horizontal = 40.dp, vertical = 4.dp))
                errors.forEach { Text(it, color = Color(0xFFFFB13D), fontSize = 13.sp, modifier = Modifier.padding(horizontal = 40.dp)) }
                key(ver) {
                    when (tab) {
                        0 -> HomeScreen(onOpen = { open(ctx, it) { s -> series = s } })
                        1 -> KindScreen(NatDb.MOVIE, onOpen = { open(ctx, it) { s -> series = s } })
                        2 -> KindScreen(NatDb.SERIES, onOpen = { open(ctx, it) { s -> series = s } })
                        3 -> KindScreen(NatDb.LIVE, onOpen = { open(ctx, it) { s -> series = s } })
                        else -> SearchScreen(onOpen = { open(ctx, it) { s -> series = s } })
                    }
                }
            }
            series?.let { SeriesScreen(it, onClose = { series = null }) }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TopBar(tab: Int, onTab: (Int) -> Unit, onReload: () -> Unit, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { first.requestFocus() } catch (_: Exception) {} }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 40.dp, end = 40.dp, top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("MiVibra", color = ACCENT, fontWeight = FontWeight.Black, fontSize = 22.sp, modifier = Modifier.padding(end = 24.dp))
        TABS.forEachIndexed { i, t ->
            Pill(t, selected = tab == i, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier) { onTab(i) }
        }
        Spacer(Modifier.width(24.dp))
        Pill("Actualizar", selected = false) { onReload() }
        Pill("Volver a la app", selected = false) { onClose() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Pill(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.padding(end = 8.dp),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color(0x33FFFFFF) else Color.Transparent,
            contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f)
    ) { Text(text, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
}

// ---------------- Inicio: filas por categoría (cada fila se lee de la base solo cuando aparece) ----------------
@Composable
private fun HomeScreen(onOpen: (NatDb.Item) -> Unit) {
    val ctx = LocalContext.current
    var rows by remember { mutableStateOf<List<Triple<Int, String, String>>>(emptyList()) }
    LaunchedEffect(Unit) {
        rows = withContext(Dispatchers.IO) {
            val db = NatDb.get(ctx); val out = ArrayList<Triple<Int, String, String>>()
            if (db.count(NatDb.MOVIE) > 0) out.add(Triple(NatDb.MOVIE, "", "Películas recientes"))
            if (db.count(NatDb.SERIES) > 0) out.add(Triple(NatDb.SERIES, "", "Series recientes"))
            val mg = db.groups(NatDb.MOVIE).take(8); val sg = db.groups(NatDb.SERIES).take(6); val lg = db.groups(NatDb.LIVE).take(6)
            val n = maxOf(mg.size, sg.size, lg.size)
            for (i in 0 until n) {
                mg.getOrNull(i)?.let { out.add(Triple(NatDb.MOVIE, it.first, it.first)) }
                sg.getOrNull(i)?.let { out.add(Triple(NatDb.SERIES, it.first, it.first)) }
                lg.getOrNull(i)?.let { out.add(Triple(NatDb.LIVE, it.first, it.first)) }
            }
            out
        }
    }
    if (rows.isEmpty()) { Empty(); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 60.dp)) {
        items(rows, key = { it.first.toString() + "|" + it.second + "|" + it.third }) { (kind, grp, title) -> CatRow(kind, grp, title, onOpen) }
    }
}

@Composable
private fun Empty() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("Todavía no hay contenido. Si acabas de abrir esta versión, espera a que termine de cargar tus listas.", color = Color(0xFFB8BCC4), fontSize = 18.sp, modifier = Modifier.padding(60.dp))
    }
}

@Composable
private fun CatRow(kind: Int, grp: String, title: String, onOpen: (NatDb.Item) -> Unit) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf<List<NatDb.Item>>(emptyList()) }
    LaunchedEffect(kind, grp) {
        items = withContext(Dispatchers.IO) { val db = NatDb.get(ctx); if (grp.isEmpty()) db.latest(kind, 30) else db.byGroup(kind, grp, 30) }
    }
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 14.dp)) {
        Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 40.dp, bottom = 8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 40.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            items(items, key = { it.id }) { Poster(it, onOpen) }
        }
    }
}

// ---------------- Tarjeta ----------------
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Poster(it: NatDb.Item, onOpen: (NatDb.Item) -> Unit) {
    val live = it.kind == NatDb.LIVE
    val w = if (live) 200.dp else 130.dp; val h = if (live) 112.dp else 195.dp
    val ctx = LocalContext.current
    Column(Modifier.width(w)) {
        Surface(
            onClick = { onOpen(it) },
            modifier = Modifier.size(w, h),
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
            colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF1A1C21), focusedContainerColor = Color(0xFF1A1C21)),
            border = ClickableSurfaceDefaults.border(focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, Color.White))),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f)
        ) {
            Box(Modifier.fillMaxSize()) {
                Text(it.name, color = Color(0xFF8A8F98), fontSize = 13.sp, maxLines = 3, modifier = Modifier.align(Alignment.Center).padding(8.dp))
                if (it.logo.isNotBlank()) AsyncImage(
                    model = ImageRequest.Builder(ctx).data(it.logo).size(if (live) 300 else 260, if (live) 170 else 390).crossfade(false).build(),
                    contentDescription = it.name, contentScale = if (live) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(if (live) Modifier.padding(14.dp) else Modifier))
            }
        }
        Text(it.name, color = Color(0xFFD6D9DC), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
    }
}

// ---------------- Películas / Series / En vivo: categorías a la izquierda y cuadrícula paginada ----------------
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun KindScreen(kind: Int, onOpen: (NatDb.Item) -> Unit) {
    val ctx = LocalContext.current
    var groups by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var sel by remember(kind) { mutableStateOf("") }
    var items by remember { mutableStateOf<List<NatDb.Item>>(emptyList()) }
    var limit by remember(kind, sel) { mutableIntStateOf(120) }
    LaunchedEffect(kind) { groups = withContext(Dispatchers.IO) { NatDb.get(ctx).groups(kind) }; if (sel.isEmpty()) sel = groups.firstOrNull()?.first.orEmpty() }
    LaunchedEffect(kind, sel, limit) { if (sel.isNotEmpty()) items = withContext(Dispatchers.IO) { NatDb.get(ctx).byGroup(kind, sel, limit) } }
    if (groups.isEmpty()) { Empty(); return }
    val wide = LocalConfiguration.current.screenWidthDp >= 700
    Row(Modifier.fillMaxSize().padding(start = if (wide) 30.dp else 10.dp, top = 8.dp)) {
        LazyColumn(Modifier.width(if (wide) 260.dp else 130.dp).fillMaxHeight(), contentPadding = PaddingValues(bottom = 40.dp)) {
            items(groups, key = { it.first }) { (g, n) ->
                Surface(onClick = { sel = g }, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp, horizontal = 4.dp),
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
                    colors = ClickableSurfaceDefaults.colors(containerColor = if (g == sel) Color(0x26FFFFFF) else Color.Transparent, contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1f)) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(g, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Text(n.toString(), fontSize = 12.sp, color = Color(0xFF8A8F98))
                    }
                }
            }
        }
        val live = kind == NatDb.LIVE
        LazyVerticalGrid(GridCells.Adaptive(if (live) 210.dp else 140.dp), Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 30.dp, bottom = 60.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(items, key = { _, it -> it.id }) { i, it ->
                // Al acercarse al final se leen 120 más (nunca se carga la categoría entera)
                if (i == items.size - 20 && items.size >= limit) LaunchedEffect(limit) { limit += 120 }
                Poster(it, onOpen)
            }
        }
    }
}

// ---------------- Buscar ----------------
@Composable
private fun SearchScreen(onOpen: (NatDb.Item) -> Unit) {
    val ctx = LocalContext.current
    var q by rememberSaveable { mutableStateOf(ctx.getSharedPreferences("nat", 0).getString("q", "").orEmpty()) }
    var res by remember { mutableStateOf<List<NatDb.Item>>(emptyList()) }
    LaunchedEffect(q) {
        kotlinx.coroutines.delay(250)
        ctx.getSharedPreferences("nat", 0).edit().putString("q", q).apply()
        res = if (q.trim().length < 2) emptyList() else withContext(Dispatchers.IO) { NatDb.get(ctx).search(q) }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 40.dp, vertical = 10.dp)) {
        BasicTextField(q, { q = it }, singleLine = true, cursorBrush = SolidColor(ACCENT),
            textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 22.sp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier.fillMaxWidth().background(Color(0xFF1A1C21), RoundedCornerShape(12.dp)).padding(16.dp),
            decorationBox = { inner -> if (q.isEmpty()) Text("Busca películas, series o canales…", color = Color(0xFF8A8F98), fontSize = 22.sp); inner() })
        Spacer(Modifier.height(14.dp))
        LazyVerticalGrid(GridCells.Adaptive(140.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(res, key = { _, it -> it.id }) { _, it -> Poster(it, onOpen) }
        }
    }
}

// ---------------- Serie: temporadas y capítulos ----------------
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun SeriesScreen(s: NatDb.Item, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var eps by remember(s.id) { mutableStateOf<List<NatDb.Ep>?>(null) }
    var err by remember(s.id) { mutableStateOf("") }
    var season by remember(s.id) { mutableIntStateOf(-1) }
    LaunchedEffect(s.id) {
        try { eps = withContext(Dispatchers.IO) { NatLoader.episodes(ctx, s) }; season = eps?.firstOrNull()?.season ?: -1 }
        catch (e: Exception) { err = e.message ?: "No se pudieron leer los capítulos"; eps = emptyList() }
    }
    val first = remember { FocusRequester() }
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xF20D0E11), Color(0xE60D0E11))))) {
        Row(Modifier.fillMaxSize().padding(40.dp)) {
            Column(Modifier.width(220.dp)) {
                if (s.logo.isNotBlank()) AsyncImage(ImageRequest.Builder(ctx).data(s.logo).size(330, 495).build(), s.name, Modifier.size(200.dp, 300.dp), contentScale = ContentScale.Crop)
                Text(s.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                Spacer(Modifier.height(10.dp))
                Pill("Volver", false) { onClose() }
            }
            Column(Modifier.fillMaxSize().padding(start = 30.dp)) {
                val list = eps
                when {
                    list == null -> Text("Cargando capítulos…", color = Color(0xFFB8BCC4))
                    list.isEmpty() -> Text(err.ifBlank { "Esta serie no tiene capítulos" }, color = Color(0xFFFFB13D))
                    else -> {
                        val seasons = list.map { it.season }.distinct()
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items(seasons) { n -> Pill("Temporada $n", n == season) { season = n } } }
                        Spacer(Modifier.height(12.dp))
                        val shown = list.filter { it.season == season }
                        LaunchedEffect(season) { try { first.requestFocus() } catch (_: Exception) {} }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
                            itemsIndexed(shown) { i, e ->
                                Surface(onClick = { play(ctx, shown.map { Triple(it.url, s.name, "T${it.season} · E${it.ep} " + it.name) }, i, false) },
                                    modifier = Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                                    colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFF1A1C21), contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black),
                                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f)) {
                                    Text("${e.ep}. " + e.name.ifBlank { "Capítulo ${e.ep}" }, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(14.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------- Abrir: películas y canales al reproductor; series a sus capítulos ----------------
private fun open(ctx: android.content.Context, it: NatDb.Item, onSeries: (NatDb.Item) -> Unit) {
    if (it.kind == NatDb.SERIES) { onSeries(it); return }
    if (it.kind == NatDb.LIVE) {
        // En vivo: la cola es la categoría (arriba/abajo cambia de canal en el reproductor)
        Thread {
            val g = NatDb.get(ctx).byGroup(NatDb.LIVE, it.grp, 400)
            val idx = g.indexOfFirst { x -> x.id == it.id }.coerceAtLeast(0)
            android.os.Handler(android.os.Looper.getMainLooper()).post { play(ctx, g.map { x -> Triple(x.url, x.name, x.grp) }, idx, true) }
        }.start()
        return
    }
    play(ctx, listOf(Triple(it.url, it.name, it.grp)), 0, false)
}

private fun play(ctx: android.content.Context, q: List<Triple<String, String, String>>, index: Int, live: Boolean) {
    val arr = JSONArray()
    q.forEach { (url, title, sub) -> arr.put(JSONObject().put("url", url).put("title", title).put("subtitle", sub).put("id", "nat:" + url.hashCode())) }
    PlayerActivity.pendingRequest = JSONObject().put("queue", arr).put("index", index).put("live", live).toString()
    ctx.startActivity(Intent(ctx, PlayerActivity::class.java))
}
