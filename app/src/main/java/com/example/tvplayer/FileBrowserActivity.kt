package com.example.tvplayer

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/**
 * Simple remote-friendly file browser.
 * mode 0 = choose a movie folder, mode 1 = choose a subtitle file.
 */
class FileBrowserActivity : AppCompatActivity() {

    companion object {
        fun folderIntent(ctx: Context): Intent =
            Intent(ctx, FileBrowserActivity::class.java).putExtra("mode", 0)

        fun subtitleIntent(ctx: Context, startDir: String?): Intent =
            Intent(ctx, FileBrowserActivity::class.java)
                .putExtra("mode", 1)
                .putExtra("start", startDir)
    }

    private var mode = 0
    private var cur: File? = null
    private var roots: List<File> = emptyList()
    private lateinit var adapter: RowAdapter
    private lateinit var list: ListView
    private lateinit var titleView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        mode = intent.getIntExtra("mode", 0)
        GlassItem.animations = Store(this).animations
        roots = storageRoots()

        val start = intent.getStringExtra("start")
        if (start != null && File(start).isDirectory) cur = File(start)

        titleView = findViewById(R.id.title)
        findViewById<TextView>(R.id.hint).text =
            if (mode == 0) "Open the folder with your movies, then choose  Use this folder"
            else "Choose a subtitle file  (.srt  .vtt  .ass)"

        list = findViewById(R.id.list)
        adapter = RowAdapter(this, emptyList())
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (position in adapter.rows.indices) onRow(adapter.rows[position])
        }
        list.requestFocus()
        show()
    }

    private fun rootName(r: File): String =
        if (r.path == Environment.getExternalStorageDirectory().path) "Internal storage"
        else "USB / SD card:  " + r.name

    private fun show() {
        val dir = cur
        val rows = ArrayList<Row>()
        if (dir == null) {
            titleView.text = if (mode == 0) "Choose a movie folder" else "Choose a subtitle file"
            for (r in roots) rows.add(Row(rootName(r), r.path, "dir", r.path))
            if (roots.isEmpty()) rows.add(Row("No storage found", "", "none"))
        } else {
            titleView.text = dir.path
            rows.add(Row(".. (go up)", "", "up"))
            if (mode == 0) rows.add(Row("Use this folder", dir.path, "select", dir.path))
            val kids = dir.listFiles()
                ?.filter { !it.name.startsWith(".") }
                ?.sortedBy { it.name.lowercase() }
                ?: emptyList()
            for (k in kids) if (k.isDirectory) rows.add(Row(k.name, "", "dir", k.path))
            if (mode == 1) {
                for (k in kids) {
                    if (k.isFile && k.ext() in SUB_EXT) rows.add(Row(k.name, fmtSize(k.length()), "file", k.path))
                }
                if (rows.none { it.kind == "file" }) rows.add(Row("(no subtitle files in this folder)", "", "none"))
            }
        }
        adapter.rows = rows
        adapter.notifyDataSetChanged()

        val first = when {
            dir != null && mode == 0 -> 1
            else -> rows.indexOfFirst { it.kind == "file" }.coerceAtLeast(0)
        }
        list.setSelection(first)
    }

    private fun onRow(row: Row) {
        when (row.kind) {
            "up" -> goUp()
            "dir" -> {
                cur = File(row.value)
                show()
            }
            "select", "file" -> {
                setResult(RESULT_OK, Intent().putExtra("path", row.value))
                finish()
            }
        }
    }

    private fun goUp() {
        val dir = cur
        if (dir == null) {
            finish()
            return
        }
        val parent = dir.parentFile
        cur = if (parent == null || !parent.canRead() || roots.any { it.path == dir.path }) null else parent
        show()
    }

    override fun onBackPressed() {
        if (cur != null) goUp() else super.onBackPressed()
    }
}
