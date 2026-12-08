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
class NatDb private constructor(ctx: Context) : SQLiteOpenHelper(ctx, "nativo.db", null, 3) {
    companion object {
        @Volatile private var inst: NatDb? = null
        fun get(ctx: Context): NatDb = inst ?: synchronized(this) { inst ?: NatDb(ctx.applicationContext).also { inst = it } }
        const val LIVE = 0; const val MOVIE = 1; const val SERIES = 2
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE items(id TEXT PRIMARY KEY, kind INTEGER, name TEXT, norm TEXT, grp TEXT, logo TEXT, url TEXT, list TEXT, ord INTEGER, extra TEXT)")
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
        db.execSQL("CREATE TABLE IF NOT EXISTS progress(id TEXT PRIMARY KEY, kind INTEGER, name TEXT, grp TEXT, logo TEXT, url TEXT, list TEXT, extra TEXT, playUrl TEXT, playTitle TEXT, pos INTEGER, dur INTEGER, at INTEGER)")
        db.execSQL("CREATE TABLE IF NOT EXISTS favs(id TEXT PRIMARY KEY, kind INTEGER, name TEXT, grp TEXT, logo TEXT, url TEXT, list TEXT, extra TEXT, at INTEGER)")
    }

    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) { listOf("items", "eps", "meta").forEach { db.execSQL("DROP TABLE IF EXISTS $it") }; onCreate(db); return }
        mine(db)
    }

    // ---------- Continuar viendo ----------
    data class Prog(val item: Item, val playUrl: String, val playTitle: String, val pos: Long, val dur: Long)
    fun saveProgress(it: Item, playUrl: String, playTitle: String, pos: Long, dur: Long) {
        val db = writableDatabase
        // Casi terminado (o menos de 1 min visto): sale de Continuar viendo
        if (dur > 0 && pos > dur * 0.93 || pos < 60_000) { db.delete("progress", "id=?", arrayOf(it.id)); return }
        db.insertWithOnConflict("progress", null, ContentValues().apply {
            put("id", it.id); put("kind", it.kind); put("name", it.name); put("grp", it.grp); put("logo", it.logo); put("url", it.url); put("list", it.list); put("extra", it.extra)
            put("playUrl", playUrl); put("playTitle", playTitle); put("pos", pos); put("dur", dur); put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun progress(limit: Int = 30): List<Prog> = readableDatabase.rawQuery("SELECT id,kind,name,grp,logo,url,list,extra,playUrl,playTitle,pos,dur FROM progress ORDER BY at DESC LIMIT $limit", null).use { c ->
        val out = ArrayList<Prog>(); while (c.moveToNext()) out.add(Prog(Item(c.getString(0), c.getInt(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7)), c.getString(8), c.getString(9), c.getLong(10), c.getLong(11))); out
    }
    fun progressOf(id: String): Prog? = progress(200).firstOrNull { it.item.id == id }

    // ---------- Mi lista ----------
    fun isFav(id: String): Boolean = readableDatabase.rawQuery("SELECT 1 FROM favs WHERE id=?", arrayOf(id)).use { it.moveToFirst() }
    fun toggleFav(it: Item): Boolean {
        val db = writableDatabase
        if (isFav(it.id)) { db.delete("favs", "id=?", arrayOf(it.id)); return false }
        db.insertWithOnConflict("favs", null, ContentValues().apply {
            put("id", it.id); put("kind", it.kind); put("name", it.name); put("grp", it.grp); put("logo", it.logo); put("url", it.url); put("list", it.list); put("extra", it.extra); put("at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        return true
    }
    fun favs(): List<Item> = cur("SELECT id,kind,name,grp,logo,url,list,extra FROM favs ORDER BY at DESC", arrayOf())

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

    /** Guarda en bloques (una transacción por bloque: rápido y sin llenar la memoria). */
    class Writer(private val db: SQLiteDatabase) {
        private var n = 0
        private val item = db.compileStatement("INSERT OR REPLACE INTO items(id,kind,name,norm,grp,logo,url,list,ord,extra) VALUES(?,?,?,?,?,?,?,?,?,?)")
        private val ep = db.compileStatement("INSERT INTO eps(sid,season,ep,name,url,logo) VALUES(?,?,?,?,?,?)")
        init { db.beginTransaction() }
        private fun tick() { if (++n % 2000 == 0) { db.setTransactionSuccessful(); db.endTransaction(); db.beginTransaction() } }
        fun item(id: String, kind: Int, name: String, grp: String, logo: String, url: String, list: String, ord: Int, extra: String = "") {
            item.clearBindings()
            item.bindString(1, id); item.bindLong(2, kind.toLong()); item.bindString(3, name); item.bindString(4, norm(name)); item.bindString(5, grp)
            item.bindString(6, logo); item.bindString(7, url); item.bindString(8, list); item.bindLong(9, ord.toLong()); item.bindString(10, extra)
            item.executeInsert(); tick()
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
        "SELECT grp, COUNT(*) n FROM items WHERE kind=? GROUP BY grp ORDER BY MIN(ord)", arrayOf(kind.toString())).use { c ->
        val out = ArrayList<Pair<String, Int>>(); while (c.moveToNext()) out.add((c.getString(0) ?: "") to c.getInt(1)); out
    }
    fun byGroup(kind: Int, grp: String, limit: Int, offset: Int = 0) = cur("SELECT $COLS FROM items WHERE kind=? AND grp=? ORDER BY ord LIMIT $limit OFFSET $offset", arrayOf(kind.toString(), grp))
    fun latest(kind: Int, limit: Int) = cur("SELECT $COLS FROM items WHERE kind=? AND logo<>'' ORDER BY ord DESC LIMIT $limit", arrayOf(kind.toString()))
    fun count(kind: Int): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM items WHERE kind=?", arrayOf(kind.toString())).use { if (it.moveToFirst()) it.getInt(0) else 0 }
    fun search(q: String, limit: Int = 120): List<Item> {
        val words = norm(q).split(' ').filter { it.isNotBlank() }.take(4)
        if (words.isEmpty()) return emptyList()
        val where = words.joinToString(" AND ") { "norm LIKE ?" }
        return cur("SELECT $COLS FROM items WHERE $where ORDER BY CASE WHEN norm LIKE ? THEN 0 ELSE 1 END, kind DESC, length(name) LIMIT $limit",
            (words.map { "%$it%" } + (words.first() + "%")).toTypedArray())
    }
    data class Ep(val season: Int, val ep: Int, val name: String, val url: String, val logo: String)
    fun episodes(sid: String): List<Ep> = readableDatabase.rawQuery("SELECT season,ep,name,url,logo FROM eps WHERE sid=? ORDER BY season,ep", arrayOf(sid)).use { c ->
        val out = ArrayList<Ep>(); while (c.moveToNext()) out.add(Ep(c.getInt(0), c.getInt(1), c.getString(2), c.getString(3), c.getString(4))); out
    }
}

private val ACC = Regex("\\p{Mn}+")
fun norm(s: String): String = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(ACC, "").replace(Regex("[^a-z0-9ñ ]+"), " ").replace(Regex("\\s+"), " ").trim()
