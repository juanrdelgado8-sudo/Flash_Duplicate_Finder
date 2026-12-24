package com.flashduplicatefinder

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import java.security.MessageDigest
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private data class MediaItem(val uri: Uri, val name: String, val source: String, val hash: String, val usb: Boolean)
    private val worker = Executors.newSingleThreadExecutor()
    private val checks = mutableMapOf<MediaItem, CheckBox>()
    private var usbTree: Uri? = null
    private lateinit var status: TextView
    private lateinit var results: LinearLayout

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            usbTree = uri
            status.text = "USB folder selected. Tap Scan."
        }
    }
    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { startScan() }
    private val deleteRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        status.text = if (it.resultCode == RESULT_OK) "Android approved phone-file deletion. Refreshing scan…" else "Phone-file deletion was cancelled. Refreshing scan…"
        startScan()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        root.addView(TextView(this).apply { text = "Flash Duplicate Finder"; textSize = 24f })
        status = TextView(this).apply { text = "Find exact duplicate photos and videos on your phone and USB drive."; textSize = 15f }
        root.addView(status)
        root.addView(Button(this).apply { text = "Choose USB folder"; setOnClickListener { folderPicker.launch(null) } })
        root.addView(Button(this).apply { text = "Scan phone + USB"; setOnClickListener { requestMediaPermissions() } })
        root.addView(Button(this).apply { text = "Delete selected duplicates"; setOnClickListener { confirmDelete() } })
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(results) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun requestMediaPermissions() {
        val permissions = if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        val missing = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) startScan() else permissionRequest.launch(missing.toTypedArray())
    }

    private fun startScan() {
        results.removeAllViews()
        checks.clear()
        status.text = "Scanning media and comparing SHA-256 hashes…"
        worker.execute {
            try {
                val found = scanPhone().toMutableList()
                usbTree?.let { tree -> DocumentFile.fromTreeUri(this, tree)?.let { scanUsb(it, found) } }
                val groups = found.groupBy { it.hash }.values.filter { it.size > 1 }
                runOnUiThread {
                    showGroups(groups)
                    status.text = "Scan complete: ${groups.size} duplicate groups found."
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Scan error: ${e.message ?: "Unable to read files"}" }
            }
        }
    }

    private fun scanPhone(): List<MediaItem> {
        val output = mutableListOf<MediaItem>()
        val collections = listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        for (collection in collections) {
            contentResolver.query(collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val uri = ContentUris.withAppendedId(collection, id)
                    val name = cursor.getString(nameCol) ?: "Media $id"
                    hashUri(uri)?.let { output.add(MediaItem(uri, name, "Phone", it, false)) }
                }
            }
        }
        return output
    }

    private fun scanUsb(folder: DocumentFile, output: MutableList<MediaItem>) {
        for (file in folder.listFiles()) {
            if (file.isDirectory) scanUsb(file, output)
            else if (file.isFile && (file.type.orEmpty().startsWith("image/") || file.type.orEmpty().startsWith("video/"))) {
                hashUri(file.uri)?.let { output.add(MediaItem(file.uri, file.name ?: "USB media", "USB", it, true)) }
            }
        }
    }

    private fun hashUri(uri: Uri): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val stream = contentResolver.openInputStream(uri) ?: return null
            stream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) { null }
    }

    private fun showGroups(groups: List<List<MediaItem>>) {
        results.removeAllViews()
        checks.clear()
        groups.forEachIndexed { index, group ->
            results.addView(TextView(this).apply {
                text = "Duplicate group ${index + 1} — ${group.size} identical files"
                textSize = 17f
                setPadding(0, 18, 0, 6)
            })
            group.forEachIndexed { itemIndex, item ->
                val check = CheckBox(this).apply {
                    text = "${if (itemIndex == 0) "KEEP — " else ""}${item.name} (${item.source})"
                    isEnabled = itemIndex != 0
                }
                checks[item] = check
                results.addView(check)
            }
        }
    }

    private fun confirmDelete() {
        val selected = checks.filterValues { it.isChecked }.keys.toList()
        if (selected.isEmpty()) {
            Toast.makeText(this, "Select duplicate copies first. One copy per group is protected.", Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Delete selected duplicates?")
            .setMessage("Permanently delete ${selected.size} selected file(s)? This cannot be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ -> deleteSelected(selected) }
            .show()
    }

    private fun deleteSelected(selected: List<MediaItem>) {
        val usbItems = selected.filter { it.usb }
        var usbDeleted = 0
        usbItems.forEach { item ->
            try { if (DocumentFile.fromSingleUri(this, item.uri)?.delete() == true) usbDeleted++ } catch (_: Exception) { }
        }
        val phoneItems = selected.filterNot { it.usb }
        if (phoneItems.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
            try {
                val request = MediaStore.createDeleteRequest(contentResolver, phoneItems.map { it.uri })
                deleteRequest.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } catch (e: Exception) {
                Toast.makeText(this, "Phone deletion request failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(this, "Deleted $usbDeleted USB file(s).", Toast.LENGTH_LONG).show()
            startScan()
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
