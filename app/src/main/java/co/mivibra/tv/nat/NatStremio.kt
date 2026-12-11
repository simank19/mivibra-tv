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
                val grp = if (g != null) "$cname · $g" else cname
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
                        w.item("$list:st:$mt:$id", kind, title, grp, m.optString("poster").ifBlank { m.optString("background") }, "stremio:$mt:$id", tmp, ord++, extra)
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
                val cats = man.optJSONArray("catalogs") ?: continue
                for (ci in 0 until cats.length()) {
                    val c = cats.optJSONObject(ci) ?: continue; val type = c.optString("type")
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

    /** Enlaces directos para "stremio:tipo:id": se piden a todos los addons instalados que dan enlaces. Primero el mejor. */
    fun streams(ctx: Context, ref: String): List<String> {
        val (type, id) = ref.removePrefix("stremio:").split(":", limit = 2).let { it[0] to (it.getOrNull(1) ?: "") }
        val ls = try { JSONArray(ctx.getSharedPreferences("nat", 0).getString("lists", "[]")) } catch (_: Exception) { JSONArray() }
        val bases = (0 until ls.length()).mapNotNull { ls.optJSONObject(it) }.filter { it.optString("type") == "stremio" && it.optString("url").isNotBlank() }.map { base(it.optString("url")) }.distinct()
        if (bases.isEmpty()) return emptyList()
        val pool = Executors.newFixedThreadPool(minOf(6, bases.size))
        try {
            val jobs = bases.map { b -> pool.submit(Callable {
                val a = try { json("$b/stream/" + Uri.encode(type) + "/" + Uri.encode(id) + ".json", 12000).optJSONArray("streams") } catch (_: Exception) { null } ?: JSONArray()
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { s ->
                    val u = s.optString("url"); if (!u.startsWith("http")) return@mapNotNull null
                    val h = s.optJSONObject("behaviorHints")?.optJSONObject("proxyHeaders")?.optJSONObject("request")
                    val ua = h?.optString("User-Agent").orEmpty(); val ref2 = h?.optString("Referer").orEmpty()
                    if (ua.isBlank() && ref2.isBlank()) u else u + "|" + listOfNotNull(ua.takeIf { it.isNotBlank() }?.let { "User-Agent=" + Uri.encode(it) }, ref2.takeIf { it.isNotBlank() }?.let { "Referer=" + Uri.encode(it) }).joinToString("&")
                }
            }) }
            return jobs.flatMap { j -> try { j.get(15, TimeUnit.SECONDS) } catch (_: Exception) { emptyList() } }.distinct()
        } finally { pool.shutdownNow() }
    }
}
