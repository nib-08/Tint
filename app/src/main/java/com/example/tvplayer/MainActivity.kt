package com.example.tvplayer

import android.content.Intent
import android.os.Bundle
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/** Home screen: your library folders (like "New Movies"). */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQ_FOLDER = 11
    }

    private lateinit var store: Store
    private lateinit var adapter: RowAdapter
    private lateinit var list: ListView
    private var folders: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_list)
        store = Store(this)
        GlassItem.animations = store.animations
        findViewById<TextView>(R.id.title).text = "tint"
        findViewById<TextView>(R.id.hint).text = "UP / DOWN = move     OK = select     BACK = exit"
        list = findViewById(R.id.list)
        adapter = RowAdapter(this, emptyList())
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (position in adapter.rows.indices) onRow(adapter.rows[position])
        }
        list.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        folders = store.folders()
        val rows = ArrayList<Row>()

        val last = store.lastVideo
        if (last != null && File(last).exists() && !store.isWatched(last)) {
            val pos = store.position(last)
            val extra = if (pos > 10_000) "   -   at " + fmtTime(pos) else ""
            rows.add(Row("Continue watching", File(last).nameWithoutExtension + extra, "continue", last))
        }
        for (f in folders) {
            rows.add(Row(File(f).name.ifEmpty { f }, f, "folder", f))
        }
        rows.add(Row("+  Add a folder", "Pick the folder that has your movies", "add"))
        if (folders.isNotEmpty()) rows.add(Row("Remove a folder", "Movies are never deleted", "remove"))

        rows.add(Row("Movies shown as:  " + if (store.gridView) "Grid" else "List", "OK to switch", "view"))
        rows.add(Row("Sort movies:  " + if (store.newestFirst) "Newest first" else "Name A-Z",
            "OK to switch.  Name A-Z also plays the next episode automatically.", "sort"))
        rows.add(Row("Animations:  " + if (store.animations) "On" else "Off",
            "Turn off if the menus ever feel slow", "anim"))

        adapter.rows = rows
        adapter.notifyDataSetChanged()
    }

    private fun onRow(row: Row) {
        when (row.kind) {
            "continue" -> startActivity(PlayerActivity.intent(this, arrayOf(row.value), 0))
            "folder" -> startActivity(VideosActivity.intent(this, row.value))
            "add" -> startActivityForResult(FileBrowserActivity.folderIntent(this), REQ_FOLDER)
            "remove" -> showRemove()
            "view" -> { store.gridView = !store.gridView; refresh() }
            "sort" -> { store.newestFirst = !store.newestFirst; refresh() }
            "anim" -> {
                store.animations = !store.animations
                GlassItem.animations = store.animations
                refresh()
            }
        }
    }

    private fun showRemove() {
        val names = folders.map { p -> File(p).name.ifEmpty { p } }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Remove which folder?")
            .setItems(names) { _, which ->
                if (which in folders.indices) {
                    store.removeFolder(folders[which])
                    refresh()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FOLDER && resultCode == RESULT_OK) {
            val path = data?.getStringExtra("path") ?: return
            store.addFolder(path)
        }
    }
}
