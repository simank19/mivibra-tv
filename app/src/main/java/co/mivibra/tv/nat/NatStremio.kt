package co.mivibra.tv.nat

import android.content.Context
import android.net.Uri
import co.mivibra.tv.Net
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Addons de Stremio en la versión de TV: sus catálogos se vuelven películas y series, y al reproducir se piden los enlaces directos.
 *  Solo enlaces http (los de torrent no se usan). */
object NatStremio {
    fun base(url: String) = url.trim().replace(Regex("^stremio://", RegexOption.IGNORE_CASE), "https://").replace(Regex("/manifest\\.json.*$"), "").trimEnd('/')
    private fun json(url: String, timeout: Int = 20000): JSONObject {
        val c = Net.open(url, emptyMap(), timeout)
        try { if (c.responseCode >= 400) throw Exception("el addon respondió " + c.responseCode); return JSONObject(Net.body(c).bufferedReader().readText()) } finally { c.disconnect() }
    }
    fun manifest(url: String) = json(base(url) + "/manifest.json")

    /** Catálogos → filas (hasta ~500 títulos por catálogo, 8000 en total) */
    fun load(db: NatDb, list: String, url: String, progress: (String) -> Unit, lname: String) {
        val b = base(url); val man = manifest(url)
        // Addon +18: lo dice el addon, su nombre, o la mayoría de sus catálogos son +18
        val catNames = man.optJSONArray("catalogs")?.let { a -> (0 until a.length()).map { a.optJSONObject(it)?.let { c -> c.optString("name") + " " + c.optString("id") }.orEmpty() } }.orEmpty()
        val adultAddon = isAdult(man, lname) || (catNames.isNotEmpty() && catNames.count { Rules.adult(it) } * 2 >= catNames.size)
        val cats = man.optJSONArray("catalogs") ?: JSONArray()
        val tmp = "$list~st"; db.keepTmp(list, tmp); val mark = db.epMark()
        val w = db.writer(); var ord = 0; var total = 0
        try {
            for (ci in 0 until cats.length()) {
                val c = cats.optJSONObject(ci) ?: continue
                val type = c.optString("type"); if (Regex("(?i)^(tv|channel|channels|events?|radio)$").matches(type)) continue
                // Requisitos del catálogo: búsqueda (no se puede listar) o género (se piden sus primeros géneros por separado)
                val ex = c.optJSONArray("extra"); val req = HashSet<String>(); var genres: List<String> = emptyList()
                if (ex != null) for (i in 0 until ex.length()) { val e = ex.optJSONObject(i) ?: continue
                    if (e.optBoolean("isRequired")) req.add(e.optString("name"))
                    if (e.optString("name") == "genre") genres = e.optJSONArray("options")?.let { o -> (0 until o.length()).map { o.optString(it) } }.orEmpty() }
                c.optJSONArray("extraRequired")?.let { r -> for (i in 0 until r.length()) req.add(r.optString(i)) }
                if (c.optJSONArray("genres") != null && genres.isEmpty()) genres = c.optJSONArray("genres")!!.let { o -> (0 until o.length()).map { o.optString(it) } }
                req.remove("skip")
                if (req.any { it != "genre" }) continue
                val kind = if (type == "series" || type == "anime" || type == "tv") NatDb.SERIES else NatDb.MOVIE
                val cname = c.optString("name").ifBlank { c.optString("id") }
                val passes: List<String?> = if ("genre" in req) genres.take(12) else listOf(null)
                for (g in passes) {
                val grp = (if (adultAddon && !Rules.adult(cname)) "+18 · " else "") + (if (g != null) "$cname · $g" else cname)
                progress("$lname: leyendo $grp…")
                var skip = 0; var got = 0; var lastFirst = ""
                while (got < (if (g != null) 200 else 500) && total < 8000) {
                    val extras = listOfNotNull(g?.let { "genre=" + Uri.encode(it) }, if (skip > 0) "skip=$skip" else null).joinToString("&")
                    val u = b + "/catalog/" + Uri.encode(type) + "/" + Uri.encode(c.optString("id")) + (if (extras.isNotEmpty()) "/$extras" else "") + ".json"
                    val metas = try { json(u).optJSONArray("metas") } catch (_: Exception) { null } ?: break
                    if (metas.length() == 0) break
                    val first = metas.optJSONObject(0)?.optString("id").orEmpty(); if (first == lastFirst) break; lastFirst = first
                    for (i in 0 until metas.length()) {
                        val m = metas.optJSONObject(i) ?: continue
                        val id = m.optString("id"); val name = m.optString("name"); if (id.isBlank() || name.isBlank()) continue
                        val year = Regex("(19|20)\\d{2}").find(m.optString("releaseInfo").ifBlank { m.optString("year") })?.value.orEmpty()
                        val title = if (year.isNotBlank() && !name.contains(year)) "$name ($year)" else name
                        val mt = m.optString("type").ifBlank { type }
                        val extra = JSONObject().put("st", "$mt:$id").put("b", b).toString()
                        // Título o géneros +18 dentro de un catálogo normal: va a la sección +18, no a las filas de todos
                        val adultMeta = !Rules.adult(grp) && (Rules.adultName(name) || Rules.adult(strs(m.optJSONArray("genres")).joinToString(" ")))
                        w.item("$list:st:$mt:$id", kind, title, if (adultMeta) "+18 · $grp" else grp, m.optString("poster").ifBlank { m.optString("background") }, "stremio:$mt:$id", tmp, ord++, extra)
                        got++; total++
                    }
                    skip += metas.length()
                    if (metas.length() < 20) break
                }
                }
            }
            if (total == 0) throw Exception("el addon no trae catálogos para listar (solo da enlaces al reproducir)")
            w.done()
            db.replaceList(list, tmp, mark)
        } catch (e: Exception) { w.fail(); db.keepTmp(list, tmp); throw e }
    }

    /** Addon para adultos: lo marca el propio addon (behaviorHints.adult) o su nombre/descripción */
    fun isAdult(man: JSONObject?, lname: String = ""): Boolean {
        if (man?.optJSONObject("behaviorHints")?.optBoolean("adult") == true || man?.optBoolean("adult") == true) return true
        return Rules.adult(listOf(lname, man?.optString("name").orEmpty(), man?.optString("id").orEmpty(), man?.optString("description").orEmpty().take(200)).joinToString(" "))
    }
    /** Buscar en todos tus addons (sus catálogos con búsqueda): encuentra lo que no está en las primeras páginas */
    private val manCache = HashMap<String, JSONObject>()
    fun search(ctx: Context, q: String, kindOnly: Int = -1): List<NatDb.Item> {
        val ls = try { JSONArray(ctx.getSharedPreferences("nat", 0).getString("lists", "[]")) } catch (_: Exception) { JSONArray() }
        val adds = (0 until ls.length()).mapNotNull { ls.optJSONObject(it) }.filter { it.optString("type") == "stremio" && it.optString("url").isNotBlank() }
        if (adds.isEmpty() || q.isBlank()) return emptyList()
        val pool = Executors.newFixedThreadPool(6)
        try {
            val jobs = ArrayList<java.util.concurrent.Future<List<NatDb.Item>>>()
            for (l in adds) {
                val b = base(l.optString("url")); val lid = l.optString("id").ifBlank { b }
                val man = synchronized(manCache) { manCache[b] } ?: try { manifest(b).also { m -> synchronized(manCache) { manCache[b] = m } } } catch (_: Exception) { continue }
                // El buscador nunca muestra +18 (eso solo se ve en la sección +18, con su PIN)
                if (isAdult(man, l.optString("name")) || Rules.adult(l.optString("name") + " " + l.optString("url"))) continue
                val cats = man.optJSONArray("catalogs") ?: continue
                for (ci in 0 until cats.length()) {
                    val c = cats.optJSONObject(ci) ?: continue; val type = c.optString("type")
                    if (Rules.adult(c.optString("name") + " " + c.optString("id") + " " + type)) continue
                    val ex = c.optJSONArray("extra"); var canSearch = false
                    if (ex != null) for (i in 0 until ex.length()) if (ex.optJSONObject(i)?.optString("name") == "search") canSearch = true
                    c.optJSONArray("extraSupported")?.let { a -> for (i in 0 until a.length()) if (a.optString(i) == "search") canSearch = true }
                    if (!canSearch || Regex("(?i)^(tv|channel|channels|events?|radio)$").matches(type)) continue
                    val kind = if (type == "series" || type == "anime" || type == "tv") NatDb.SERIES else NatDb.MOVIE
                    if (kindOnly >= 0 && kind != kindOnly) continue
                    jobs.add(pool.submit(Callable {
                        val metas = try { json(b + "/catalog/" + Uri.encode(type) + "/" + Uri.encode(c.optString("id")) + "/search=" + Uri.encode(q) + ".json", 12000).optJSONArray("metas") } catch (_: Exception) { null } ?: JSONArray()
                        (0 until minOf(40, metas.length())).mapNotNull { metas.optJSONObject(it) }.mapNotNull { m ->
                            val id = m.optString("id"); val name = m.optString("name"); if (id.isBlank() || name.isBlank()) return@mapNotNull null
                            if (Rules.adult(name) || Rules.adultCode(name) || Rules.adult(strs(m.optJSONArray("genres")).joinToString(" "))) return@mapNotNull null
                            val year = Regex("(19|20)\\d{2}").find(m.optString("releaseInfo").ifBlank { m.optString("year") })?.value.orEmpty()
                            val mt = m.optString("type").ifBlank { type }
                            NatDb.Item("$lid:st:$mt:$id", kind, if (year.isNotBlank() && !name.contains(year)) "$name ($year)" else name, c.optString("name"),
                                m.optString("poster").ifBlank { m.optString("background") }, if (kind == NatDb.SERIES) "" else "stremio:$mt:$id", lid, JSONObject().put("st", "$mt:$id").put("b", b).toString())
                        }
                    }))
                }
            }
            return jobs.flatMap { j -> try { j.get(15, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() } }.distinctBy { NatTmdb.clean(it.name).first.lowercase() + it.kind }
        } finally { pool.shutdownNow() }
    }

    /** Capítulos de una serie del addon (meta → videos) */
    fun episodes(extra: JSONObject): List<NatDb.Ep> {
        val (type, id) = extra.optString("st").split(":", limit = 2).let { (it.getOrNull(0) ?: "series") to (it.getOrNull(1) ?: "") }
        val m = json(extra.optString("b") + "/meta/" + Uri.encode(type) + "/" + Uri.encode(id) + ".json").optJSONObject("meta") ?: return emptyList()
        val v = m.optJSONArray("videos") ?: return emptyList()
        return (0 until v.length()).mapNotNull { v.optJSONObject(it) }.map {
            NatDb.Ep(it.optInt("season", 1), it.optInt("episode", it.optInt("number", 1)), it.optString("name").ifBlank { it.optString("title") }, "stremio:$type:" + it.optString("id"), it.optString("thumbnail"))
        }.filter { it.season > 0 }.sortedWith(compareBy({ it.season }, { it.ep }))
    }

    /** Capítulos cuando el addon del título no los da: se piden a tus otros addons y, si no, se arman con TMDB
     *  (cada capítulo luego busca sus enlaces en todos tus addons al reproducir). */
    fun episodesAny(ctx: Context, ex: JSONObject, item: NatDb.Item): List<NatDb.Ep> {
        val (type, id) = ex.optString("st").split(":", limit = 2).let { (it.getOrNull(0) ?: "series") to (it.getOrNull(1) ?: "") }
        val info = try { NatTmdb.info(ctx, item) } catch (_: Exception) { null }
        val tt = when { id.startsWith("tt") -> id.substringBefore(':'); info != null -> try { NatTmdb.imdb(ctx, info) } catch (_: Exception) { "" }; else -> "" }
        val ids = listOf(id, tt).filter { it.isNotBlank() }.distinct()
        // 1) Otro addon con capítulos (meta) para este título
        val ls = try { JSONArray(ctx.getSharedPreferences("nat", 0).getString("lists", "[]")) } catch (_: Exception) { JSONArray() }
        val bases = (0 until ls.length()).mapNotNull { ls.optJSONObject(it) }.filter { it.optString("type") == "stremio" && it.optString("url").isNotBlank() }.map { base(it.optString("url")) }.distinct().filter { it != ex.optString("b") }
        for (b in bases) {
            val man = synchronized(manCache) { manCache[b] } ?: try { manifest(b).also { m -> synchronized(manCache) { manCache[b] = m } } } catch (_: Exception) { continue }
            val rs = man.optJSONArray("resources") ?: continue
            var types = strs(man.optJSONArray("types")); var pre = strs(man.optJSONArray("idPrefixes")); var has = false
            for (i in 0 until rs.length()) { val r = rs.opt(i)
                if (r is String && r == "meta") has = true
                if (r is JSONObject && r.optString("name") == "meta") { has = true; strs(r.optJSONArray("types")).takeIf { it.isNotEmpty() }?.let { types = it }; if (r.has("idPrefixes")) pre = strs(r.optJSONArray("idPrefixes")) } }
            if (!has) continue
            val ty = if (types.isEmpty() || type in types) type else if ("series" in types) "series" else continue
            for (i in ids.filter { i -> pre.isEmpty() || pre.any { i.startsWith(it) } }) {
                val e = try { episodes(JSONObject().put("st", "$ty:$i").put("b", b)) } catch (_: Exception) { emptyList() }
                if (e.isNotEmpty()) return e
            }
        }
        // 2) Con TMDB: temporadas y capítulos (los enlaces se buscan en todos tus addons)
        if (info != null && info.tv) {
            val sid = if (tt.isNotBlank()) tt else "tmdb:" + info.id
            val out = ArrayList<NatDb.Ep>()
            for (n in NatTmdb.seasons(ctx, info)) {
                val eps = NatTmdb.season(ctx, info, n)
                eps.keys.sorted().forEach { e -> val ei = eps[e]; out.add(NatDb.Ep(n, e, ei?.name.orEmpty(), "stremio:series:$sid:$n:$e", ei?.still.orEmpty())) }
            }
            return out
        }
        return emptyList()
    }

    data class Src(val url: String, val title: String, val addon: String)
    /** Enlaces encontrados + qué respondió cada addon (para explicar dónde hay y dónde no) */
    class Found(val srcs: List<Src>, val diag: List<Pair<String, String>>)

    private fun strs(a: JSONArray?) = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }
    /** Qué tipos y prefijos de id acepta el addon para "stream" (null = no da enlaces) */
    private fun streamRes(man: JSONObject): Pair<List<String>, List<String>>? {
        val rs = man.optJSONArray("resources") ?: return strs(man.optJSONArray("types")) to strs(man.optJSONArray("idPrefixes"))
        for (i in 0 until rs.length()) {
            val r = rs.opt(i)
            if (r is String && r == "stream") return strs(man.optJSONArray("types")) to strs(man.optJSONArray("idPrefixes"))
            if (r is JSONObject && r.optString("name") == "stream") return (strs(r.optJSONArray("types")).ifEmpty { strs(man.optJSONArray("types")) }) to (if (r.has("idPrefixes")) strs(r.optJSONArray("idPrefixes")) else strs(man.optJSONArray("idPrefixes")))
        }
        return null
    }

    fun find(ctx: Context, ref: String): Found {
        val (type, id) = ref.removePrefix("stremio:").split(":", limit = 2).let { it[0] to (it.getOrNull(1) ?: "") }
        val ls = try { JSONArray(ctx.getSharedPreferences("nat", 0).getString("lists", "[]")) } catch (_: Exception) { JSONArray() }
        val adds = (0 until ls.length()).mapNotNull { ls.optJSONObject(it) }.filter { it.optString("type") == "stremio" && it.optString("url").isNotBlank() }
            .distinctBy { base(it.optString("url")) }
        if (adds.isEmpty()) return Found(emptyList(), listOf("Addons" to "No tienes addons agregados"))
        // Otro id del mismo título: tmdb → IMDb (muchos addons solo entienden IMDb)
        val alt: String by lazy {
            val m = Regex("^tmdb:(\\d+)(?::(\\d+):(\\d+))?$").find(id)
            if (m == null) "" else NatTmdb.imdbOf(ctx, type != "movie", m.groupValues[1]).let { tt -> if (tt.isBlank()) "" else tt + (if (m.groupValues[2].isNotBlank()) ":" + m.groupValues[2] + ":" + m.groupValues[3] else "") }
        }
        val anime = Regex("(?i)^(kitsu|mal|anilist|anidb)[:_]").containsMatchIn(id)
        val pool = Executors.newFixedThreadPool(minOf(6, adds.size))
        try {
            val jobs = adds.map { l -> pool.submit(Callable {
                val b = base(l.optString("url"))
                val man = synchronized(manCache) { manCache[b] } ?: try { manifest(b).also { m -> synchronized(manCache) { manCache[b] = m } } } catch (_: Exception) { null }
                val name = man?.optString("name")?.takeIf { it.isNotBlank() } ?: l.optString("name").ifBlank { Uri.parse(b).host ?: "Addon" }
                val sr = if (man != null) streamRes(man) else (emptyList<String>() to emptyList())
                if (sr == null) return@Callable Triple(name, emptyList<Src>(), "— Solo da catálogos (no da enlaces)")
                val (types, pre) = sr
                val ty = when { types.isEmpty() || type in types -> type; anime && "anime" in types -> "anime"; type == "anime" && "series" in types -> "series"; else -> "" }
                if (ty.isBlank()) return@Callable Triple(name, emptyList<Src>(), "— No tiene este tipo de contenido")
                val ids = listOf(id, alt).filter { it.isNotBlank() }.distinct().filter { i -> pre.isEmpty() || pre.any { i.startsWith(it) } }
                if (ids.isEmpty()) return@Callable Triple(name, emptyList<Src>(), "— No reconoce este título (usa otro catálogo)")
                var err = ""; var tor = 0; val out = ArrayList<Src>()
                for (i in ids) {
                    val a = try { json("$b/stream/" + Uri.encode(ty) + "/" + Uri.encode(i) + ".json", 15000).optJSONArray("streams") ?: JSONArray() }
                        catch (e: Exception) { val m = e.message.orEmpty(); err = if (m.contains("402")) "✕ Pide pago (venció el plan del addon o tu debrid)" else if (m.contains("respondió")) "✕ No respondió bien ($m)" else "✕ No respondió (caído o lento)"; null } ?: continue
                    err = ""
                    for (k in 0 until a.length()) { val st = a.optJSONObject(k) ?: continue
                        val u = st.optString("url")
                        if (!u.startsWith("http")) { if (st.has("infoHash")) tor++; continue }
                        val h = st.optJSONObject("behaviorHints")?.optJSONObject("proxyHeaders")?.optJSONObject("request")
                        val ua = h?.optString("User-Agent").orEmpty(); val rf = h?.optString("Referer").orEmpty()
                        val full = if (ua.isBlank() && rf.isBlank()) u else u + "|" + listOfNotNull(ua.takeIf { it.isNotBlank() }?.let { "User-Agent=" + Uri.encode(it) }, rf.takeIf { it.isNotBlank() }?.let { "Referer=" + Uri.encode(it) }).joinToString("&")
                        val t = listOf(st.optString("name"), st.optString("title").ifBlank { st.optString("description") }).filter { it.isNotBlank() }.joinToString(" · ").replace(Regex("\\s+"), " ").trim()
                        out.add(Src(full, t, name))
                    }
                    if (out.isNotEmpty()) break
                }
                val why = when { out.isNotEmpty() -> "✓ " + out.size + (if (out.size == 1) " enlace" else " enlaces"); err.isNotBlank() -> err
                    tor > 0 -> "✕ Solo torrents ($tor): sin debrid no sirven"; else -> "✕ No tiene este título" }
                Triple(name, out.toList(), why)
            }) }
            val res = jobs.map { j -> try { j.get(18, TimeUnit.SECONDS) } catch (_: Exception) { Triple("Addon", emptyList<Src>(), "✕ No respondió a tiempo") } }
            return Found(res.flatMap { it.second }.distinctBy { it.url }, res.map { it.first to it.third })
        } finally { pool.shutdownNow() }
    }

    fun streams(ctx: Context, ref: String): List<String> = find(ctx, ref).srcs.map { it.url }
}
