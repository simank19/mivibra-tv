package co.mivibra.tv.nat

import android.content.Context
import android.util.Base64
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Colores del tema elegido en la app (naranja MiVibra por defecto) */
object NatTheme {
    var accent = Color(0xFFFF6900)
    var base = Color(0xFF0D0C0B)
    val text = Color(0xFFF3EFEA)
    val muted = Color(0xFFA39C94)
    val glass = Color(0x12FFFFFF)
    val glassStrong = Color(0x1FFFFFFF)
    val line = Color(0x21FFFFFF)
    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences("nat", 0)
        parse(p.getString("accent", ""))?.let { accent = it }
        parse(p.getString("base", ""))?.let { base = it }
    }
    private fun parse(s: String?): Color? = try { if (s.isNullOrBlank()) null else Color(android.graphics.Color.parseColor(s.trim())) } catch (_: Exception) { null }
}

/** Íconos de la app (mismos trazos que la versión web) */
object Ic {
    private fun v(d: String, fill: Boolean = false, vp: Float = 24f): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = vp, viewportHeight = vp).apply {
        addPath(PathParser().parsePathString(d).toNodes(), fill = if (fill) SolidColor(Color.White) else null, stroke = if (fill) null else SolidColor(Color.White),
            strokeLineWidth = if (vp > 24f) 2.6f else 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }.build()
    val home = v("M3 11l9-7 9 7v9a1 1 0 0 1-1 1h-5v-6h-6v6H4a1 1 0 0 1-1-1z")
    val live = v("M5 7h14a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V9a2 2 0 0 1 2-2z M8 3l4 4 4-4")
    val movie = v("M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z M7 4v16M17 4v16M3 9h4M3 15h4M17 9h4M17 15h4")
    val series = v("M12 3l9 5-9 5-9-5z M3 13l9 5 9-5")
    val search = v("M18 11a7 7 0 1 1-14 0a7 7 0 1 1 14 0z M20 20l-4-4")
    val heart = v("M12 20s-7-4.4-9.3-9A5 5 0 0 1 12 5.4 5 5 0 0 1 21.3 11C19 15.6 12 20 12 20z")
    val globe = v("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0z M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18")
    val plus = v("M12 5v14M5 12h14")
    val info = v("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0z M12 11v6 M12 7.6v.2")
    val play = v("M7 4l13 8-13 8z", fill = true)
    val refresh = v("M20 11a8 8 0 1 0-2.3 5.7 M20 4v7h-7")
    val lock = v("M7 11V8a5 5 0 0 1 10 0v3 M6 11h12v9H6z")
    val logo = v("M24 3L42.19 13.5V34.5L24 45L5.81 34.5V13.5Z M24 17.8V10.8 M29.37 20.9L35.43 17.4 M29.37 27.1L35.43 30.6 M24 30.2V37.2 M18.63 27.1L12.57 30.6 M18.63 20.9L12.57 17.4", vp = 48f)
}

@Composable
fun Icon2(v: ImageVector, tint: Color, size: Int = 24) {
    Image(rememberVectorPainter(v), null, Modifier.size(size.dp), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(tint))
}

/** Avatar del perfil: imagen de la app (assets), de internet o creada en el estudio de avatares (data:) */
fun avatarModel(a: String): Any? = when {
    a.isBlank() -> null
    a.startsWith("data:") -> try { Base64.decode(a.substringAfter(","), Base64.DEFAULT) } catch (_: Exception) { null }
    a.startsWith("http") -> a
    else -> "file:///android_asset/www/" + a.trimStart('/')
}

// ---------------- Barra lateral (igual que la app: ícono por sección) ----------------
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SideBar(tab: Int, onTab: (Int) -> Unit, onMore: () -> Unit, first: androidx.compose.ui.focus.FocusRequester) {
    val items = listOf(Ic.home, Ic.live, Ic.movie, Ic.series, Ic.search, Ic.heart)
    Column(Modifier.padding(start = 16.dp, top = 16.dp, bottom = 16.dp).width(68.dp).fillMaxHeight()
        .clip(RoundedCornerShape(34.dp)).background(NatTheme.glass).border(1.dp, NatTheme.line, RoundedCornerShape(34.dp)),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(16.dp))
        Icon2(Ic.logo, NatTheme.accent, 34)
        Spacer(Modifier.height(18.dp))
        items.forEachIndexed { i, ic -> SideBtn(ic, tab == i, if (i == 0) Modifier.focusRequester(first) else Modifier) { onTab(i) } }
        Spacer(Modifier.weight(1f))
        SideBtn(Ic.globe, false) { onMore() }
        Spacer(Modifier.height(14.dp))
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun SideBtn(ic: ImageVector, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var foc by remember { mutableStateOf(false) }
    Surface(onClick = onClick, modifier = modifier.padding(vertical = 5.dp).size(46.dp).onFocusChanged { foc = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(containerColor = if (on) NatTheme.accent.copy(alpha = .22f) else Color.Transparent, focusedContainerColor = NatTheme.accent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon2(ic, if (foc) Color.Black else if (on) NatTheme.accent else NatTheme.text, 22) }
    }
}

// ---------------- Botones del estilo de la app ----------------
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun WhiteBtn(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var foc by remember { mutableStateOf(false) }
    Surface(onClick = onClick, modifier = modifier.height(46.dp).onFocusChanged { foc = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color.White, focusedContainerColor = Color.White),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, NatTheme.accent))),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f)) {
        Row(Modifier.padding(horizontal = 24.dp).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            Icon2(Ic.play, Color(0xFF111111), 18); Spacer(Modifier.width(8.dp))
            Text(text, color = Color(0xFF111111), fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun RoundIc(ic: ImageVector, on: Boolean = false, onClick: () -> Unit) {
    var foc by remember { mutableStateOf(false) }
    Surface(onClick = onClick, modifier = Modifier.padding(start = 8.dp).size(44.dp).onFocusChanged { foc = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(containerColor = NatTheme.glassStrong, focusedContainerColor = NatTheme.accent),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.08f)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Icon2(ic, if (foc) Color.Black else if (on) NatTheme.accent else Color.White, 20) }
    }
}

// ---------------- Destacado del Inicio (como la app: fondo, logo, puntuación, sinopsis, Reproducir, + e i) ----------------
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun Hero(picks: List<NatDb.Item>, onOpen: (NatDb.Item) -> Unit, onPlay: (NatDb.Item) -> Unit) {
    if (picks.isEmpty()) return
    val ctx = LocalContext.current
    var i by remember { mutableIntStateOf(0) }
    var hold by remember { mutableStateOf(false) }
    LaunchedEffect(picks, hold) { while (!hold) { delay(9000); i = (i + 1) % picks.size } }
    val it = picks[i % picks.size]
    var info by remember(it.id) { mutableStateOf<NatTmdb.Info?>(null) }
    LaunchedEffect(it.id) { info = withContext(Dispatchers.IO) { NatTmdb.info(ctx, it) } }
    val inf = info
    Box(Modifier.padding(end = 30.dp, top = 6.dp).fillMaxWidth().height(330.dp).clip(RoundedCornerShape(26.dp))
        .background(Color(0xFF121317)).border(1.dp, NatTheme.line, RoundedCornerShape(26.dp)).onFocusChanged { f -> hold = f.hasFocus }) {
        if (inf != null && inf.backdrop.isNotBlank()) AsyncImage(ImageRequest.Builder(ctx).data(inf.backdrop).size(1280, 720).build(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = .6f)
        else Box(Modifier.fillMaxSize().background(Brush.radialGradient(listOf(NatTheme.accent.copy(alpha = .35f), Color.Transparent), radius = 900f)))
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xF20E0F12), Color(0xB30E0F12), Color(0x400E0F12)))))
        Row(Modifier.fillMaxSize().padding(start = 30.dp, end = 26.dp, top = 26.dp, bottom = 36.dp)) {
            Column(Modifier.weight(1f).widthIn(max = 640.dp)) {
                Text(inf?.title?.ifBlank { null } ?: it.name, color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if ((inf?.rating ?: 0.0) > 0) Text("★ " + String.format("%.1f", inf!!.rating), color = Color(0xFFFFB020), fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(end = 12.dp))
                    inf?.year?.takeIf { y -> y.isNotBlank() }?.let { y -> Text(y, color = Color(0xCCFFFFFF), fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp)) }
                    Text(if (it.kind == NatDb.SERIES) "Serie" else "Película", color = Color.White, fontSize = 12.sp, modifier = Modifier.border(1.dp, Color(0x80FFFFFF), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 1.dp))
                    inf?.genres?.takeIf { g -> g.isNotBlank() }?.let { g -> Text(g, color = Color(0xCCFFFFFF), fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 12.dp)) }
                }
                if (!inf?.overview.isNullOrBlank()) Text(inf!!.overview, color = Color(0xCCFFFFFF), fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp))
                Spacer(Modifier.weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    WhiteBtn(if (it.kind == NatDb.SERIES) "Ver episodios" else "Reproducir") { if (it.kind == NatDb.SERIES) onOpen(it) else onPlay(it) }
                    Spacer(Modifier.width(4.dp))
                    RoundIc(Ic.plus) { NatDb.get(ctx).toggleFav(it); NatPlay.tick.intValue++ }
                    RoundIc(Ic.info) { onOpen(it) }
                }
            }
            val poster = inf?.poster?.ifBlank { null } ?: it.logo
            if (poster.isNotBlank()) AsyncImage(ImageRequest.Builder(ctx).data(poster).size(342, 513).build(), it.name,
                Modifier.padding(start = 20.dp).width(172.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(14.dp)).border(1.dp, Color(0x1FFFFFFF), RoundedCornerShape(14.dp)), contentScale = ContentScale.Crop)
        }
        // Puntos (cuál destacado se ve)
        Row(Modifier.align(Alignment.BottomStart).padding(start = 30.dp, bottom = 14.dp)) {
            picks.indices.forEach { k -> Box(Modifier.padding(end = 6.dp).height(7.dp).width(if (k == i % picks.size) 22.dp else 7.dp).clip(RoundedCornerShape(99.dp)).background(if (k == i % picks.size) Color.White else Color(0x59FFFFFF))) }
        }
    }
}

// ---------------- Perfil arriba a la derecha (foto + nombre) ----------------
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun ProfileChip(name: String, avatar: String, onClick: (() -> Unit)?) {
    var foc by remember { mutableStateOf(false) }
    Surface(onClick = { onClick?.invoke() }, modifier = Modifier.height(44.dp).onFocusChanged { foc = it.isFocused },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(50)),
        colors = ClickableSurfaceDefaults.colors(containerColor = Color(0xD10D0C0B), focusedContainerColor = Color.White),
        border = ClickableSurfaceDefaults.border(border = Border(BorderStroke(1.dp, NatTheme.line))),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f)) {
        Row(Modifier.padding(start = 4.dp, end = 14.dp).fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            AvatarImg(avatar, name, 36)
            Text(name, color = if (foc) Color.Black else Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
fun AvatarImg(avatar: String, name: String, size: Int) {
    val ctx = LocalContext.current
    val m = remember(avatar) { avatarModel(avatar) }
    Box(Modifier.size(size.dp).clip(CircleShape).background(Color(0xFFF3EFEA)), contentAlignment = Alignment.Center) {
        if (m != null) AsyncImage(ImageRequest.Builder(ctx).data(m).size(size * 3).build(), name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text(name.take(1).uppercase(), color = Color(0xFF111111), fontWeight = FontWeight.Black, fontSize = (size / 2).sp)
    }
}
