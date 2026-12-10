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
import androidx.compose.ui.focus.onFocusChanged
import java.text.SimpleDateFormat
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
    private val playerResult = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val p = NatPlay.pending ?: return@registerForActivityResult; NatPlay.pending = null
        val o = try { JSONObject(r.data?.getStringExtra("result") ?: return@registerForActivityResult) } catch (_: Exception) { return@registerForActivityResult }
        if (p.live || p.item == null) return@registerForActivityResult
        val q = p.queue.getOrNull(o.optInt("index", 0)) ?: return@registerForActivityResult
        val pos = o.optLong("position"); val dur = o.optLong("duration")
        Thread { NatDb.get(this).saveProgress(p.item, q.first, q.third, pos, dur); runOnUiThread { NatPlay.tick.intValue++ } }.start()
    }
    companion object {
        @Volatile var open = false
        /** La app normal está abierta solo para una sección (Música, Juegos…): no carga el catálogo y al volver regresa aquí */
        @Volatile var webLite = false
        fun isTv(c: android.content.Context) = co.mivibra.tv.BuildConfig.FLAVOR == "tv" ||
            (c.getSystemService(android.content.Context.UI_MODE_SERVICE) as android.app.UiModeManager).currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
            c.packageManager.hasSystemFeature("android.software.leanback")
        /** Abrir sola al encender: en Android TV por defecto (se puede apagar), y solo si ya tiene listas */
        fun autoStart(c: android.content.Context): Boolean {
            val p = c.getSharedPreferences("nat", 0)
            val has = (p.getString("lists", "[]") ?: "[]").length > 4
            return has && p.getBoolean("auto", isTv(c))
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        open = true
        NatTheme.load(this)
        NatPlay.launch = { playerResult.launch(it) }
        setContent { NatApp(onClose = { finish() }) }
    }
    override fun onDestroy() { super.onDestroy(); NatPlay.launch = null; open = false }
}

/** Lo que se está reproduciendo (para guardar «Continuar viendo» al volver del reproductor) */
object NatPlay {
    class Pending(val item: NatDb.Item?, val queue: List<Triple<String, String, String>>, val live: Boolean)
    var pending: Pending? = null
    var launch: ((Intent) -> Unit)? = null
    val tick = mutableIntStateOf(0)
}

private val BG get() = NatTheme.base
private val ACCENT get() = NatTheme.accent
private val TABS = listOf("Inicio", "En vivo", "Películas", "Series", "Buscar", "Mi lista", "Más")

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
    var detail by remember { mutableStateOf<NatDb.Item?>(null) }
    var coll by remember { mutableStateOf<String?>(null) }
    val tick by NatPlay.tick

    val profiles = remember { Profiles.all(ctx) }
    var who by remember { mutableStateOf(if (profiles.size <= 1) profiles.firstOrNull() ?: Profiles.P("", "", false, "", "") else Profiles.recent(ctx, profiles)) }
    var adult by remember { mutableStateOf(false) }
    var askAdult by remember { mutableStateOf(false) }
    fun reload(force: Boolean) {
        scope.launch {
            loading = "Preparando…"
            // Lo primero que llega ya se muestra (no espera a que terminen todas las listas)
            // Si ya había contenido no se redibuja nada al terminar (antes la pantalla se reiniciaba sola mientras la usabas)
            val had = withContext(Dispatchers.IO) { NatDb.get(ctx).let { d -> d.count(NatDb.MOVIE) + d.count(NatDb.LIVE) + d.count(NatDb.SERIES) } } > 0
            var first = !had
            NatLoader.onPart = { scope.launch { if (first) { first = false; ver++ } } }
            errors = withContext(Dispatchers.IO) { NatLoader.load(ctx, force) { t -> scope.launch { loading = t } } }
            NatLoader.onPart = null
            loading = ""; if (!had || force) ver++
            // La guía va después, sin apurar: las filas ya se pueden usar
            if (withContext(Dispatchers.IO) { NatEpg.stale(ctx) }) { withContext(Dispatchers.IO) { NatEpg.load(ctx) { } } }
        }
    }
    LaunchedEffect(Unit) { if (NatLoader.needsLoad(ctx)) reload(false) else if (withContext(Dispatchers.IO) { NatEpg.stale(ctx) }) { withContext(Dispatchers.IO) { NatEpg.load(ctx) { } } } }
    // Perfil elegido: qué se ve (infantil / +18) y de quién son Continuar viendo y Mi lista
    LaunchedEffect(who, adult) { val w = who ?: return@LaunchedEffect; NatDb.get(ctx).pid = w.id; NatDb.get(ctx).kidsOnly = w.kids; NatDb.get(ctx).adultOk = adult && !w.kids; ver++ }
    if (who == null) {
        MaterialTheme(colorScheme = darkColorScheme(primary = ACCENT, surface = BG, background = BG)) {
            ProfilePicker(profiles, Profiles.current(ctx), onPick = { who = it; Profiles.setCurrent(ctx, it.id); Profiles.markPicked(ctx) }, onClose = onClose)
        }
        return
    }
    val me = who!!

    // Atrás en el Inicio sale de la app (antes dejaba ver la versión normal que está detrás)
    val act = ctx as? android.app.Activity
    BackHandler(enabled = true) { if (coll != null) coll = null else if (series != null) series = null else if (detail != null) detail = null else if (tab != 0) tab = 0 else act?.moveTaskToBack(true) }
    val go: (NatDb.Item) -> Unit = { open(ctx, it, onSeries = { s -> series = s }, onMovie = { m -> detail = m }) }

    val navFirst = remember { FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(80); try { navFirst.requestFocus() } catch (_: Exception) {} }
    MaterialTheme(colorScheme = darkColorScheme(primary = ACCENT, surface = BG, background = BG)) {
        Box(Modifier.fillMaxSize().background(BG).background(Brush.radialGradient(listOf(ACCENT.copy(alpha = .16f), Color.Transparent), center = androidx.compose.ui.geometry.Offset(200f, 0f), radius = 1100f))) {
            Row(Modifier.fillMaxSize()) {
                SideBar(tab, onTab = { tab = it }, onMore = { tab = 6 }, first = navFirst)
                Column(Modifier.fillMaxSize().padding(start = 24.dp)) {
                    // Arriba: título de la sección, +18, actualizar, abrir así y el perfil con su foto
                    Row(Modifier.fillMaxWidth().padding(top = 18.dp, end = 30.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(TABS[tab], color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black)
                        Spacer(Modifier.weight(1f))
                        if (!me.kids && Profiles.adultPin(ctx).isNotBlank()) RoundIc(Ic.lock, adult) { if (adult) adult = false else askAdult = true }
                        RoundIc(Ic.refresh) { reload(true) }
                        var auto by remember { mutableStateOf(ctx.getSharedPreferences("nat", 0).getBoolean("auto", NatActivity.isTv(ctx))) }
                        Spacer(Modifier.width(8.dp))
                        Pill(if (auto) "Abrir así: sí" else "Abrir así: no", auto) { auto = !auto; ctx.getSharedPreferences("nat", 0).edit().putBoolean("auto", auto).apply() }
                        ProfileChip(me.name, me.avatar, if (profiles.size > 1) ({ who = null; adult = false }) else null)
                    }
                    if (loading.isNotBlank()) Text(loading, color = Color(0xFFB8BCC4), fontSize = 14.sp, modifier = Modifier.padding(vertical = 2.dp))
                    // Un solo aviso corto (antes cada lista caída ocupaba una línea y tapaba todo)
                    if (errors.isNotEmpty() && loading.isBlank()) Text((if (errors.size == 1) errors[0] else "${errors.size} listas no respondieron") + " · se usa lo último guardado", color = Color(0xFFFFB13D), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    key(ver) {
                        when (tab) {
                            0 -> key(tick) { HomeScreen(onOpen = go, onPlay = { m -> play(ctx, listOf(Triple(m.url, m.name, m.grp)), 0, false, m) }, onExplore = { k -> coll = k }) }
                            1 -> LiveScreen(onOpen = go)
                            2 -> KindScreen(NatDb.MOVIE, onOpen = go)
                            3 -> KindScreen(NatDb.SERIES, onOpen = go)
                            4 -> SearchScreen(onOpen = go)
                            5 -> key(tick) { FavScreen(onOpen = go) }
                            else -> MoreScreen(me.id, onFull = onClose)
                        }
                    }
                }
            }
            coll?.let { k -> Box(Modifier.fillMaxSize().background(BG)) { CollectionScreen(k, onOpen = go, onKey = { coll = it }, onBack = { coll = null }) } }
            detail?.let { DetailScreen(it, onClose = { detail = null }, onOpen = { x -> detail = null; go(x) }) }
            if (askAdult) PinDialog("PIN +18", Profiles.adultPin(ctx), onOk = { askAdult = false; adult = true }, onCancel = { askAdult = false })
            series?.let { SeriesScreen(it, onClose = { series = null }) }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TopBar(tab: Int, onTab: (Int) -> Unit, onReload: () -> Unit, onClose: () -> Unit, profile: String, onProfile: (() -> Unit)?, adultLabel: String?, onAdult: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { try { first.requestFocus() } catch (_: Exception) {} }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 40.dp, end = 40.dp, top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("MiVibra", color = ACCENT, fontWeight = FontWeight.Black, fontSize = 22.sp, modifier = Modifier.padding(end = 24.dp))
        TABS.forEachIndexed { i, t ->
            Pill(t, selected = tab == i, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier) { onTab(i) }
        }
        Spacer(Modifier.width(24.dp))
        if (adultLabel != null) Pill(adultLabel, adultLabel.endsWith("✓")) { onAdult() }
        if (onProfile != null) Pill("👤 " + profile, false) { onProfile() }
        val c = LocalContext.current
        var auto by remember { mutableStateOf(c.getSharedPreferences("nat", 0).getBoolean("auto", NatActivity.isTv(c))) }
        Pill(if (auto) "Abrir así: sí" else "Abrir así: no", auto) { auto = !auto; c.getSharedPreferences("nat", 0).edit().putBoolean("auto", auto).apply() }
        Pill("Actualizar", selected = false) { onReload() }
        Pill("Más (app completa)", selected = false) { onClose() }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Pill(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var foc by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        modifier = modifier.padding(end = 8.dp).onFocusChanged { foc = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) Color(0x33FFFFFF) else Color.Transparent,
            contentColor = Color.White, focusedContainerColor = Color.White, focusedContentColor = Color.Black),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.0f)
    ) { Text(text, color = if (foc) Color.Black else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
}

// ---------------- Inicio: filas por categoría (cada fila se lee de la base solo cuando aparece) ----------------
@Composable
private fun HomeScreen(onOpen: (NatDb.Item) -> Unit, onPlay: (NatDb.Item) -> Unit, onExplore: (String) -> Unit) {
    val ctx = LocalContext.current
    var rows by remember { mutableStateOf<List<Triple<Int, String, String>>>(emptyList()) }
    LaunchedEffect(Unit) {
        rows = withContext(Dispatchers.IO) {
            // Orden del Inicio: lo tuyo, estrenos, recién agregado, secciones (anime, doramas…), categorías y canales
            val db = NatDb.get(ctx); val out = ArrayList<Triple<Int, String, String>>()
            if (db.progress(1).isNotEmpty()) out.add(Triple(-1, "", "Continuar viendo"))
            if (db.favs().isNotEmpty()) out.add(Triple(-2, "", "Mi lista"))
            if (db.estrenos(NatDb.MOVIE, 1).isNotEmpty()) out.add(Triple(-3, "", "Películas de estreno"))
            if (db.estrenos(NatDb.SERIES, 1).isNotEmpty()) out.add(Triple(-4, "", "Series de estreno"))
            if (db.count(NatDb.MOVIE) > 0) out.add(Triple(NatDb.MOVIE, "", "Películas recién agregadas"))
            if (db.count(NatDb.SERIES) > 0) out.add(Triple(NatDb.SERIES, "", "Series recién agregadas"))
            listOf(Cls.ANIME to "Anime", Cls.DORAMA to "Doramas", Cls.NOVELA to "Novelas", Cls.KIDS to "Para los niños", Cls.DOCU to "Documentales").forEach { (t, n) ->
                if (db.byTag(t, 1).isNotEmpty()) out.add(Triple(-100 - t, "", n)) }
            val mg = db.groups(NatDb.MOVIE).filter { it.first != "Otros" }.take(10); val sg = db.groups(NatDb.SERIES).filter { it.first != "Otros" }.take(8)
            val n = maxOf(mg.size, sg.size)
            for (i in 0 until n) {
                mg.getOrNull(i)?.let { out.add(Triple(NatDb.MOVIE, it.first, "Películas · " + it.first)) }
                sg.getOrNull(i)?.let { out.add(Triple(NatDb.SERIES, it.first, "Series · " + it.first)) }
            }
            db.groups(NatDb.LIVE).take(6).forEach { out.add(Triple(NatDb.LIVE, it.first, "En vivo · " + it.first)) }
            out
        }
    }
    var picks by remember { mutableStateOf<List<NatDb.Item>>(emptyList()) }
    LaunchedEffect(Unit) { picks = withContext(Dispatchers.IO) { val db = NatDb.get(ctx); (db.latest(NatDb.MOVIE, 4) + db.latest(NatDb.SERIES, 3)).shuffled().take(6) } }
    if (rows.isEmpty()) { Empty(); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 60.dp)) {
        if (picks.isNotEmpty()) item(key = "hero") { Hero(picks, onOpen, onPlay) }
        item(key = "explore") { ExploreChips(onExplore) }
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
        items = withContext(Dispatchers.IO) { val db = NatDb.get(ctx); when { kind == -1 -> db.progress(30).map { it.item }; kind == -2 -> db.favs(); kind == -3 -> db.estrenos(NatDb.MOVIE, 30); kind == -4 -> db.estrenos(NatDb.SERIES, 30)
            kind <= -100 -> db.byTag(-100 - kind, 30); grp.isEmpty() -> db.latest(kind, 30); else -> db.byGroup(kind, grp, 30) } }
    }
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 14.dp)) {
        Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 2.dp, bottom = 8.dp))
        LazyRow(contentPadding = PaddingValues(start = 2.dp, end = 30.dp, top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.id }) { x -> if (kind == -1) Poster(x, { resume(ctx, x) }) else Poster(x, onOpen) }
        }
    }
}

// ---------------- Tarjeta ----------------
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun Poster(it: NatDb.Item, onOpen: (NatDb.Item) -> Unit) {
    // Tarjeta como la de la app: imagen arriba y nombre + categoría abajo, dentro de un panel de vidrio
    val live = it.kind == NatDb.LIVE
    val w = if (live) 176.dp else 122.dp; val h = if (live) 99.dp else 183.dp
    val ctx = LocalContext.current
    var foc by remember { mutableStateOf(false) }
    // Sin carátula en la lista: se busca en TMDB (queda guardada)
    var img by remember(it.id) { mutableStateOf(it.logo) }
    if (img.isBlank() && !live) LaunchedEffect(it.id) { withContext(Dispatchers.IO) { NatTmdb.info(ctx, it) }?.poster?.takeIf { p -> p.isNotBlank() }?.let { p -> img = p } }
    Surface(
        onClick = { onOpen(it) },
        modifier = Modifier.width(w).onFocusChanged { f -> foc = f.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(16.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0x12FFFFFF), focusedContainerColor = Color(0x24FFFFFF)),
        border = ClickableSurfaceDefaults.border(border = Border(androidx.compose.foundation.BorderStroke(1.dp, Color(0x21FFFFFF))),
            focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, ACCENT))),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f)
    ) {
        Column {
            Box(Modifier.fillMaxWidth().height(h).background(if (live) Color(0xFF15161A) else Color(0xFF1A1C21))) {
                Text(it.name, color = Color(0xFF8A8F98), fontSize = 13.sp, maxLines = 3, modifier = Modifier.align(Alignment.Center).padding(8.dp))
                if (img.isNotBlank()) AsyncImage(
                    model = ImageRequest.Builder(ctx).data(img).size(if (live) 330 else 300, if (live) 186 else 450).crossfade(false).build(),
                    contentDescription = it.name, contentScale = if (live) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(if (live) Modifier.padding(16.dp) else Modifier))
                if (foc) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(ACCENT))
            }
            Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                Text(it.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(it.grp, color = Color(0xFFA39C94), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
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
        LazyVerticalGrid(GridCells.Adaptive(if (live) 180.dp else 126.dp), Modifier.fillMaxSize(),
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
        LazyVerticalGrid(GridCells.Adaptive(126.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 60.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(res, key = { _, it -> it.id }) { _, it -> Poster(it, onOpen) }
        }
    }
}

// ---------------- Ficha de película (TMDB: fondo, sinopsis, puntuación) ----------------
@Composable
private fun useInfo(it: NatDb.Item): NatTmdb.Info? {
    val ctx = LocalContext.current
    var info by remember(it.id) { mutableStateOf<NatTmdb.Info?>(null) }
    LaunchedEffect(it.id) { info = withContext(Dispatchers.IO) { NatTmdb.info(ctx, it) } }
    return info
}

@Composable
private fun Backdrop(info: NatTmdb.Info?) {
    val ctx = LocalContext.current
    Box(Modifier.fillMaxSize().background(BG)) {
        if (info != null && info.backdrop.isNotBlank()) AsyncImage(ImageRequest.Builder(ctx).data(info.backdrop).size(1280, 720).build(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.45f)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(BG, Color(0xCC0D0E11), Color(0x330D0E11)))))
    }
}

@Composable
private fun Facts(info: NatTmdb.Info?, fallback: String) {
    val parts = listOfNotNull(info?.year?.ifBlank { null }, info?.rating?.takeIf { it > 0 }?.let { "★ " + String.format("%.1f", it) }, info?.genres?.ifBlank { null }, fallback.ifBlank { null })
    if (parts.isNotEmpty()) Text(parts.joinToString("  ·  "), color = Color(0xFFD6D9DC), fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
    if (!info?.overview.isNullOrBlank()) Text(info!!.overview, color = Color(0xFFC9CED6), fontSize = 16.sp, maxLines = 5, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp).widthIn(max = 640.dp))
}

@Composable
private fun FavPill(it: NatDb.Item) {
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    var fav by remember(it.id) { mutableStateOf(false) }
    LaunchedEffect(it.id) { fav = withContext(Dispatchers.IO) { NatDb.get(ctx).isFav(it.id) } }
    Pill(if (fav) "✓ En Mi lista" else "+ Mi lista", fav) { scope.launch { fav = withContext(Dispatchers.IO) { NatDb.get(ctx).toggleFav(it) }; NatPlay.tick.intValue++ } }
}

@Composable
private fun DetailScreen(m: NatDb.Item, onClose: () -> Unit, onOpen: (NatDb.Item) -> Unit) {
    val ctx = LocalContext.current
    val info = useInfo(m)
    var prog by remember(m.id) { mutableStateOf<NatDb.Prog?>(null) }
    val tick by NatPlay.tick
    LaunchedEffect(m.id, tick) { prog = withContext(Dispatchers.IO) { NatDb.get(ctx).progressOf(m.id) } }
    val first = remember { FocusRequester() }
    LaunchedEffect(m.id) { kotlinx.coroutines.delay(50); try { first.requestFocus() } catch (_: Exception) {} }
    Box(Modifier.fillMaxSize()) {
        Backdrop(info)
        Row(Modifier.fillMaxWidth().padding(start = 48.dp, end = 48.dp, top = 40.dp), verticalAlignment = Alignment.Top) {
            val poster = info?.poster?.ifBlank { null } ?: m.logo
            if (poster.isNotBlank()) AsyncImage(ImageRequest.Builder(ctx).data(poster).size(342, 513).build(), m.name, Modifier.size(170.dp, 255.dp), contentScale = ContentScale.Crop)
            Column(Modifier.padding(start = 36.dp)) {
                Text(info?.title?.ifBlank { null } ?: m.name, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Black, maxLines = 2)
                Facts(info, m.grp)
                Row(Modifier.padding(top = 22.dp)) {
                    val p = prog
                    if (p != null) {
                        Pill("▶ Continuar (" + (p.pos / 60000) + " min)", true, Modifier.focusRequester(first)) { play(ctx, listOf(Triple(m.url, m.name, m.grp)), 0, false, m, p.pos) }
                        Pill("Desde el inicio", false) { play(ctx, listOf(Triple(m.url, m.name, m.grp)), 0, false, m) }
                    } else Pill("▶ Reproducir", true, Modifier.focusRequester(first)) { play(ctx, listOf(Triple(m.url, m.name, m.grp)), 0, false, m) }
                    FavPill(m)
                    Pill("Volver", false) { onClose() }
                }
                // Tráiler (abre la app de YouTube oficial con la búsqueda) y parecidos
                Row(Modifier.padding(top = 10.dp)) {
                    Pill("▶ Tráiler", false) {
                        val q = java.net.URLEncoder.encode((info?.title?.ifBlank { null } ?: m.name) + " tráiler " + (info?.year ?: ""), "UTF-8")
                        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/results?search_query=$q"))) } catch (_: Exception) {}
                    }
                }
                // Otras fuentes del mismo título (otra lista o calidad)
                var src by remember(m.id) { mutableStateOf<List<NatDb.Item>>(emptyList()) }
                LaunchedEffect(m.id) { src = withContext(Dispatchers.IO) { NatDb.get(ctx).sources(m) }.filter { s -> s.id != m.id } }
                if (src.isNotEmpty()) Row(Modifier.padding(top = 12.dp)) {
                    Text("Otras fuentes:", color = Color(0xFFA39C94), fontSize = 14.sp, modifier = Modifier.padding(end = 10.dp, top = 8.dp))
                    src.take(5).forEachIndexed { i, s -> Pill("Fuente " + (i + 2) + (s.grp.takeIf { g -> g.isNotBlank() }?.let { g -> " · " + g.take(14) } ?: ""), false) { play(ctx, listOf(Triple(s.url, s.name, s.grp)), 0, false, m) } }
                }
            }
        }
        // Parecidos (misma categoría) abajo
        Box(Modifier.align(Alignment.BottomStart).padding(start = 48.dp, bottom = 8.dp).fillMaxWidth()) {
            FetchRow("Parecidos", onOpen) { NatDb.get(ctx).similar(m) }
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
    val info = useInfo(s)
    Box(Modifier.fillMaxSize()) {
        Backdrop(info)
        Row(Modifier.fillMaxSize().padding(40.dp)) {
            Column(Modifier.width(260.dp)) {
                val poster = info?.poster?.ifBlank { null } ?: s.logo
                if (poster.isNotBlank()) AsyncImage(ImageRequest.Builder(ctx).data(poster).size(330, 495).build(), s.name, Modifier.size(180.dp, 270.dp), contentScale = ContentScale.Crop)
                Text(info?.title?.ifBlank { null } ?: s.name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 12.dp))
                Facts(info?.let { i -> i.copy(overview = i.overview.take(260)) }, "")
                Spacer(Modifier.height(10.dp))
                Row { FavPill(s); Pill("Volver", false) { onClose() } }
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
                                Surface(onClick = { play(ctx, shown.map { Triple(it.url, s.name, "T${it.season} · E${it.ep} " + it.name) }, i, false, s) },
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
private fun open(ctx: android.content.Context, it: NatDb.Item, onSeries: (NatDb.Item) -> Unit, onMovie: (NatDb.Item) -> Unit) {
    if (it.kind == NatDb.SERIES) { onSeries(it); return }
    if (it.kind == NatDb.MOVIE) { onMovie(it); return }
    if (it.kind == NatDb.LIVE) {
        // En vivo: la cola es la categoría (arriba/abajo cambia de canal en el reproductor)
        Thread {
            val g = NatDb.get(ctx).byGroup(NatDb.LIVE, it.grp, 400)
            val idx = g.indexOfFirst { x -> x.id == it.id }.coerceAtLeast(0)
            android.os.Handler(android.os.Looper.getMainLooper()).post { play(ctx, g.map { x -> Triple(x.url, x.name, x.grp) }, idx, true, null) }
        }.start()
    }
}

/** Continuar viendo: abre justo donde quedaste (series: con los capítulos siguientes en la cola) */
private fun resume(ctx: android.content.Context, it: NatDb.Item) {
    Thread {
        val p = NatDb.get(ctx).progressOf(it.id) ?: return@Thread
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        if (it.kind == NatDb.SERIES) {
            val eps = try { NatLoader.episodes(ctx, it) } catch (_: Exception) { emptyList() }
            val q = eps.map { e -> Triple(e.url, it.name, "T${e.season} · E${e.ep} " + e.name) }
            val idx = q.indexOfFirst { x -> x.first == p.playUrl }
            main.post { if (idx >= 0) play(ctx, q, idx, false, it, p.pos) else play(ctx, listOf(Triple(p.playUrl, it.name, p.playTitle)), 0, false, it, p.pos) }
        } else main.post { play(ctx, listOf(Triple(p.playUrl, it.name, p.playTitle)), 0, false, it, p.pos) }
    }.start()
}

private fun play(ctx: android.content.Context, q: List<Triple<String, String, String>>, index: Int, live: Boolean, item: NatDb.Item?, startMs: Long = 0) {
    val arr = JSONArray()
    q.forEach { (url, title, sub) ->
        val o = JSONObject().put("title", title).put("subtitle", sub).put("id", "nat:" + url.hashCode())
        // Portal MAC: el reproductor pide el enlace al momento (vence en minutos)
        if (url.startsWith("stk:")) { val stk = try { JSONObject(url.substring(4)) } catch (_: Exception) { null }; o.put("url", "stalker:" + url.hashCode()).put("stk", stk).put("ua", co.mivibra.tv.Stalker.UA) }
        else if (url.contains('|')) {
            // enlace|User-Agent=…&Referer=… (lo que pide el proveedor)
            o.put("url", url.substringBefore('|'))
            url.substringAfter('|').split('&').forEach { kv -> val k = kv.substringBefore('=').lowercase(); val v = try { java.net.URLDecoder.decode(kv.substringAfter('=', ""), "UTF-8") } catch (_: Exception) { kv.substringAfter('=', "") }
                if (k == "user-agent") o.put("ua", v) else if (k == "referer" || k == "referrer") o.put("ref", v) }
        } else o.put("url", url)
        arr.put(o)
    }
    PlayerActivity.pendingRequest = JSONObject().put("queue", arr).put("index", index).put("live", live).put("startMs", startMs).toString()
    NatPlay.pending = NatPlay.Pending(item, q, live)
    val i = Intent(ctx, PlayerActivity::class.java)
    NatPlay.launch?.invoke(i) ?: ctx.startActivity(i)
}


// ---------------- Perfiles ----------------
object Profiles {
    data class P(val id: String, val name: String, val kids: Boolean, val pin: String, val avatar: String)
    fun all(ctx: android.content.Context): List<P> = try {
        val a = JSONArray(ctx.getSharedPreferences("nat", 0).getString("profiles", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { P(it.optString("id"), it.optString("name").ifBlank { "Perfil" }, it.optBoolean("kids"), it.optString("pin"), it.optString("avatar")) }
    } catch (_: Exception) { emptyList() }
    fun current(ctx: android.content.Context) = ctx.getSharedPreferences("nat", 0).getString("pid", "").orEmpty()
    fun setCurrent(ctx: android.content.Context, id: String) { ctx.getSharedPreferences("nat", 0).edit().putString("pid", id).apply() }
    /** Si eligió perfil hace poco (volviendo de Música, Juegos…), no se pregunta otra vez */
    fun recent(ctx: android.content.Context, all: List<P>): P? {
        val p = ctx.getSharedPreferences("nat", 0); if (System.currentTimeMillis() - p.getLong("pidAt", 0) > 6 * 3600_000L) return null
        return all.firstOrNull { it.id == p.getString("pid", "") }
    }
    fun markPicked(ctx: android.content.Context) { ctx.getSharedPreferences("nat", 0).edit().putLong("pidAt", System.currentTimeMillis()).apply() }
    fun adultPin(ctx: android.content.Context) = ctx.getSharedPreferences("nat", 0).getString("adultPin", "").orEmpty()
    /** Mismo cifrado que la app: SHA-256 de "mivibra:" + PIN */
    fun hash(pin: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(("mivibra:" + pin).toByteArray()).joinToString("") { "%02x".format(it) }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ProfilePicker(list: List<Profiles.P>, cur: String, onPick: (Profiles.P) -> Unit, onClose: () -> Unit) {
    var pinFor by remember { mutableStateOf<Profiles.P?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(60); try { first.requestFocus() } catch (_: Exception) {} }
    val start = list.indexOfFirst { it.id == cur }.coerceAtLeast(0)
    Box(Modifier.fillMaxSize().background(BG), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("¿Quién está viendo?", color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(30.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(22.dp), contentPadding = PaddingValues(horizontal = 40.dp)) {
                itemsIndexed(list) { i, p ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Surface(onClick = { if (p.pin.isNotBlank()) pinFor = p else onPick(p) },
                            modifier = Modifier.size(132.dp).then(if (i == start) Modifier.focusRequester(first) else Modifier),
                            shape = ClickableSurfaceDefaults.shape(androidx.compose.foundation.shape.CircleShape),
                            colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xFFF3EFEA), focusedContainerColor = Color(0xFFF3EFEA)),
                            border = ClickableSurfaceDefaults.border(focusedBorder = Border(androidx.compose.foundation.BorderStroke(4.dp, ACCENT))),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f)) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { AvatarImg(p.avatar, p.name, 132) }
                        }
                        Text(p.name + (if (p.pin.isNotBlank()) " 🔒" else ""), color = Color(0xFFD6D9DC), fontSize = 16.sp, modifier = Modifier.padding(top = 10.dp))
                    }
                }
            }
            Spacer(Modifier.height(30.dp))
            Pill("Volver a la app", false) { onClose() }
        }
        pinFor?.let { p -> PinDialog("PIN de " + p.name, p.pin, onOk = { pinFor = null; onPick(p) }, onCancel = { pinFor = null }) }
    }
}
private fun hueOf(s: String): Color { val h = (s.hashCode() and 0x7fffffff) % 360; return Color.hsv(h.toFloat(), 0.55f, 0.62f) }

@Composable
private fun PinDialog(title: String, hash: String, onOk: () -> Unit, onCancel: () -> Unit) {
    var v by remember { mutableStateOf("") }
    var bad by remember { mutableStateOf(false) }
    val fr = remember { FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(60); try { fr.requestFocus() } catch (_: Exception) {} }
    BackHandler { onCancel() }
    Box(Modifier.fillMaxSize().background(Color(0xE6000000)), contentAlignment = Alignment.Center) {
        Column(Modifier.background(Color(0xFF1A1C21), RoundedCornerShape(18.dp)).padding(30.dp).width(340.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(16.dp))
            BasicTextField(v, { n -> v = n.filter { it.isDigit() }.take(8); bad = false
                    if (v.length >= 4 && Profiles.hash(v) == hash) onOk() else if (v.length >= 8) bad = true },
                singleLine = true, cursorBrush = SolidColor(ACCENT), visualTransformation = PasswordVisualTransformation(),
                textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 30.sp, letterSpacing = 8.sp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { bad = !(v.length >= 4 && Profiles.hash(v) == hash); if (!bad) onOk() }),
                modifier = Modifier.focusRequester(fr).fillMaxWidth().background(Color(0xFF0D0E11), RoundedCornerShape(10.dp)).padding(14.dp))
            if (bad) Text("PIN incorrecto", color = Color(0xFFFF6B6B), fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(14.dp))
            Pill("Cancelar", false) { onCancel() }
        }
    }
}

// ---------------- En vivo: guía en cuadrícula (canal a la izquierda, programas por hora a la derecha) ----------------
private const val SPAN = 3 * 3600_000L   // 3 horas visibles

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun LiveScreen(onOpen: (NatDb.Item) -> Unit) {
    val ctx = LocalContext.current
    var groups by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var sel by remember { mutableStateOf("") }
    var items by remember { mutableStateOf<List<NatDb.Item>>(emptyList()) }
    var limit by remember(sel) { mutableIntStateOf(60) }
    LaunchedEffect(Unit) { groups = withContext(Dispatchers.IO) { NatDb.get(ctx).groups(NatDb.LIVE) }; if (sel.isEmpty()) sel = groups.firstOrNull()?.first.orEmpty() }
    LaunchedEffect(sel, limit) { if (sel.isNotEmpty()) items = withContext(Dispatchers.IO) { NatDb.get(ctx).byGroup(NatDb.LIVE, sel, limit) } }
    if (groups.isEmpty()) { Empty(); return }
    // Ventana: desde la media hora actual, 3 horas
    val from = remember { val n = System.currentTimeMillis(); n - n % (30 * 60_000L) }
    val tf = remember { SimpleDateFormat("h:mm a", java.util.Locale("es")) }
    Column(Modifier.fillMaxSize()) {
        // Categorías arriba (más espacio para la guía)
        LazyRow(contentPadding = PaddingValues(end = 30.dp, top = 6.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(groups, key = { it.first }) { (g, n) -> Pill("$g · $n", g == sel) { sel = g } }
        }
        // Horas
        Row(Modifier.padding(end = 30.dp, bottom = 6.dp)) {
            Spacer(Modifier.width(250.dp))
            BoxWithConstraints(Modifier.weight(1f)) {
                val w = maxWidth
                (0 until 6).forEach { k -> Text(tf.format(java.util.Date(from + k * 30 * 60_000L)), color = Color(0xFFA39C94), fontSize = 13.sp, modifier = Modifier.offset(x = w * (k / 6f))) }
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(end = 30.dp, bottom = 60.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(items, key = { _, it -> it.id }) { i, it ->
                if (i == items.size - 15 && items.size >= limit) LaunchedEffect(limit) { limit += 60 }
                EpgRow(it, i + 1, from, onOpen)
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun EpgRow(ch: NatDb.Item, num: Int, from: Long, onOpen: (NatDb.Item) -> Unit) {
    val ctx = LocalContext.current
    var pr by remember(ch.id) { mutableStateOf<List<NatDb.Prog2>>(emptyList()) }
    LaunchedEffect(ch.id) { pr = withContext(Dispatchers.IO) { val db = NatDb.get(ctx); db.window(db.tvgOf(ch.id), from, from + SPAN) } }
    var foc by remember { mutableStateOf(false) }
    val now = System.currentTimeMillis()
    Surface(onClick = { onOpen(ch) }, modifier = Modifier.fillMaxWidth().height(64.dp).onFocusChanged { foc = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0x0DFFFFFF), focusedContainerColor = Color(0x1FFFFFFF)),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(androidx.compose.foundation.BorderStroke(2.dp, ACCENT))),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f)) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            // Canal: número, logo y nombre
            Row(Modifier.width(250.dp).padding(start = 10.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(num.toString(), color = Color(0xFFA39C94), fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
                Box(Modifier.size(70.dp, 42.dp).background(Color(0xFF15161A), RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                    if (ch.logo.isNotBlank()) AsyncImage(ImageRequest.Builder(ctx).data(ch.logo).size(160, 96).build(), ch.name, Modifier.fillMaxSize().padding(5.dp), contentScale = ContentScale.Fit)
                    else Text(ch.name.take(3), color = Color(0xFF8A8F98), fontSize = 12.sp)
                }
                Text(ch.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp))
            }
            // Programas en el tiempo
            BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().padding(vertical = 6.dp, horizontal = 4.dp)) {
                val w = maxWidth
                if (pr.isEmpty()) Box(Modifier.fillMaxSize().background(Color(0x0AFFFFFF), RoundedCornerShape(8.dp)), contentAlignment = Alignment.CenterStart) {
                    Text("Sin guía para este canal", color = Color(0xFF6F6A64), fontSize = 13.sp, modifier = Modifier.padding(start = 12.dp)) }
                pr.forEach { p ->
                    val a = ((p.start - from).coerceAtLeast(0).toFloat() / SPAN).coerceIn(0f, 1f)
                    val b = ((p.stop - from).toFloat() / SPAN).coerceIn(0f, 1f)
                    if (b > a) {
                        val live = p.start <= now && p.stop > now
                        Box(Modifier.offset(x = w * a).width(w * (b - a) - 3.dp).fillMaxHeight()
                            .background(if (live) (if (foc) ACCENT.copy(alpha = .55f) else ACCENT.copy(alpha = .28f)) else Color(0x14FFFFFF), RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.CenterStart) {
                            Text(p.title, color = Color.White, fontSize = 13.sp, fontWeight = if (live) FontWeight.Bold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp))
                        }
                    }
                }
                // Línea de "ahora"
                val x = ((now - from).toFloat() / SPAN).coerceIn(0f, 1f)
                Box(Modifier.offset(x = w * x).width(2.dp).fillMaxHeight().background(Color.White))
            }
        }
    }
}

// ---------------- Mi lista ----------------
@Composable
private fun FavScreen(onOpen: (NatDb.Item) -> Unit) {
    val ctx = LocalContext.current
    var items by remember { mutableStateOf<List<NatDb.Item>>(emptyList()) }
    LaunchedEffect(Unit) { items = withContext(Dispatchers.IO) { NatDb.get(ctx).favs() } }
    if (items.isEmpty()) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Todavía no tienes nada en Mi lista. En la ficha de una película o serie toca «+ Mi lista».", color = Color(0xFFB8BCC4), fontSize = 18.sp) }; return }
    LazyVerticalGrid(GridCells.Adaptive(126.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 10.dp, end = 30.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(items, key = { _, it -> it.id }) { _, it -> Poster(it, onOpen) }
    }
}


// ---------------- Explorar: plataformas, anime, doramas, novelas, infantil, documentales ----------------
private val EXPLORE = listOf("plat" to "Plataformas", "tag:${Cls.ANIME}" to "Anime", "tag:${Cls.DORAMA}" to "Doramas", "tag:${Cls.NOVELA}" to "Novelas", "tag:${Cls.KIDS}" to "Infantil", "tag:${Cls.DOCU}" to "Documentales")
private fun exploreName(k: String): String = EXPLORE.firstOrNull { it.first == k }?.second ?: Cls.PLATS.firstOrNull { "plat:" + it.first == k }?.first?.let { PLAT_NAME[it] ?: it } ?: ""
private val PLAT_NAME = mapOf("netflix" to "Netflix", "disney" to "Disney+", "max" to "Max", "prime" to "Prime Video", "apple" to "Apple TV+", "paramount" to "Paramount+",
    "star" to "Star+", "crunchyroll" to "Crunchyroll", "vix" to "ViX", "hulu" to "Hulu", "peacock" to "Peacock", "pluto" to "Pluto TV", "discovery" to "Discovery+",
    "mubi" to "MUBI", "starz" to "Starz", "showtime" to "Showtime", "amc" to "AMC+", "viki" to "Viki")
private val PLAT_FILE = mapOf("netflix" to "netflix.svg", "disney" to "disney.svg", "max" to "max.svg", "prime" to "prime.svg", "apple" to "apple.svg", "paramount" to "paramount.svg",
    "star" to "star.png", "crunchyroll" to "crunchyroll.svg", "vix" to "vix.png", "hulu" to "hulu.svg", "peacock" to "peacock.svg", "pluto" to "pluto.png", "discovery" to "discovery.png",
    "mubi" to "mubi.svg", "starz" to "starz.svg", "showtime" to "showtime.svg", "amc" to "amc.png", "viki" to "viki.png")

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun ExploreChips(onExplore: (String) -> Unit) {
    LazyRow(contentPadding = PaddingValues(start = 2.dp, end = 30.dp, top = 14.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(EXPLORE) { (k, t) ->
            var foc by remember { mutableStateOf(false) }
            Surface(onClick = { onExplore(k) }, modifier = Modifier.onFocusChanged { foc = it.isFocused },
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
                colors = ClickableSurfaceDefaults.colors(containerColor = Color(0x14FFFFFF), focusedContainerColor = Color.White),
                border = ClickableSurfaceDefaults.border(border = Border(androidx.compose.foundation.BorderStroke(1.dp, Color(0x21FFFFFF)))),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f)) {
                Text(t, color = if (foc) Color.Black else Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp))
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun CollectionScreen(k: String, onOpen: (NatDb.Item) -> Unit, onKey: (String) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val title = exploreName(k)
    Column(Modifier.fillMaxSize().padding(start = 40.dp, top = 22.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Pill("‹ Volver", false) { onBack() }
            Text(title, color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(start = 10.dp))
        }
        when {
            k == "plat" -> {
                // Plataformas detectadas en tus listas, con su logo
                var plats by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
                LaunchedEffect(Unit) { plats = withContext(Dispatchers.IO) { NatDb.get(ctx).platforms() } }
                val loader = remember { coil.ImageLoader.Builder(ctx).components { add(coil.decode.SvgDecoder.Factory()) }.build() }
                if (plats.isEmpty()) Text("Tus listas no traen categorías de plataformas (Netflix, Disney+, Max…).", color = Color(0xFFB8BCC4), fontSize = 17.sp, modifier = Modifier.padding(top = 30.dp))
                LazyVerticalGrid(GridCells.Adaptive(220.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 16.dp, end = 40.dp, bottom = 60.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    itemsIndexed(plats, key = { _, p -> p.first }) { _, (p, n) ->
                        Surface(onClick = { onKey("plat:$p") }, modifier = Modifier.height(124.dp),
                            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(18.dp)),
                            colors = ClickableSurfaceDefaults.colors(containerColor = Color(0x12FFFFFF), focusedContainerColor = Color(0x2EFFFFFF)),
                            border = ClickableSurfaceDefaults.border(border = Border(androidx.compose.foundation.BorderStroke(1.dp, Color(0x21FFFFFF))), focusedBorder = Border(androidx.compose.foundation.BorderStroke(3.dp, ACCENT))),
                            scale = ClickableSurfaceDefaults.scale(focusedScale = 1.05f)) {
                            Column(Modifier.fillMaxSize().padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                                PLAT_FILE[p]?.let { f -> AsyncImage(model = ImageRequest.Builder(ctx).data("file:///android_asset/www/img/brands/$f").build(), contentDescription = PLAT_NAME[p], imageLoader = loader, modifier = Modifier.height(54.dp).fillMaxWidth(), contentScale = ContentScale.Fit) }
                                Text((PLAT_NAME[p] ?: p) + " · " + n, color = Color(0xFFD6D9DC), fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                            }
                        }
                    }
                }
            }
            k.startsWith("plat:") -> {
                val p = k.removePrefix("plat:")
                LazyColumn(contentPadding = PaddingValues(bottom = 60.dp)) {
                    item { FetchRow("Películas", onOpen) { NatDb.get(ctx).byPlat(p, NatDb.MOVIE, 40) } }
                    item { FetchRow("Series", onOpen) { NatDb.get(ctx).byPlat(p, NatDb.SERIES, 40) } }
                }
            }
            else -> {
                val tag = k.removePrefix("tag:").toIntOrNull() ?: 0
                var groups by remember(k) { mutableStateOf<List<Pair<String, Int>>?>(null) }
                LaunchedEffect(k) { groups = withContext(Dispatchers.IO) { NatDb.get(ctx).tagGroups(tag) } }
                val g = groups
                if (g != null && g.isEmpty()) Text("Tus listas no traen contenido de esta sección.", color = Color(0xFFB8BCC4), fontSize = 17.sp, modifier = Modifier.padding(top = 30.dp))
                LazyColumn(contentPadding = PaddingValues(bottom = 60.dp)) {
                    item(key = "all") { FetchRow("Todo", onOpen) { NatDb.get(ctx).byTag(tag, 40) } }
                    items(g.orEmpty(), key = { it.first }) { (name, _) -> FetchRow(name, onOpen) { NatDb.get(ctx).byTagGroup(tag, name, 40) } }
                }
            }
        }
    }
}

/** Fila con título que se llena desde la base solo cuando aparece en pantalla */
@Composable
private fun FetchRow(title: String, onOpen: (NatDb.Item) -> Unit, load: () -> List<NatDb.Item>) {
    var items by remember(title) { mutableStateOf<List<NatDb.Item>>(emptyList()) }
    LaunchedEffect(title) { items = withContext(Dispatchers.IO) { load() } }
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 14.dp)) {
        Text(title, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 2.dp, bottom = 8.dp))
        LazyRow(contentPadding = PaddingValues(start = 2.dp, end = 30.dp, top = 6.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items, key = { it.id }) { Poster(it, onOpen) }
        }
    }
}


// ---------------- Más: el resto de la app (se abre la sección y al volver al Inicio regresa aquí) ----------------
private val MORE = listOf(
    Triple("nav|music", "Música", "Canciones, álbumes y tus listas"), Triple("nav|mangas", "Mangas", "Mangas, manhwas y cómics"),
    Triple("navAudiobooks|", "Audiolibros", "Para escuchar"), Triple("nav|podcast", "Podcast", "Programas y episodios"), Triple("nav|radio", "Radio", "Emisoras en vivo"),
    Triple("nav|games", "Juegos", "MiVibra Games Store y consolas"), Triple("nav|cursos", "Cursos", "Aprende algo nuevo"),
    Triple("openStreams|twitch", "Twitch", "Transmisiones en vivo"), Triple("openStreams|kick", "Kick", "Transmisiones en vivo"),
    Triple("nav|telegram", "Telegram", "Tus canales"), Triple("nav|party", "Fiesta", "Ver juntos"), Triple("nav|browser", "Navegador", "Páginas web"),
    Triple("nav|settings", "Ajustes", "Listas, cuenta y preferencias"))

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MoreScreen(pid: String, onFull: () -> Unit) {
    val ctx = LocalContext.current
    LazyVerticalGrid(GridCells.Adaptive(230.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 10.dp, end = 30.dp, bottom = 60.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(MORE, key = { _, it -> it.first }) { _, (k, t, sub) ->
            var foc by remember { mutableStateOf(false) }
            Surface(onClick = {
                    val act = k.substringBefore('|'); val arg = k.substringAfter('|')
                    NatActivity.webLite = true
                    val u = android.net.Uri.parse("mivibra://go?act=" + android.net.Uri.encode(act) + "&arg=" + android.net.Uri.encode(arg) + "&pid=" + android.net.Uri.encode(pid))
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, u, ctx, co.mivibra.tv.MainActivity::class.java))
                }, modifier = Modifier.height(96.dp).onFocusChanged { foc = it.isFocused },
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(18.dp)),
                colors = ClickableSurfaceDefaults.colors(containerColor = Color(0x12FFFFFF), focusedContainerColor = Color.White),
                border = ClickableSurfaceDefaults.border(border = Border(androidx.compose.foundation.BorderStroke(1.dp, Color(0x21FFFFFF)))),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalArrangement = Arrangement.Center) {
                    Text(t, color = if (foc) Color.Black else Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black)
                    Text(sub, color = if (foc) Color(0xFF444444) else Color(0xFFA39C94), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        item(key = "full") {
            Surface(onClick = { NatActivity.webLite = false; onFull() }, modifier = Modifier.height(96.dp),
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(18.dp)),
                colors = ClickableSurfaceDefaults.colors(containerColor = ACCENT.copy(alpha = .22f), focusedContainerColor = ACCENT),
                scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f)) {
                Column(Modifier.fillMaxSize().padding(horizontal = 18.dp), verticalArrangement = Arrangement.Center) {
                    Text("App completa", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black)
                    Text("Abrir la versión normal", color = Color(0xFFE6E1DC), fontSize = 13.sp)
                }
            }
        }
    }
}
