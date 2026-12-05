package com.otacon.s3_browser

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.concurrent.Executors

/**
 * Android counterpart of ios/Runner/AppDelegate.swift. Exposes the same three
 * method channels the Dart side already talks to:
 *
 * - com.s3browser/shared_files: on iOS a separate Share Extension copies files
 *   into the App Group container and opens the app via s3browser://share. On
 *   Android the app itself is the share target (ACTION_SEND/SEND_MULTIPLE
 *   intent filters in the manifest), so this activity copies the shared
 *   content:// URIs into its cache and hands the file paths to Flutter.
 * - com.s3browser/video: launches the native fullscreen VideoPlayerActivity,
 *   mirroring AVPlayerViewController.
 * - com.s3browser/credentials: iOS mirrors credentials into App Group storage
 *   so the out-of-process extension can authenticate. On Android the share is
 *   handled in-process by Flutter, which already reads secure storage, so
 *   there is nothing to mirror; succeed without copying secrets anywhere.
 */
class MainActivity : FlutterActivity() {
    private var sharedFilesChannel: MethodChannel? = null

    // Single thread: copying shared files and answering getPendingSharedFiles
    // run in submission order, so a read always sees a copy that started first.
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingSharedFiles = mutableListOf<String>()

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger

        sharedFilesChannel = MethodChannel(messenger, "com.s3browser/shared_files").apply {
            setMethodCallHandler { call, result ->
                when (call.method) {
                    "getPendingSharedFiles" -> ioExecutor.execute {
                        val files = synchronized(pendingSharedFiles) {
                            pendingSharedFiles.toList().also { pendingSharedFiles.clear() }
                        }
                        mainHandler.post { result.success(files) }
                    }
                    "clearSharedFiles" -> ioExecutor.execute {
                        sharedFilesDir().deleteRecursively()
                        mainHandler.post { result.success(true) }
                    }
                    else -> result.notImplemented()
                }
            }
        }

        MethodChannel(messenger, "com.s3browser/video").setMethodCallHandler { call, result ->
            if (call.method == "playVideo") {
                val url = call.argument<String>("url")
                if (url.isNullOrBlank()) {
                    result.error("INVALID_URL", "Invalid video URL", null)
                } else {
                    startActivity(VideoPlayerActivity.intent(this, url))
                    result.success(null)
                }
            } else {
                result.notImplemented()
            }
        }

        MethodChannel(messenger, "com.s3browser/credentials").setMethodCallHandler { call, result ->
            when (call.method) {
                "saveCredentialsForExtension", "clearCredentialsForExtension" -> result.success(true)
                else -> result.notImplemented()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Skip on recreation so a rotated activity doesn't re-import the share.
        if (savedInstanceState == null) handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onDestroy() {
        ioExecutor.shutdown()
        super.onDestroy()
    }

    private fun handleShareIntent(intent: Intent?) {
        val uris = sharedUris(intent ?: return)
        if (uris.isEmpty()) return

        ioExecutor.execute {
            val batchDir = File(sharedFilesDir(), System.currentTimeMillis().toString()).apply { mkdirs() }
            val paths = uris.mapIndexedNotNull { index, uri -> copyToCache(uri, batchDir, index) }
            if (paths.isEmpty()) batchDir.deleteRecursively()
            synchronized(pendingSharedFiles) { pendingSharedFiles.addAll(paths) }
            // Same signal the iOS AppDelegate sends when opened via s3browser://share.
            // Flutter also polls on startup and resume, which covers a cold start
            // where the Dart handler isn't registered yet.
            if (paths.isNotEmpty()) {
                mainHandler.post { sharedFilesChannel?.invokeMethod("onSharedFilesReceived", null) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun sharedUris(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND ->
            listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE ->
            intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }

    private fun copyToCache(uri: Uri, dir: File, index: Int): String? = try {
        val name = uniqueName(dir, sanitize(displayName(uri) ?: "shared_${System.currentTimeMillis()}_$index"))
        val target = File(dir, name)
        contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        } ?: return null
        target.absolutePath
    } catch (e: Exception) {
        android.util.Log.w("S3Browser", "Failed to import shared file $uri", e)
        null
    }

    private fun displayName(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }

    // Dart derives the S3 object name from the last path segment, so keep the
    // original filename but strip anything that could escape the directory.
    private fun sanitize(name: String): String =
        name.replace(Regex("[/\\\\\\u0000]"), "_").trim().ifEmpty { "shared_file" }

    private fun uniqueName(dir: File, name: String): String {
        if (!File(dir, name).exists()) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val ext = name.substring(dot)
        var n = 1
        while (File(dir, "$base ($n)$ext").exists()) n++
        return "$base ($n)$ext"
    }

    private fun sharedFilesDir() = File(cacheDir, "SharedFiles")
}
