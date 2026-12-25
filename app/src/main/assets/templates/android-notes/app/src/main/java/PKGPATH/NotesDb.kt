package {{PACKAGE}}

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Note(val id: Long, val text: String, val done: Boolean, val created: Long)

/**
 * پایگاه‌دادهٔ یادداشت‌ها با SQLiteOpenHelper (بدون Room: وابستگی و پردازشگر حاشیه‌نویسی کمتر، ساخت سریع‌تر روی گوشی).
 * اگر ستونی اضافه کردید، VERSION را یکی بالا ببرید و در onUpgrade با ALTER TABLE داده‌ها را نگه دارید.
 */
class NotesDb(context: Context) : SQLiteOpenHelper(context.applicationContext, NAME, null, VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, done INTEGER NOT NULL DEFAULT 0, created INTEGER NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** کارهای انجام‌نشده اول، بعد تازه‌ترین‌ها. */
    fun all(): List<Note> = readableDatabase.query("notes", null, null, null, null, null, "done ASC, created DESC").use { c ->
        val id = c.getColumnIndexOrThrow("id"); val text = c.getColumnIndexOrThrow("text")
        val done = c.getColumnIndexOrThrow("done"); val created = c.getColumnIndexOrThrow("created")
        buildList { while (c.moveToNext()) add(Note(c.getLong(id), c.getString(text), c.getInt(done) != 0, c.getLong(created))) }
    }

    fun add(text: String): Long = writableDatabase.insert("notes", null, ContentValues().apply {
        put("text", text); put("done", 0); put("created", System.currentTimeMillis())
    })

    fun setText(id: Long, text: String) = update(id, ContentValues().apply { put("text", text) })
    fun setDone(id: Long, done: Boolean) = update(id, ContentValues().apply { put("done", if (done) 1 else 0) })
    fun delete(id: Long) = writableDatabase.delete("notes", "id = ?", arrayOf(id.toString()))

    private fun update(id: Long, v: ContentValues) = writableDatabase.update("notes", v, "id = ?", arrayOf(id.toString()))

    private companion object {
        const val NAME = "notes.db"
        const val VERSION = 1
    }
}
