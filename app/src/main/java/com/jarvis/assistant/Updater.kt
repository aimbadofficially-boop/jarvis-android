package com.jarvis.assistant

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Finds new builds on your GitHub Releases and installs them. Needs a read-only GitHub token because the repo is private. */
object Updater {
    private const val REPO = "aimbadofficially-boop/jarvis-android"

    data class Release(val build: Int, val assetUrl: String?)

    fun installedBuild(ctx: Context): Long =
        PackageInfoCompat.getLongVersionCode(ctx.packageManager.getPackageInfo(ctx.packageName, 0))

    private fun open(url: String, token: String, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 60000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        return c
    }

    fun latest(token: String): Release {
        val c = open("https://api.github.com/repos/$REPO/releases/latest", token, "application/vnd.github+json")
        val code = c.responseCode
        if (code !in 200..299) throw Exception("GitHub said $code. Check the token in Settings.")
        val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val build = Regex("(\\d+)").find(o.optString("tag_name"))?.groupValues?.get(1)?.toIntOrNull() ?: 0
        var asset: String? = null
        val assets = o.optJSONArray("assets")
        if (assets != null) for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name").endsWith(".apk")) asset = a.optString("url")
        }
        return Release(build, asset)
    }

    fun download(ctx: Context, token: String, assetUrl: String): File {
        val first = open(assetUrl, token, "application/octet-stream")
        first.instanceFollowRedirects = false
        val code = first.responseCode
        val conn = if (code in 300..399) {
            val loc = first.getHeaderField("Location") ?: throw Exception("The download link was missing.")
            // The storage server must not get the GitHub token, so follow the redirect without it.
            (URL(loc).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 120000
            }
        } else first
        if (conn.responseCode !in 200..299) throw Exception("Download failed (${conn.responseCode}).")
        val f = File(ctx.cacheDir, "update.apk")
        conn.inputStream.use { input -> f.outputStream().use { input.copyTo(it) } }
        return f
    }

    fun install(ctx: Context, file: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
