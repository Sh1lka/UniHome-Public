package com.antigravity.unihome.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val releaseNotes: String,
    val apkName: String,
    val apkSizeBytes: Long,
    val assetApiUrl: String,
    val browserDownloadUrl: String,
    val publishedAt: String,
    val hasUpdate: Boolean
)

/**
 * Self-updater for UniHome supporting PRIVATE (and public) GitHub Releases.
 * - Checks `GET /repos/{owner}/{repo}/releases/latest` with Bearer token.
 * - Downloads private release APK assets via the GitHub Asset API (`Accept: application/octet-stream`),
 *   handling the 302 redirect to AWS S3 cleanly without forwarding the GitHub Authorization header.
 * - Launches the system package installer via FileProvider.
 */
object AppUpdater {
    private const val TAG = "UniHomeUpdater"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val apiClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val noRedirectClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore("-").trim()

    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val rParts = normalizeVersion(remoteTag).split(".").mapNotNull { it.toIntOrNull() }
        val cParts = normalizeVersion(currentVersion).split(".").mapNotNull { it.toIntOrNull() }
        if (rParts.isEmpty()) return false
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val rv = rParts.getOrElse(i) { 0 }
            val cv = cParts.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    suspend fun checkLatestRelease(
        repo: String,
        token: String,
        currentVersion: String
    ): Result<AppReleaseInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanRepo = repo.trim().removePrefix("https://github.com/").trim('/')
            require(cleanRepo.contains("/")) { "Неверный формат репозитория (нужен owner/repo)" }

            val reqBuilder = Request.Builder()
                .url("https://api.github.com/repos/$cleanRepo/releases/latest")
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "UniHome-Android/$currentVersion")
                .get()
            if (token.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer ${token.trim()}")
            }

            apiClient.newCall(reqBuilder.build()).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val hint = when (resp.code) {
                        401 -> "Неверный токен GitHub (401)"
                        404 -> "Релиз не найден или нет доступа к приватному репозиторию (404)"
                        else -> "GitHub HTTP ${resp.code}"
                    }
                    throw IllegalStateException(hint)
                }
                val root = json.parseToJsonElement(txt).jsonObject
                val tagName = root["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val version = normalizeVersion(tagName)
                val title = root["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { tagName } ?: tagName
                val body = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val published = root["published_at"]?.jsonPrimitive?.contentOrNull.orEmpty()

                val assets = root["assets"]?.jsonArray ?: JsonArray(emptyList())
                val apkAsset = assets.map { it.jsonObject }.firstOrNull { a ->
                    val n = a["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    n.endsWith(".apk", ignoreCase = true)
                }
                val apkName = apkAsset?.get("name")?.jsonPrimitive?.contentOrNull.orEmpty()
                val apkSize = apkAsset?.get("size")?.jsonPrimitive?.longOrNull ?: 0L
                val assetApiUrl = apkAsset?.get("url")?.jsonPrimitive?.contentOrNull.orEmpty()
                val browserUrl = apkAsset?.get("browser_download_url")?.jsonPrimitive?.contentOrNull.orEmpty()

                val hasUpdate = isNewerVersion(tagName, currentVersion)
                runCatching {
                    Log.i(TAG, "Checked $cleanRepo: latest=$tagName local=$currentVersion hasUpdate=$hasUpdate asset=$apkName")
                }

                AppReleaseInfo(
                    tagName = tagName,
                    versionName = version,
                    title = title,
                    releaseNotes = body,
                    apkName = apkName,
                    apkSizeBytes = apkSize,
                    assetApiUrl = assetApiUrl,
                    browserDownloadUrl = browserUrl,
                    publishedAt = published,
                    hasUpdate = hasUpdate
                )
            }
        }
    }

    /**
     * Deletes any previously downloaded `.apk` installers from `cacheDir/updates/` so old updates
     * do not accumulate and consume device storage after installation.
     */
    fun cleanupCachedApks(context: Context) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates")
            if (updatesDir.exists() && updatesDir.isDirectory) {
                updatesDir.listFiles()?.forEach { file ->
                    if (file.isFile && file.name.endsWith(".apk", ignoreCase = true)) {
                        file.delete()
                    }
                }
            }
        }
    }

    suspend fun downloadApk(
        context: Context,
        release: AppReleaseInfo,
        token: String,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val targetUrl = release.assetApiUrl.ifBlank { release.browserDownloadUrl }
            require(targetUrl.isNotBlank()) { "В релизе ${release.tagName} не найден APK-файл" }

            cleanupCachedApks(context)
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(updatesDir, "UniHome-${release.versionName.ifBlank { "latest" }}.apk")

            // Step 1: Resolve signed download URL via GitHub Asset API (required for private repos!)
            val initReqBuilder = Request.Builder()
                .url(targetUrl)
                .header("Accept", "application/octet-stream")
                .header("User-Agent", "UniHome-Android")
                .get()
            if (token.isNotBlank()) {
                initReqBuilder.header("Authorization", "Bearer ${token.trim()}")
            }

            var finalStreamUrl: String? = null
            noRedirectClient.newCall(initReqBuilder.build()).execute().use { resp ->
                if (resp.code in 300..399) {
                    finalStreamUrl = resp.header("Location")
                } else if (resp.isSuccessful) {
                    val body = resp.body ?: throw IllegalStateException("Пустой ответ при загрузке APK")
                    writeResponseStream(body.byteStream(), body.contentLength().takeIf { it > 0 } ?: release.apkSizeBytes, outFile, onProgress)
                    return@runCatching outFile
                } else {
                    throw IllegalStateException("Ошибка загрузки APK: HTTP ${resp.code}")
                }
            }

            val signedUrl = finalStreamUrl ?: throw IllegalStateException("GitHub не вернул ссылку для скачивания APK")
            // Step 2: Download from signed S3 URL WITHOUT GitHub Authorization header
            val dlReq = Request.Builder()
                .url(signedUrl)
                .header("User-Agent", "UniHome-Android")
                .get()
                .build()
            downloadClient.newCall(dlReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("Ошибка скачивания файла: HTTP ${resp.code}")
                }
                val body = resp.body ?: throw IllegalStateException("Пустой поток APK")
                writeResponseStream(body.byteStream(), body.contentLength().takeIf { it > 0 } ?: release.apkSizeBytes, outFile, onProgress)
            }
            outFile
        }
    }

    private fun writeResponseStream(
        input: java.io.InputStream,
        expectedBytes: Long,
        outFile: File,
        onProgress: (Int) -> Unit
    ) {
        onProgress(0)
        FileOutputStream(outFile).use { fos ->
            val buf = ByteArray(16 * 1024)
            var downloaded = 0L
            var lastPct = -1
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                fos.write(buf, 0, read)
                downloaded += read
                if (expectedBytes > 0L) {
                    val pct = ((downloaded * 100L) / expectedBytes).toInt().coerceIn(0, 100)
                    if (pct != lastPct) {
                        lastPct = pct
                        onProgress(pct)
                    }
                }
            }
            fos.flush()
        }
        onProgress(100)
    }

    /**
     * Launches Android system installer for the downloaded APK.
     * Returns false if user must first grant "Install unknown apps" permission (opens system settings).
     */
    fun launchApkInstaller(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val settingsIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(settingsIntent)
            return false
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }
}
