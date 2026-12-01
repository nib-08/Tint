package com.example.tvplayer

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AbsListView
import android.widget.GridView
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/** Shows every video inside a library folder, including its sub-folders (list or grid). */
class VideosActivity : AppCompatActivity() {

    companion object {
        fun intent(ctx: Context, folder: String): Intent =
            Intent(ctx, VideosActivity::class.java).putExtra("folder", folder)
    }

    private lateinit var store: Store
    private lateinit var adapter: RowAdapter
    private lateinit var listView: ListView
    private lateinit var gridView: GridView
    private lateinit var active: AbsListView
    private lateinit var titleView: TextView
    private lateinit var folder: File
    private var found: List<File> = emptyList()
    private var sorted: List<File> = emptyList()
    private var loaded = false
    private var firstShow = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        store = Store(this)
        GlassItem.animations = store.animations
        folder = File(intent.getStringExtra("folder") ?: "")

        titleView = findViewById(R.id.title)
        titleView.text = folder.name.ifEmpty { folder.path }
        findViewById<TextView>(R.id.hint).text =
            "OK = play     BACK = return     (list / grid and sorting: change on the first screen)"

        listView = findViewById(R.id.list)
        gridView = findViewById(R.id.grid)
        val grid = store.gridView
        adapter = RowAdapter(
            this,
            listOf(Row("Looking for movies...", "", "none")),
            if (grid) R.layout.item_tile else R.layout.item_row
        )
        if (grid) {
            listView.visibility = View.GONE
            gridView.visibility = View.VISIBLE
            gridView.adapter = adapter
            gridView.setOnItemClickListener { _, _, position, _ -> onClickAt(position) }
            active = gridView
        } else {
            gridView.visibility = View.GONE
            listView.visibility = View.VISIBLE
            listView.adapter = adapter
            listView.setOnItemClickListener { _, _, position, _ -> onClickAt(position) }
            active = listView
        }
        active.requestFocus()

        Thread {
            val result = scanVideos(folder)
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    found = result
                    loaded = true
                    refresh()
                }
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        if (!loaded) return
        sorted = if (store.newestFirst) found.sortedByDescending { it.lastModified() }
        else found.sortedBy { it.name.lowercase() }

        titleView.text = folder.name.ifEmpty { folder.path } + "   (" + sorted.size + ")"

        val rows = ArrayList<Row>()
        if (sorted.isEmpty()) rows.add(Row("No videos found in this folder", "", "none"))
        for (f in sorted) {
            val parts = ArrayList<String>()
            parts.add(fmtSize(f.length()))
            if (store.isWatched(f.path)) parts.add("Watched")
            else if (store.canResume(f.path)) parts.add("Resume " + fmtTime(store.position(f.path)))
            val parent = f.parentFile
            if (!store.gridView && parent != null && parent.path != folder.path) parts.add(parent.name)
            rows.add(Row(f.nameWithoutExtension, parts.joinToString("   |   "), "video", f.path))
        }
        adapter.rows = rows
        adapter.notifyDataSetChanged()
        if (firstShow) {
            firstShow = false
            active.setSelection(0)
        }
    }

    private fun onClickAt(position: Int) {
        if (position !in adapter.rows.indices) return
        val row = adapter.rows[position]
        if (row.kind != "video") return
        val playlist: Array<String> =
            if (store.newestFirst) arrayOf(row.value) else sorted.map { it.path }.toTypedArray()
        val idx = playlist.indexOf(row.value).coerceAtLeast(0)
        startActivity(PlayerActivity.intent(this, playlist, idx))
    }
}
