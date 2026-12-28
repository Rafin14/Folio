package dev.folio.scanner.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.folio.scanner.BuildConfig
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val releases = "https://github.com/Rafin14/Folio/releases"

internal fun newerRelease(tag: String, installed: String): Boolean {
    fun version(text: String): List<Int>? {
        val parts = text.split('.')
        if (parts.size != 3) return null
        return parts.map { part ->
            if (part.isEmpty() || !part.all { it in '0'..'9' }) return null
            part.toIntOrNull() ?: return null
        }
    }
    val next = version(tag.removePrefix("v")) ?: return false
    val current = version(installed) ?: return false
    val first = next.indices.firstOrNull { next[it] != current[it] } ?: return false
    return next[first] > current[first]
}

internal data class UpdateAsset(val version: String, val bytes: Long, val sha256: String) {
    val name get() = "Folio-$version-universal.apk"
    val url get() = "$releases/download/v$version/$name"
}

internal fun releaseAsset(json: JSONObject): UpdateAsset {
    require(!json.getBoolean("draft") && !json.getBoolean("prerelease"))
    val tag = json.getString("tag_name")
    require(tag.matches(Regex("""v[0-9]{1,9}\.[0-9]{1,9}\.[0-9]{1,9}""")))
    val version = tag.drop(1)
    val assets = json.getJSONArray("assets")
    val file = (0 until assets.length()).map { assets.getJSONObject(it) }.single {
        it.optString("name") == "Folio-$version-universal.apk" && it.optString("state") == "uploaded"
    }
    val digest = file.getString("digest")
    require(digest.matches(Regex("sha256:[0-9a-f]{64}")))
    val size = file.getLong("size")
    require(size in 1L..1_073_741_824L)
    return UpdateAsset(version, size, digest.substringAfter(':'))
}

private fun connection(address: String) = (URL(address).openConnection() as HttpURLConnection).apply {
    connectTimeout = 8000
    readTimeout = 20000
    setRequestProperty("User-Agent", "Folio-Android")
}

private fun latestRelease(): UpdateAsset {
    val conn = connection("https://api.github.com/repos/Rafin14/Folio/releases/latest")
    return try {
        conn.instanceFollowRedirects = false
        check(conn.responseCode == 200)
        conn.inputStream.bufferedReader().use { releaseAsset(JSONObject(it.readText())) }
    } finally {
        conn.disconnect()
    }
}

@Suppress("DEPRECATION")
private fun verifyPackage(app: Application, apk: File) {
    val pm = app.packageManager
    val flags = android.content.pm.PackageManager.GET_SIGNATURES
    val current = pm.getPackageInfo(app.packageName, flags)
    val candidate = requireNotNull(pm.getPackageArchiveInfo(apk.path, flags))
    require(candidate.packageName == app.packageName && candidate.versionCode > current.versionCode)
    val signers = requireNotNull(current.signatures)
    require(signers.isNotEmpty() && signers.toSet() == candidate.signatures?.toSet())
}

private suspend fun download(app: Application, asset: UpdateAsset, progress: (Int) -> Unit): File =
    withContext(Dispatchers.IO) {
        val folder = File(app.cacheDir, "updates").apply { mkdirs() }
        check(folder.usableSpace > asset.bytes + 32L * 1024 * 1024)
        val part = File.createTempFile("download-", ".part", folder)
        val conn = connection(asset.url)
        try {
            check(conn.responseCode == 200 && conn.url.protocol == "https")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            var percent = -1
            conn.inputStream.buffered().use { input ->
                part.outputStream().buffered().use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= asset.bytes)
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                        val next = (total * 100 / asset.bytes).toInt()
                        if (percent != next) {
                            percent = next
                            withContext(Dispatchers.Main) { progress(next) }
                        }
                    }
                }
            }
            ensureActive()
            check(total == asset.bytes && digest.digest().joinToString("") { "%02x".format(it) } == asset.sha256)
            val apk = File(folder, asset.name)
            check(part.renameTo(apk))
            try {
                verifyPackage(app, apk)
            } catch (e: Exception) {
                apk.delete()
                throw e
            }
            apk
        } finally {
            conn.disconnect()
            part.delete()
        }
    }

// Keep recent handoffs available to the system installer, even across process restarts.
internal fun pruneUpdateCache(folder: File, installed: String, now: Long) {
    val apk = Regex("""Folio-([0-9]{1,9}[.][0-9]{1,9}[.][0-9]{1,9})-universal[.]apk""")
    folder.listFiles()?.forEach { file ->
        if (!file.isFile) return@forEach
        val version = apk.matchEntire(file.name)?.groupValues?.get(1)
        val partial = file.name.startsWith("download-") && file.name.endsWith(".part")
        val expired = now - file.lastModified() >= 24L * 60 * 60 * 1000
        if ((version != null && (!newerRelease(version, installed) || expired)) || (partial && expired)) {
            file.delete()
        }
    }
}

internal class FolioUpdates(private val app: Application, private val lookup: () -> UpdateAsset) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, ::latestRelease)
    private val prefs = app.getSharedPreferences("updates", 0)
    var automatic by mutableStateOf(prefs.getBoolean("automatic", true))
        private set
    var available by mutableStateOf<UpdateAsset?>(null)
        private set
    var prompt by mutableStateOf(false)
        private set
    var checking by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
    var progress by mutableStateOf<Int?>(null)
        private set
    var verified by mutableStateOf<File?>(null)
        private set
    private var transfer: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            pruneUpdateCache(File(app.cacheDir, "updates"), BuildConfig.VERSION_NAME, System.currentTimeMillis())
        }
        if (automatic) checkNow(startup = true)
    }

    fun enable(value: Boolean) {
        automatic = value
        prefs.edit { putBoolean("automatic", value) }
        if (value) checkNow()
    }

    fun checkNow(startup: Boolean = false) {
        if (checking || progress != null) return
        checking = true
        message = null
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { lookup() }
                if (result != available) verified = null
                available = result.takeIf { newerRelease(it.version, BuildConfig.VERSION_NAME) }
                if (available == null) message = "Folio is up to date"
                else if (!startup || automatic) prompt = true
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message = "Couldn’t check GitHub. Tap to retry."
            } finally {
                checking = false
            }
        }
    }

    fun dismiss() {
        transfer?.cancel()
        prompt = false
    }

    fun fetch(asset: UpdateAsset) {
        if (progress != null || available != asset) return
        message = null
        progress = 0
        transfer = viewModelScope.launch {
            try {
                verified = download(app, asset) { progress = it }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                message = "Couldn’t download or verify the update. Check your connection and free space, then retry."
            } finally {
                progress = null
            }
        }
    }
}

@Composable
internal fun rememberFolioUpdates(): FolioUpdates? =
    if (BuildConfig.APPLICATION_ID == "dev.folio.scanner") viewModel<FolioUpdates>() else null

@Composable
internal fun UpdatePrompt(updates: FolioUpdates) {
    val asset = updates.available ?: return
    if (!updates.prompt) return
    val context = LocalContext.current
    val urls = LocalUriHandler.current
    val download = updates.progress
    val ready = updates.verified
    fun install() {
        val apk = updates.verified ?: return
        if (!context.packageManager.canRequestPackageInstalls()) {
            updates.message = "Installation access is off. Allow this source to continue, or choose Later."
            return
        }
        try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", apk)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            updates.dismiss()
        } catch (_: Exception) {
            updates.message = "Android couldn’t open the installer. You can download the APK from the release notes."
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { install() }
    FolioDialog(onDismissRequest = updates::dismiss, title = { Text("Folio " + asset.version + " is available") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    download != null -> {
                        Text(if (download == 100) "Verifying update…" else "Downloading · $download%")
                        LinearProgressIndicator(progress = { download / 100f }, modifier = Modifier.fillMaxWidth())
                    }
                    ready != null -> Text("Update verified. Android may ask you to allow installs from Folio before you confirm the update.")
                    else -> Text("Download the update from GitHub (" + (asset.bytes + 999999) / 1000000 +
                        " MB). Android will ask before installing.")
                }
                updates.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = {
                    runCatching { urls.openUri("$releases/tag/v" + asset.version) }
                        .onFailure { updates.message = "Couldn’t open GitHub." }
                }) { Text("Release notes") }
            }
        },
        confirmButton = {
            if (download == null) Button(onClick = {
                when {
                    ready == null -> updates.fetch(asset)
                    context.packageManager.canRequestPackageInstalls() -> install()
                    else -> runCatching {
                        permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + context.packageName)))
                    }.onFailure { updates.message = "Enable installation access for Folio in Android settings." }
                }
            }) { Text(if (ready == null) "Download" else "Install") }
        },
        dismissButton = { TextButton(updates::dismiss) { Text(if (download == null) "Later" else "Cancel") } })
}

@Composable
internal fun UpdateSettings(updates: FolioUpdates?) {
    val urls = LocalUriHandler.current
    val colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
    ListItem(
        headlineContent = { Text(when {
            updates == null -> "Open in Google Play"
            updates.checking -> "Checking for updates…"
            else -> "Check for updates"
        }) },
        supportingContent = { Text(when {
            updates == null -> "Manage updates in the Play Store"
            updates.available != null -> "Folio " + updates.available?.version + " available"
            else -> updates.message ?: "Check the latest release on GitHub"
        }) },
        leadingContent = { Icon(Icons.Outlined.SystemUpdate, null) },
        colors = colors,
        modifier = Modifier.clickable(enabled = updates?.checking != true) {
            if (updates != null) updates.checkNow()
            else runCatching { urls.openUri("https://play.google.com/store/apps/details?id=" + BuildConfig.APPLICATION_ID) }
        }
    )
    if (updates != null) {
        ListItem(
            headlineContent = { Text("Automatic update checks") },
            supportingContent = { Text("Check GitHub when Folio starts. You choose when to download and install.") },
            trailingContent = { Switch(checked = updates.automatic, onCheckedChange = null) },
            colors = colors,
            modifier = Modifier.toggleable(updates.automatic, role = Role.Switch, onValueChange = updates::enable)
        )
    }
}
