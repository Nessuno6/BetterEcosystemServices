package com.deangelis.notificationsync

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.net.toUri
import com.deangelis.bes.plugin.api.BesPluginContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Checks GitHub Releases (Nessuno6/BetterEcosystemServices) for updates to the core app and all 5
 * installable plugins, verifies SHA-256 checksums, and installs APKs via Android PackageInstaller.
 */
object GitHubUpdater {
    private const val TAG = "GitHubUpdater"

    data class AssetInfo(
        val name: String,
        val downloadUrl: String,
        val versionCode: Int,
        val versionName: String,
        val sha256: String?,
        val minVersionCode: Int = 0,
    )

    data class ReleaseInfo(
        val tagName: String,
        val releaseNotes: String,
        val htmlUrl: String,
        val core: AssetInfo?,
        val plugins: Map<BesPluginContract.Plugin, AssetInfo>,
    )

    data class State(
        val checking: Boolean = false,
        val release: ReleaseInfo? = null,
        val error: String? = null,
        val activeDownload: String? = null,
        val downloadProgress: Float = 0f,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    fun currentCoreVersionCode(ctx: Context): Int = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode.toInt()
    }.getOrDefault(0)

    fun currentCoreVersionName(ctx: Context): String = runCatching {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "3.0.0"
    }.getOrDefault("3.0.0")

    fun hasCoreUpdate(ctx: Context): Boolean {
        val core = _state.value.release?.core ?: return false
        return core.versionCode > currentCoreVersionCode(ctx)
    }

    fun hasPluginUpdate(plugin: BesPluginContract.Plugin): Boolean {
        val release = _state.value.release ?: return false
        val remote = release.plugins[plugin] ?: return false
        val local = PluginManager.plugins.value[plugin] ?: return false
        if (!local.installed) return false
        if (!local.signatureValid) return true
        return shouldPromptPluginUpdate(
            localVersionCode = local.versionCode,
            remoteVersionCode = remote.versionCode,
            remoteMinVersionCode = remote.minVersionCode,
            coreVersionCode = release.core?.versionCode ?: 0,
        )
    }

    /**
     * Plugins are thin permission/IPC wrappers whose features live in BES Core.
     * Only prompt a plugin update when:
     * - [remoteMinVersionCode] is set and the installed plugin is older than that minimum, OR
     * - [remoteMinVersionCode] is not set (legacy manifest) AND the plugin has an independent
     *   version bump (not just a blanket bump matching [coreVersionCode]).
     */
    internal fun shouldPromptPluginUpdate(
        localVersionCode: Int,
        remoteVersionCode: Int,
        remoteMinVersionCode: Int,
        coreVersionCode: Int,
    ): Boolean {
        if (remoteMinVersionCode > 0) {
            return localVersionCode < remoteMinVersionCode
        }
        return remoteVersionCode > localVersionCode &&
            (coreVersionCode <= 0 || remoteVersionCode != coreVersionCode)
    }

    suspend fun checkForUpdates(ctx: Context): ReleaseInfo? = withContext(Dispatchers.IO) {
        _state.update { it.copy(checking = true, error = null) }
        try {
            val json = JSONObject(httpGetText(BesPluginContract.GITHUB_RELEASES_API))
            val tag = json.optString("tag_name", "")
            val body = json.optString("body", "")
            val htmlUrl = json.optString("html_url", BesPluginContract.GITHUB_REPO_URL)
            val assetsArr = json.optJSONArray("assets")
            val assets = mutableMapOf<String, String>()
            if (assetsArr != null) {
                for (i in 0 until assetsArr.length()) {
                    val a = assetsArr.getJSONObject(i)
                    assets[a.optString("name")] = a.optString("browser_download_url")
                }
            }

            val manifestUrl = assets[BesPluginContract.MANIFEST_ASSET_NAME]
            val manifest = manifestUrl?.let { runCatching { JSONObject(httpGetText(it)) }.getOrNull() }
            val fallbackVerCode = manifest?.optInt("versionCode", 0)?.takeIf { it > 0 } ?: parseTagVersionCode(tag)
            val fallbackVerName = manifest?.optString("versionName")?.takeIf { it.isNotBlank() } ?: tag.removePrefix("v")

            val coreObj = manifest?.optJSONObject("core")
            val coreAssetName = coreObj?.optString("asset")?.takeIf { it.isNotBlank() } ?: BesPluginContract.CORE_ASSET_NAME
            val coreInfo = assets[coreAssetName]?.let { url ->
                AssetInfo(
                    name = coreAssetName,
                    downloadUrl = url,
                    versionCode = coreObj?.optInt("versionCode", fallbackVerCode) ?: fallbackVerCode,
                    versionName = coreObj?.optString("versionName", fallbackVerName) ?: fallbackVerName,
                    sha256 = coreObj?.optString("sha256")?.takeIf { it.isNotBlank() },
                )
            }

            val pluginsObj = manifest?.optJSONObject("plugins")
            val pluginMap = buildMap {
                for (p in BesPluginContract.Plugin.entries) {
                    val po = pluginsObj?.optJSONObject(p.id)
                    val assetName = po?.optString("asset")?.takeIf { it.isNotBlank() } ?: p.assetName
                    val url = assets[assetName] ?: continue
                    put(
                        p,
                        AssetInfo(
                            name = assetName,
                            downloadUrl = url,
                            versionCode = po?.optInt("versionCode", fallbackVerCode) ?: fallbackVerCode,
                            versionName = po?.optString("versionName", fallbackVerName) ?: fallbackVerName,
                            sha256 = po?.optString("sha256")?.takeIf { it.isNotBlank() },
                            minVersionCode = po?.optInt("minVersionCode", 0) ?: 0,
                        ),
                    )
                }
            }

            val info = ReleaseInfo(tag, body, htmlUrl, coreInfo, pluginMap)
            PluginManager.refresh(ctx)
            _state.update { it.copy(checking = false, release = info, error = null) }
            info
        } catch (e: Exception) {
            Log.w(TAG, "Update check failed", e)
            _state.update { it.copy(checking = false, error = e.message ?: "Couldn't reach GitHub") }
            null
        }
    }

    /**
     * Downloads an APK asset, verifies SHA-256 if provided, and hands it to Android PackageInstaller.
     * Returns null on success or an error message on failure.
     */
    suspend fun downloadAndInstall(ctx: Context, asset: AssetInfo, label: String): String? = withContext(Dispatchers.IO) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            withContext(Dispatchers.Main) {
                runCatching {
                    ctx.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${ctx.packageName}".toUri())
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            return@withContext "Allow installing apps from Better Ecosystem Services, then tap Install again"
        }

        _state.update { it.copy(activeDownload = label, downloadProgress = 0f, error = null) }
        try {
            val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
            val file = File(dir, asset.name)
            val digest = downloadFile(asset.downloadUrl, file) { p ->
                _state.update { it.copy(downloadProgress = p) }
            }
            if (!asset.sha256.isNullOrBlank() && !digest.equals(asset.sha256, ignoreCase = true)) {
                file.delete()
                val msg = "Checksum mismatch for $label"
                _state.update { it.copy(activeDownload = null, error = msg) }
                return@withContext msg
            }
            installApk(ctx, file)
            _state.update { it.copy(activeDownload = null, downloadProgress = 1f) }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Download/install failed for $label", e)
            val msg = e.message ?: "Download failed"
            _state.update { it.copy(activeDownload = null, error = msg) }
            msg
        }
    }

    private fun installApk(ctx: Context, file: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite(file.name, 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(ctx, InstallResultReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                ctx,
                sessionId,
                intent,
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.commit(pi.intentSender)
        }
    }

    private fun httpGetText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "BetterEcosystemServices")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("GitHub returned HTTP $code")
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }

    private fun downloadFile(url: String, dest: File, onProgress: (Float) -> Unit): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "BetterEcosystemServices")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Download returned HTTP $code")
            val total = conn.contentLengthLong
            val md = MessageDigest.getInstance("SHA-256")
            var readTotal = 0L
            val buf = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                dest.outputStream().use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        readTotal += n
                        if (total > 0) onProgress((readTotal.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }

    private fun parseTagVersionCode(tag: String): Int {
        val parts = tag.removePrefix("v").split('.').mapNotNull { it.toIntOrNull() }
        return when {
            parts.size >= 2 -> parts[0] * 10 + parts[1]
            parts.size == 1 -> parts[0] * 10
            else -> 0
        }
    }
}

/** Receives PackageInstaller session status and opens the system confirmation prompt when needed. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(confirm) }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                PluginManager.refresh(context)
                Toast.makeText(context, "Installed", Toast.LENGTH_SHORT).show()
            }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Install cancelled"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
