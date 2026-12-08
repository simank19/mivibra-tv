package co.mivibra.tv.nat

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Catálogo nativo en SQLite: en memoria solo vive lo que está en pantalla (antes la app web guardaba
 * el catálogo entero en memoria y en TV con poca RAM el sistema la cerraba).
 * kind: 0 canal en vivo, 1 película, 2 serie (una fila por serie; los capítulos se piden al abrirla).
 */
class NatDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "nativo.db", null, 4) {
    companion object {
        @Volatile private var inst: NatDb? = null
        fun get(ctx: Context): NatDb = inst ?: synchronized(this) { inst ?: NatDb(ctx.applicationContext).also { inst = it } }
        const val LIVE = 0; const val MOVIE = 1; const val SERIES = 2
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE items(id TEXT PRIMARY KEY, kind INTEGER, name TEXT, norm TEXT, grp TEXT, logo TEXT, url TEXT, list TEXT, ord INTEGER, extra TEXT, tvg TEXT, kids INTEGER, adult INTEGER)")
        // Guía de canales (XMLTV): solo lo de las próximas 24 horas de tus canales
        db.execSQL("CREATE TABLE epg(ch TEXT, start INTEGER, stop INTEGER, title TEXT, descr TEXT)")
        db.execSQL("CREATE INDEX ix_epg ON epg(ch, stop)")
        db.execSQL("CREATE INDEX ix_kind_grp ON items(kind, grp, ord)")
        db.execSQL("CREATE INDEX ix_norm ON items(norm)")
        // Capítulos de series de listas M3U (las de Xtream se piden al servidor al abrir la serie)
        db.execSQL("CREATE TABLE eps(sid TEXT, season INTEGER, ep INTEGER, name TEXT, url TEXT, logo TEXT)")
        db.execSQL("CREATE INDEX ix_eps ON eps(sid, season, ep)")
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT)")
        mine(db)
    }
    /** Lo tuyo (no se borra al recargar las listas): continuar viendo y Mi lista */
    private fun mine(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS progress(pid TEXT, id TEXT, kind INTEGER, name TEXT, grp TEXT, logo TEXT, url TEXT, list TEXT, extra TEXT, playUrl TEXT, playTitle TEXT, pos INTEGER, dur INTEGER, at INTEGER, PRIMARY KEY(pid, id))")
        db.execSQL("CREATE TABLE IF NOT EXISTS favs(pid TEXT, id TEXT, kind INTEGER, name TEXT, grp TEXT, logo TEXT, url TEXT, list TEXT, extra TEXT, at INTEGER, PRIMARY KEY(pid, id))")
    }

    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {
        // Cambió la forma del catálogo: se vuelve a leer de las listas (continuar viendo y Mi lista se rehacen por perfil)
        listOf("items", "eps", "meta", "epg", "progress", "favs").forEach { db.execSQL("DROP TABLE IF EXISTS $it") }
        onCreate(db)
    }

    // ---------- Continuar viendo ----------
    data class Prog(val item: Item, val playUrl: String, val playTitle: String, val pos: Long, val dur: Long)
    fun saveProgress(it: Item, playUrl: String, playTitle: String, pos: Long, dur: Long) {
        val db = writableDatabase
        // Casi terminado (o menos de 1 min visto): sale de Continuar viendo
        if (dur > 0 && pos > dur * 0.93 || pos < 60_000) { db.delete("progress", "pid=? AND id=?", arrayOf(pid, it.id)); return }
        db.insertWithOnConflict("progress", null, ContentValues().apply {
            put("pid", pid); put("id", it.id); put("kind", it.kind); put("name", it.name); put("grp", it.grp); put("logo", it.logo); put("url", it.url); put("list", it.list); put("extra", it.extra)
            put("playUrl", playUrl); put("playTitle", playTitle); put("pos", pos); put("dur", dur); put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun progress(limit: Int = 30): List<Prog> = readableDatabase.rawQuery("SELECT id,kind,name,grp,logo,url,list,extra,playUrl,playTitle,pos,dur FROM progress WHERE pid=? ORDER BY at DESC LIMIT $limit", arrayOf(pid)).use { c ->
        val out = ArrayList<Prog>(); while (c.moveToNext()) out.add(Prog(Item(c.getString(0), c.getInt(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7)), c.getString(8), c.getString(9), c.getLong(10), c.getLong(11))); out
    }
    fun progressOf(id: String): Prog? = progress(200).firstOrNull { it.item.id == id }

    // ---------- Mi lista ----------
    fun isFav(id: String): Boolean = readableDatabase.rawQuery("SELECT 1 FROM favs WHERE pid=? AND id=?", arrayOf(pid, id)).use { it.moveToFirst() }
    fun toggleFav(it: Item): Boolean {
        val db = writableDatabase
        if (isFav(it.id)) { db.delete("favs", "pid=? AND id=?", arrayOf(pid, it.id)); return false }
        db.insertWithOnConflict("favs", null, ContentValues().apply {
            put("pid", pid); put("id", it.id); put("kind", it.kind); put("name", it.name); put("grp", it.grp); put("logo", it.logo); put("url", it.url); put("list", it.list); put("extra", it.extra); put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }
    fun favs(): List<Item> = cur("SELECT id,kind,name,grp,logo,url,list,extra FROM favs WHERE pid=? ORDER BY at DESC", arrayOf(pid))

    /** Perfil actual: qué se puede ver (infantil, +18) y de quién son Continuar viendo y Mi lista */
    @Volatile var pid = ""
    @Volatile var kidsOnly = false
    @Volatile var adultOk = false
    private val F get() = (if (kidsOnly) " AND kids=1" else "") + (if (!adultOk || kidsOnly) " AND adult=0" else "")

    data class Item(val id: String, val kind: Int, val name: String, val grp: String, val logo: String, val url: String, val list: String, val extra: String)

    fun meta(k: String): String? = readableDatabase.rawQuery("SELECT v FROM meta WHERE k=?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else null }
    fun setMeta(k: String, v: String) { writableDatabase.insertWithOnConflict("meta", null, ContentValues().apply { put("k", k); put("v", v) }, SQLiteDatabase.CONFLICT_REPLACE) }

    fun clearList(list: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.rawQuery("SELECT id FROM items WHERE list=? AND kind=2", arrayOf(list)).use { c -> while (c.moveToNext()) db.delete("eps", "sid=?", arrayOf(c.getString(0))) }
            db.delete("items", "list=?", arrayOf(list))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Cambia lo de un tipo (canales, películas o series) de una lista por lo recién leído */
    fun replaceKind(list: String, tmp: String, kind: Int) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("items", "list=? AND kind=?", arrayOf(list, kind.toString()))
            db.execSQL("UPDATE items SET list=? WHERE list=?", arrayOf(list, tmp))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Guarda en bloques (una transacción por bloque: rápido y sin llenar la memoria). */
    class Writer(private val db: SQLiteDatabase) {
        private var n = 0
        private val item = db.compileStatement("INSERT OR REPLACE INTO items(id,kind,name,norm,grp,logo,url,list,ord,extra,tvg,kids,adult) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")
        private val epg = db.compileStatement("INSERT INTO epg(ch,start,stop,title,descr) VALUES(?,?,?,?,?)")
        private val ep = db.compileStatement("INSERT INTO eps(sid,season,ep,name,url,logo) VALUES(?,?,?,?,?,?)")
        init { db.beginTransaction() }
        private fun tick() { if (++n % 2000 == 0) { db.setTransactionSuccessful(); db.endTransaction(); db.beginTransaction() } }
        fun item(id: String, kind: Int, name: String, grp: String, logo: String, url: String, list: String, ord: Int, extra: String = "", tvg: String = "") {
            item.clearBindings()
            item.bindString(1, id); item.bindLong(2, kind.toLong()); item.bindString(3, name); item.bindString(4, norm(name)); item.bindString(5, grp)
            item.bindString(6, logo); item.bindString(7, url); item.bindString(8, list); item.bindLong(9, ord.toLong()); item.bindString(10, extra)
            item.bindString(11, tvg.lowercase()); item.bindLong(12, if (Rules.kids(kind, grp, name)) 1 else 0); item.bindLong(13, if (Rules.adult(grp)) 1 else 0)
            item.executeInsert(); tick()
        }
        fun prog(ch: String, start: Long, stop: Long, title: String, descr: String) {
            epg.clearBindings(); epg.bindString(1, ch); epg.bindLong(2, start); epg.bindLong(3, stop); epg.bindString(4, title); epg.bindString(5, descr)
            epg.executeInsert(); tick()
        }
        fun ep(sid: String, season: Int, e: Int, name: String, url: String, logo: String) {
            ep.clearBindings()
            ep.bindString(1, sid); ep.bindLong(2, season.toLong()); ep.bindLong(3, e.toLong()); ep.bindString(4, name); ep.bindString(5, url); ep.bindString(6, logo)
            ep.executeInsert(); tick()
        }
        fun done() { db.setTransactionSuccessful(); db.endTransaction() }
        fun fail() { try { db.endTransaction() } catch (_: Exception) {} }
    }
    fun writer() = Writer(writableDatabase)

    private fun cur(sql: String, args: Array<String>): List<Item> = readableDatabase.rawQuery(sql, args).use { c ->
        val out = ArrayList<Item>(c.count)
        while (c.moveToNext()) out.add(Item(c.getString(0), c.getInt(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7)))
        out
    }
    private val COLS = "id,kind,name,grp,logo,url,list,extra"

    /** Categorías de un tipo, con cuántos títulos tiene cada una (las más grandes primero). */
    fun groups(kind: Int): List<Pair<String, Int>> = readableDatabase.rawQuery(
        "SELECT grp, COUNT(*) n FROM items WHERE kind=?$F GROUP BY grp ORDER BY MIN(ord)", arrayOf(kind.toString())).use { c ->
        val out = ArrayList<Pair<String, Int>>(); while (c.moveToNext()) out.add((c.getString(0) ?: "") to c.getInt(1)); out
    }
    fun byGroup(kind: Int, grp: String, limit: Int, offset: Int = 0) = cur("SELECT $COLS FROM items WHERE kind=? AND grp=?$F ORDER BY ord LIMIT $limit OFFSET $offset", arrayOf(kind.toString(), grp))
    fun latest(kind: Int, limit: Int) = cur("SELECT $COLS FROM items WHERE kind=? AND logo<>''$F ORDER BY ord DESC LIMIT $limit", arrayOf(kind.toString()))
    fun count(kind: Int): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM items WHERE kind=?$F", arrayOf(kind.toString())).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    fun search(q: String, limit: Int = 120): List<Item> {
        val words = norm(q).split(' ').filter { it.isNotBlank() }.take(4)
        if (words.isEmpty()) return emptyList()
        val where = words.joinToString(" AND ") { "norm LIKE ?" }
        return cur("SELECT $COLS FROM items WHERE $where$F ORDER BY CASE WHEN norm LIKE ? THEN 0 ELSE 1 END, kind DESC, length(name) LIMIT $limit",
            (words.map { "%$it%" } + (words.first() + "%")).toTypedArray())
    }
    // ---------- Guía ----------
    data class Prog2(val start: Long, val stop: Long, val title: String, val descr: String)
    fun tvgOf(id: String): String = readableDatabase.rawQuery("SELECT tvg FROM items WHERE id=?", arrayOf(id)).use { if (it.moveToFirst()) it.getString(0) ?: "" else "" }
    fun nowNext(ch: String): List<Prog2> {
        if (ch.isBlank()) return emptyList()
        return readableDatabase.rawQuery("SELECT start,stop,title,descr FROM epg WHERE ch=? AND stop>? ORDER BY start LIMIT 2", arrayOf(ch, System.currentTimeMillis().toString())).use { c ->
            val out = ArrayList<Prog2>(); while (c.moveToNext()) out.add(Prog2(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3) ?: "")); out
        }
    }
    fun channelIds(): Set<String> = readableDatabase.rawQuery("SELECT DISTINCT tvg FROM items WHERE kind=0 AND tvg<>''", null).use { c -> val s = HashSet<String>(); while (c.moveToNext()) s.add(c.getString(0)); s }
    fun clearEpg() { writableDatabase.execSQL("DELETE FROM epg") }

    data class Ep(val season: Int, val ep: Int, val name: String, val url: String, val logo: String)
    fun episodes(sid: String): List<Ep> = readableDatabase.rawQuery("SELECT season,ep,name,url,logo FROM eps WHERE sid=? ORDER BY season,ep", arrayOf(sid)).use { c ->
        val out = ArrayList<Ep>(); while (c.moveToNext()) out.add(Ep(c.getInt(0), c.getInt(1), c.getString(2), c.getString(3), c.getString(4))); out
    }
}

private val ACC = Regex("\\p{Mn}+")
fun norm(s: String): String = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(ACC, "").replace(Regex("[^a-z0-9ñ ]+"), " ").replace(Regex("\\s+"), " ").trim()

/** Reglas iguales a las de la app: qué es infantil y qué es +18 */
object Rules {
    private val KIDS = Regex("(?i)(\\bkids?\\b|infantil(es)?|\\bniñ[oa]s\\b|niñez|\\bchildren|cartoons?|caricaturas|dibujos|animad[ao]s|animaci[oó]n|\\banimation|\\bfamiliar(es)?\\b|\\bfamily\\b|disney ?(junior|jr|channel)|nick ?jr|nickelodeon|discovery ?kids|baby ?tv|boomerang|tooncast|pbs ?kids|zoomoo)")
    private val KIDS_NAME = Regex("(?i)(disney ?(junior|jr)|cartoon ?network|cartoonito|nick ?jr|nickelodeon|discovery ?kids|baby ?tv|babyfirst|boomerang|tooncast|pbs ?kids|zoomoo|duck ?tv|baby ?shark|peppa|paw patrol|patrulla canina|bluey|cocomelon|plim ?plim|mundo bita|pocoyo|barney|pinkfong|super ?wings|masha)")
    private val NOT_KIDS = Regex("(?i)(terror|horror|miedo|thriller|suspenso|crimen|crime|asesin|narco|mafia|guerra|\\bwar\\b|er[oó]tic|adult|\\+18|18\\+|xxx|gore|zombi|violen|polic[ií]ac|noticias|news|\\barmas?\\b|guns?\\b|docu|documental)")
    private val ADULT = Regex("(?i)(xxx|\\+18|18\\+|\\badult|porn|erotic|er[oó]tico|hentai|playboy|sexy)")
    @Volatile var kidsGroups: Set<String> = emptySet()
    fun adult(grp: String) = ADULT.containsMatchIn(grp)
    fun kids(kind: Int, grp: String, name: String): Boolean {
        if (adult(grp)) return false
        if (grp in kidsGroups) return true
        if (NOT_KIDS.containsMatchIn(grp)) return false
        return KIDS.containsMatchIn(grp) || KIDS_NAME.containsMatchIn(name)
    }
}
