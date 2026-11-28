package com.uacspoofer.mobile.ui.shell

import android.annotation.SuppressLint
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.NetworkPing
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.uacspoofer.mobile.engine.EngineMode
import com.uacspoofer.mobile.engine.wireguard.WgProbe
import com.uacspoofer.mobile.engine.wireguard.WgResult
import com.uacspoofer.mobile.engine.wireguard.WgSource
import com.uacspoofer.mobile.engine.wireguard.WgTunnelStore
import com.uacspoofer.mobile.engine.wireguard.Windscribe
import com.uacspoofer.mobile.engine.wireguard.WsPreset
import com.uacspoofer.mobile.engine.wireguard.WsSettingsStore
import com.uacspoofer.mobile.simorgh.SelectionActions
import com.uacspoofer.mobile.simorgh.Target
import com.uacspoofer.mobile.simorgh.countryName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class WsWeb { NONE, LOGIN, GENERATOR }

/**
 * Windscribe engine: sign in on Windscribe's own page inside the app, generate WireGuard configs
 * for the free locations in the same page (each download is imported), anti-censorship
 * settings, and the imported locations with real handshake pings.
 */
@Composable
internal fun WindscribePage(onBack: () -> Unit, onConnect: () -> Unit, onProton: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { WgTunnelStore.get(context) }
    val library by store.library.collectAsStateWithLifecycle()
    var settings by remember { mutableStateOf(WsSettingsStore.get(context)) }
    var web by remember { mutableStateOf(WsWeb.NONE) }
    var message by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    fun save(next: com.uacspoofer.mobile.engine.wireguard.WsSettings) { settings = next; WsSettingsStore.save(context, next) }

    fun importConf(text: String, fileName: String?) {
        scope.launch {
            message = runCatching {
                val n = withContext(Dispatchers.IO) { store.importText(text, WgSource.WINDSCRIBE, Windscribe.nameFromFile(fileName)).size }
                if (n > 0) "$n مکان Windscribe اضافه شد" else "فایل کانفیگ WireGuard نبود"
            }.getOrElse { it.message ?: "کانفیگ خوانده نشد" }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        uris.take(50).forEach { uri ->
            val name = runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
            val text = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes().take(256 * 1024).toByteArray().decodeToString() } }.getOrNull()
            if (text != null) importConf(text, name)
        }
    }
    val tunnels = library.tunnels.filter { it.source == WgSource.WINDSCRIBE }

    Box(Modifier.fillMaxSize()) {
        SubPage(title = "Windscribe", onBack = onBack, subtitle = "حساب رایگان خودتان · ۱۰ گیگ در ماه") {
            item(key = "account") {
                SGroup("حساب") {
                    SRow(
                        Icons.Outlined.AccountCircle,
                        if (settings.signedIn) "وارد شده" else "ورود با نام کاربری و رمز Windscribe",
                        if (settings.signedIn) settings.usage.ifBlank { "حجم باقی‌مانده را صفحه‌ی حساب Windscribe نشان می‌دهد" }
                        else "روی صفحه‌ی خود Windscribe وارد می‌شوید؛ برنامه رمز را نمی‌بیند و ذخیره نمی‌کند",
                        onClick = { web = WsWeb.LOGIN },
                    )
                    if (settings.signedIn) {
                        RowDivider()
                        SRow(Icons.Outlined.VpnKey, "ساخت کانفیگ برای مکان‌های رایگان", "در صفحه‌ی WireGuard Windscribe مکان را انتخاب و «Download» را بزنید؛ خودکار اضافه می‌شود") { web = WsWeb.GENERATOR }
                        RowDivider()
                        SRow(Icons.Outlined.Delete, "خروج از حساب", null, tint = LocalSx.current.bad) {
                            runCatching { Windscribe.HOSTS.forEach { h -> clearCookies(h) } }
                            save(settings.copy(signedIn = false, usage = ""))
                        }
                    }
                }
            }
            item(key = "tweaks") {
                SGroup("ضد سانسور", footer = "مسیریابی سرور: خودکار. «J - Iran Junk Packets» قبل از دست‌دادن WireGuard چند بسته‌ی تصادفی می‌فرستد (مثل AmneziaWG)؛ سرورهای Windscribe آن‌ها را نادیده می‌گیرند.") {
                    SToggleRow(Icons.Outlined.Tune, "Protocol Tweaks", if (settings.protocolTweaks) "فعال" else "غیرفعال", settings.protocolTweaks) { save(settings.copy(protocolTweaks = it)) }
                    if (settings.protocolTweaks) {
                        WsPreset.entries.forEach { p ->
                            SRadioRow(p.label, if (p == WsPreset.IRAN_JUNK) "Jc=4 · Jmin=40 · Jmax=70" else null, settings.preset == p) { save(settings.copy(preset = p)) }
                        }
                    }
                    RowDivider()
                    SRow(Icons.Outlined.Public, "Server Routing", "خودکار", trailing = { STag("Auto") })
                }
            }
            item(key = "loc-head") {
                SectionTitle("مکان‌ها (${tunnels.size})") {
                    SChip(if (testing) "در حال پینگ…" else "پینگ", icon = Icons.Outlined.NetworkPing) {
                        if (testing || tunnels.isEmpty()) return@SChip
                        testing = true
                        scope.launch {
                            runCatching {
                                WgProbe.measureAll(context, tunnels.take(20)) { o ->
                                    runCatching { store.recordResult(o.tunnelId, WgResult(o.latencyMs != null, o.latencyMs, System.currentTimeMillis(), o.error)) }
                                }
                            }
                            testing = false
                        }
                    }
                }
            }
            if (tunnels.isEmpty()) item(key = "empty") {
                SNote("هنوز مکانی نیست. وارد شوید و برای مکان‌های رایگان کانفیگ WireGuard بسازید، یا فایل‌های .conf ساخته‌شده را وارد کنید.")
            }
            items(tunnels, key = { it.id }) { t ->
                val result = library.results[t.id]
                val selected = library.selectedId == t.id
                Row(
                    Modifier.fillMaxWidth().sxCard(LocalSx.current, highlight = selected)
                        .sxClick { SelectionActions.apply(context, Target(EngineMode.WIREGUARD, t.countryCode.orEmpty(), t.id), onConnect) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlagBox(t.countryCode, 26.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        SText(countryName(t.countryCode).ifEmpty { t.name }, size = 15.sp, maxLines = 1)
                        SText(t.name, size = 12.sp, color = LocalSx.current.textDim, maxLines = 1)
                    }
                    PingPill(result?.latencyMs, measuring = testing && result == null, failed = result != null && !result.ok)
                    Icon(
                        Icons.Outlined.Delete, "حذف", tint = LocalSx.current.textFaint,
                        modifier = Modifier.padding(start = 6.dp).sxClick { store.delete(setOf(t.id)) }.padding(6.dp),
                    )
                }
            }
            item(key = "file") {
                SGroup {
                    SRow(Icons.Outlined.Description, "وارد کردن فایل .conf Windscribe", "فایل‌هایی که قبلاً ساخته‌اید") {
                        runCatching { picker.launch(arrayOf("*/*")) }
                    }
                    RowDivider()
                    SRow(Icons.Outlined.AccountCircle, "Proton VPN", "حساب رایگان Proton خودتان", onClick = onProton)
                }
            }
            message?.let { m -> item(key = "msg") { SNote(m) } }
        }
        if (web != WsWeb.NONE) {
            Box(Modifier.fillMaxSize().zIndex(10f).background(LocalSx.current.bgTop)) {
                Column(Modifier.fillMaxSize()) {
                    PageHeader(if (web == WsWeb.LOGIN) "ورود به Windscribe" else "ساخت کانفیگ WireGuard", onBack = { web = WsWeb.NONE })
                    WindscribeWeb(
                        startUrl = if (web == WsWeb.LOGIN) Windscribe.LOGIN_URL else Windscribe.CONFIG_GENERATOR_URL,
                        onSignedIn = { usage ->
                            val next = settings.copy(signedIn = true, usage = usage ?: settings.usage)
                            if (next != settings) save(next)
                            if (web == WsWeb.LOGIN) { web = WsWeb.NONE; message = "ورود انجام شد" }
                        },
                        onConf = { text, name -> importConf(text, name) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private fun clearCookies(host: String) {
    val cm = CookieManager.getInstance()
    val raw = cm.getCookie("https://$host").orEmpty()
    raw.split(';').map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }.forEach { name ->
        cm.setCookie("https://$host", "$name=; Max-Age=0; Path=/")
        cm.setCookie("https://$host", "$name=; Max-Age=0; Path=/; Domain=.$host")
    }
    cm.flush()
}

/** Bridge for downloads the page builds in memory (blob: URLs). */
private class ConfBridge(private val onConf: (String, String?) -> Unit) {
    @JavascriptInterface
    fun conf(text: String, name: String?) { if (text.contains("[Interface]")) onConf(text, name) }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun WindscribeWeb(startUrl: String, onSignedIn: (String?) -> Unit, onConf: (String, String?) -> Unit, modifier: Modifier) {
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    AndroidView(
        modifier = modifier.fillMaxWidth(),
        factory = { ctx ->
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                CookieManager.getInstance().setAcceptCookie(true)
                addJavascriptInterface(ConfBridge { t, n -> main.post { onConf(t, n) } }, "BlackdeyConf")
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val host = request.url.host?.lowercase().orEmpty()
                        return request.url.scheme?.lowercase() != "https" || Windscribe.HOSTS.none { host == it || host.endsWith(".$it") }
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        runCatching { CookieManager.getInstance().flush() }
                        val path = runCatching { Uri.parse(url).path }.getOrNull().orEmpty()
                        if (path.startsWith("/myaccount") || path.startsWith("/getconfig")) {
                            view.evaluateJavascript("(document.body&&document.body.innerText||'').slice(0,20000)") { raw ->
                                val text = runCatching { org.json.JSONTokener(raw).nextValue() as? String }.getOrNull().orEmpty()
                                onSignedIn(Windscribe.usageFromPage(text))
                            }
                        }
                        // Catch configs the page saves through a temporary <a download> link.
                        view.evaluateJavascript(
                            """(function(){if(window.__bdHook)return;window.__bdHook=1;
                            var o=URL.createObjectURL;URL.createObjectURL=function(b){try{if(b&&b.text)b.text().then(function(t){BlackdeyConf.conf(t,null)})}catch(e){}return o.apply(URL,arguments)};})()""",
                            null,
                        )
                    }
                }
                setDownloadListener { url, _, disposition, _, _ ->
                    val name = disposition?.substringAfter("filename=", "")?.trim('"', ' ', ';')?.takeIf { it.isNotBlank() }
                    when {
                        url.startsWith("data:") -> runCatching {
                            val body = url.substringAfter(',')
                            val text = if (url.substringBefore(',').contains(";base64")) String(android.util.Base64.decode(body, 0)) else Uri.decode(body)
                            onConf(text, name)
                        }
                        url.startsWith("https://") -> Thread {
                            runCatching {
                                val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                                c.setRequestProperty("Cookie", CookieManager.getInstance().getCookie(url).orEmpty())
                                c.connectTimeout = 15_000; c.readTimeout = 15_000
                                val text = c.inputStream.use { it.readBytes().take(256 * 1024).toByteArray().decodeToString() }
                                main.post { onConf(text, name) }
                            }
                        }.start()
                    }
                }
                loadUrl(startUrl)
            }
        },
        onRelease = { v -> runCatching { v.stopLoading(); v.destroy() } },
    )
}
