package com.example.tvplayer

import android.content.Context
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

val VIDEO_EXT = setOf(
    "mp4", "mkv", "avi", "mov", "m4v", "webm", "ts", "flv",
    "3gp", "mpg", "mpeg", "m2ts", "mts", "vob"
)
val SUB_EXT = setOf("srt", "vtt", "ass", "ssa")

// Text encodings for subtitle files (Auto = UTF-8, falling back to Western)
val ENC_LABELS = arrayOf("Auto", "Arabic", "Cyrillic", "Turkish", "Western")
val ENC_CHARSETS = arrayOf<String?>(null, "windows-1256", "windows-1251", "windows-1254", "windows-1252")

fun File.ext(): String = extension.lowercase(Locale.ROOT)

fun fmtTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0L)
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

fun fmtSize(bytes: Long): String {
    val kb = bytes / 1024.0
    return when {
        kb < 1024 -> String.format(Locale.US, "%.0f KB", kb)
        kb < 1024 * 1024 -> String.format(Locale.US, "%.0f MB", kb / 1024)
        else -> String.format(Locale.US, "%.1f GB", kb / (1024 * 1024))
    }
}

/** Remembers folders, watch positions and settings. */
class Store(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("tvplayer", Context.MODE_PRIVATE)

    fun folders(): MutableList<String> {
        val raw = p.getString("folders", "") ?: ""
        return raw.split("\n").filter { it.isNotBlank() }.toMutableList()
    }

    fun addFolder(path: String) {
        val l = folders()
        if (!l.contains(path)) {
            l.add(path)
            p.edit().putString("folders", l.joinToString("\n")).apply()
        }
    }

    fun removeFolder(path: String) {
        val l = folders()
        l.remove(path)
        p.edit().putString("folders", l.joinToString("\n")).apply()
    }

    var subSize: Float
        get() = p.getFloat("subSize", 40f)
        set(v) { p.edit().putFloat("subSize", v).apply() }

    var subOn: Boolean
        get() = p.getBoolean("subOn", true)
        set(v) { p.edit().putBoolean("subOn", v).apply() }

    var encoding: Int
        get() = p.getInt("enc", 0)
        set(v) { p.edit().putInt("enc", v).apply() }

    var resize: Int
        get() = p.getInt("resize", 0)
        set(v) { p.edit().putInt("resize", v).apply() }

    var gridView: Boolean
        get() = p.getBoolean("grid", false)
        set(v) { p.edit().putBoolean("grid", v).apply() }

    var newestFirst: Boolean
        get() = p.getBoolean("newest", true)
        set(v) { p.edit().putBoolean("newest", v).apply() }

    var animations: Boolean
        get() = p.getBoolean("anim", true)
        set(v) { p.edit().putBoolean("anim", v).apply() }

    var lastVideo: String?
        get() = p.getString("last", null)
        set(v) { p.edit().putString("last", v).apply() }

    fun position(path: String): Long = p.getLong("pos:$path", 0L)
    fun duration(path: String): Long = p.getLong("dur:$path", 0L)

    fun savePosition(path: String, pos: Long, dur: Long) {
        p.edit().putLong("pos:$path", pos).putLong("dur:$path", dur).apply()
    }

    fun delay(path: String): Long = p.getLong("delay:$path", 0L)
    fun saveDelay(path: String, v: Long) { p.edit().putLong("delay:$path", v).apply() }

    fun subFile(path: String): String? = p.getString("sub:$path", null)
    fun saveSubFile(path: String, sub: String) { p.edit().putString("sub:$path", sub).apply() }

    fun isWatched(path: String): Boolean {
        val d = duration(path)
        return d > 0 && position(path) >= d * 0.95
    }

    fun canResume(path: String): Boolean {
        val d = duration(path)
        val pos = position(path)
        return pos > 10_000 && (d == 0L || pos < d * 0.95)
    }
}

/** One line in a list. kind tells the screen what to do when it is clicked. */
class Row(val title: String, val sub: String, val kind: String, val value: String = "")

private val TILE_COLORS = intArrayOf(
    0xFF8AB4FF.toInt(), 0xFFB794F6.toInt(), 0xFF7EE0C3.toInt(),
    0xFFFFA8C5.toInt(), 0xFFFFD08A.toInt(), 0xFF9AD0F5.toInt()
)

class RowAdapter(
    private val ctx: Context,
    var rows: List<Row>,
    private val layout: Int = R.layout.item_row
) : BaseAdapter() {

    private class Holder(val title: TextView, val sub: TextView, val initial: TextView?)

    override fun getCount(): Int = rows.size
    override fun getItem(position: Int): Any = rows[position]
    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v: View
        val h: Holder
        if (convertView == null) {
            v = LayoutInflater.from(ctx).inflate(layout, parent, false)
            h = Holder(
                v.findViewById<TextView>(R.id.row_title),
                v.findViewById<TextView>(R.id.row_sub),
                v.findViewById<TextView>(R.id.row_initial)
            )
            v.tag = h
        } else {
            v = convertView
            h = v.tag as Holder
        }
        (v as? GlassItem)?.reset()

        val r = rows[position]
        h.title.text = r.title
        h.sub.text = r.sub
        h.sub.visibility = if (r.sub.isEmpty()) View.GONE else View.VISIBLE
        val ini = h.initial
        if (ini != null) {
            val c = r.title.firstOrNull { it.isLetterOrDigit() }
            ini.text = if (c != null) c.uppercaseChar().toString() else "?"
            ini.setTextColor(TILE_COLORS[(r.title.hashCode() and 0x7fffffff) % TILE_COLORS.size])
        }
        return v
    }
}

/** All videos inside a folder, including sub-folders. */
fun scanVideos(root: File, maxFiles: Int = 3000): List<File> {
    val out = ArrayList<File>()
    fun walk(dir: File, depth: Int) {
        if (depth > 8 || out.size >= maxFiles) return
        val kids = dir.listFiles() ?: return
        for (f in kids) {
            if (f.name.startsWith(".")) continue
            if (f.isDirectory) walk(f, depth + 1)
            else if (f.ext() in VIDEO_EXT) out.add(f)
            if (out.size >= maxFiles) return
        }
    }
    walk(root, 0)
    return out
}

/** Internal storage plus any USB drive / SD card the TV exposes. */
fun storageRoots(): List<File> {
    val result = LinkedHashMap<String, File>()
    fun add(f: File) {
        if (f.isDirectory && f.canRead()) {
            val key = try { f.canonicalPath } catch (e: Exception) { f.path }
            if (!result.containsKey(key)) result[key] = f
        }
    }
    add(Environment.getExternalStorageDirectory())
    File("/storage").listFiles()?.forEach {
        if (it.name != "emulated" && it.name != "self") add(it)
    }
    File("/mnt").listFiles()?.forEach {
        val n = it.name.lowercase(Locale.ROOT)
        if (n.startsWith("usb") || n.startsWith("sd") || n.startsWith("ext")) add(it)
    }
    return result.values.toList()
}

/** Finds a subtitle next to the video, e.g. Movie.mkv -> Movie.srt or Movie.en.srt */
fun findSidecar(video: File): File? {
    val dir = video.parentFile ?: return null
    val base = video.nameWithoutExtension
    val list = dir.listFiles()?.filter {
        it.isFile && it.ext() in SUB_EXT && it.name.startsWith(base, ignoreCase = true)
    } ?: return null
    return list.sortedBy { it.name.length }.firstOrNull()
}

class Cue(val start: Long, val end: Long, val text: String)

/** Reads .srt, .vtt, .ass and .ssa subtitle files. */
object SubParser {
    private val TIME = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
    private val TAGS = Regex("<[^>]*>")
    private val BRACES = Regex("\\{[^}]*\\}")
    private val BLOCKS = Regex("\n{2,}")

    fun parse(file: File, encIdx: Int): List<Cue> {
        if (file.length() > 6_000_000) return emptyList()
        val text = decode(file.readBytes(), encIdx).replace("\r\n", "\n").replace('\r', '\n')
        val ext = file.ext()
        val cues = if (ext == "ass" || ext == "ssa") parseAss(text) else parseSrt(text)
        return cues.sortedBy { it.start }
    }

    /** The text to show at time t (milliseconds), or null. */
    fun find(cues: List<Cue>, t: Long): String? {
        var lo = 0
        var hi = cues.size - 1
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].start <= t) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx < 0) return null
        val hits = ArrayList<String>()
        var i = idx
        while (i >= 0 && i > idx - 4) {
            if (cues[i].end > t) hits.add(0, cues[i].text)
            i--
        }
        return if (hits.isEmpty()) null else hits.joinToString("\n")
    }

    private fun decode(b: ByteArray, encIdx: Int): String {
        val s: String
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) {
            s = String(b, 2, b.size - 2, Charsets.UTF_16LE)
        } else if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) {
            s = String(b, 2, b.size - 2, Charsets.UTF_16BE)
        } else {
            val cs = ENC_CHARSETS.getOrNull(encIdx)
            s = if (cs != null) {
                String(b, charset(cs))
            } else {
                try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(b)).toString()
                } catch (e: CharacterCodingException) {
                    String(b, charset("windows-1252"))
                }
            }
        }
        return s.removePrefix("\uFEFF")
    }

    private fun parseTime(s: String): Long {
        val m = TIME.find(s) ?: return -1L
        val h = m.groupValues[1].ifEmpty { "0" }.toLong()
        val min = m.groupValues[2].toLong()
        val sec = m.groupValues[3].toLong()
        val ms = m.groupValues[4].padEnd(3, '0').toLong()
        return ((h * 60 + min) * 60 + sec) * 1000 + ms
    }

    private fun clean(s: String): String =
        s.replace(TAGS, "").replace(BRACES, "").replace("&nbsp;", " ").trim()

    private fun parseSrt(text: String): List<Cue> {
        val out = ArrayList<Cue>()
        for (block in text.split(BLOCKS)) {
            val lines = block.split("\n")
            val ai = lines.indexOfFirst { it.contains("-->") }
            if (ai < 0) continue
            val parts = lines[ai].split("-->")
            if (parts.size < 2) continue
            val s = parseTime(parts[0])
            val e = parseTime(parts[1])
            if (s < 0 || e < 0) continue
            val body = clean(lines.drop(ai + 1).joinToString("\n"))
            if (body.isNotEmpty()) out.add(Cue(s, e, body))
        }
        return out
    }

    private fun parseAss(text: String): List<Cue> {
        val out = ArrayList<Cue>()
        var startI = 1
        var endI = 2
        var textI = 9
        var n = 10
        for (line in text.split("\n")) {
            val l = line.trim()
            if (l.startsWith("Format:", true) && l.contains("Text", true)) {
                val cols = l.substringAfter(":").split(",").map { it.trim().lowercase(Locale.ROOT) }
                startI = cols.indexOf("start")
                endI = cols.indexOf("end")
                textI = cols.indexOf("text")
                n = cols.size
            } else if (l.startsWith("Dialogue:", true)) {
                if (startI < 0 || endI < 0 || textI < 0) continue
                val f = l.substringAfter(":").trimStart().split(",", limit = n)
                if (f.size < n) continue
                val s = parseTime(f[startI])
                val e = parseTime(f[endI])
                if (s < 0 || e < 0) continue
                val t = clean(f[textI].replace("\\N", "\n").replace("\\n", "\n"))
                if (t.isNotEmpty()) out.add(Cue(s, e, t))
            }
        }
        return out
    }
}
