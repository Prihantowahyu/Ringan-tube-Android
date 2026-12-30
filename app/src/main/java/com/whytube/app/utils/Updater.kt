package com.whytube.app.utils

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.whytube.app.BuildConfig
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** Cek rilis terbaru di GitHub, unduh APK, lalu buka pemasang Android. */
object Updater {
    private const val LATEST =
        "https://api.github.com/repos/Prihantowahyu/Ringan-tube-Android/releases/latest"
    private val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()

    fun check(activity: AppCompatActivity) {
        activity.lifecycleScope.launch {
            // Gagal cek (offline, dll.) diabaikan diam-diam
            val release = withContext(Dispatchers.IO) {
                runCatching {
                    client.newCall(Request.Builder().url(LATEST).build()).execute().use {
                        check(it.isSuccessful)
                        JSONObject(it.body!!.string())
                    }
                }.getOrNull()
            } ?: return@launch

            val tag = release.optString("tag_name")
            val latest = tag.substringAfterLast('.').toIntOrNull() ?: return@launch
            if (latest <= BuildConfig.VERSION_CODE || activity.isFinishing) return@launch

            val assets = release.optJSONArray("assets") ?: return@launch
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk") } ?: return@launch
            val url = apk.getString("browser_download_url")

            AlertDialog.Builder(activity)
                .setTitle("Versi baru $tag")
                .setMessage("Unduh dan pasang sekarang?")
                .setPositiveButton("Update") { _, _ -> install(activity, url) }
                .setNegativeButton("Nanti", null)
                .show()
        }
    }

    private fun install(activity: AppCompatActivity, url: String) {
        // Android 6 ke bawah: unduh lewat browser
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            return
        }
        Toast.makeText(activity, "Mengunduh update...", Toast.LENGTH_LONG).show()
        activity.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(activity.cacheDir, "update.apk")
                    client.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        check(r.isSuccessful) { "HTTP ${r.code}" }
                        file.outputStream().use { r.body!!.byteStream().copyTo(it) }
                    }
                    file
                }
            }
            result.onSuccess { file ->
                val uri = FileProvider.getUriForFile(
                    activity, "${activity.packageName}.files", file)
                activity.startActivity(Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure {
                Toast.makeText(activity, "Update gagal: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}
