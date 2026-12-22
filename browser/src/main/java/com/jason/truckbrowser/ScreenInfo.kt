package com.jason.truckbrowser

import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.view.Display
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** What the current screen and phone say about protected video, for the Screen check page. */
object ScreenInfo {
    private val WIDEVINE: UUID = UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed")

    fun json(context: Context, display: Display?): String {
        val rows = JSONArray()
        fun row(name: String, value: String) = rows.put(JSONArray().put(name).put(value))

        if (display != null) {
            val m = context.resources.displayMetrics
            row("Screen", "${display.name} (#${display.displayId}), ${m.widthPixels}x${m.heightPixels}")
            row("Secure screen", yesNo(display.flags and Display.FLAG_SECURE != 0))
            row("Protected buffers", yesNo(display.flags and Display.FLAG_SUPPORTS_PROTECTED_BUFFERS != 0))
        }
        runCatching {
            MediaDrm(WIDEVINE).use { drm ->
                row("Phone Widevine level", drm.getPropertyString("securityLevel"))
                row("HDCP connected / max", "${hdcp(drm.connectedHdcpLevel)} / ${hdcp(drm.maxHdcpLevel)}")
            }
        }.onFailure { row("Phone Widevine level", "not available (${it.javaClass.simpleName})") }
        row("Browser engine", WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } ?: "none")
        row("Android Auto", version(context, "com.google.android.projection.gearhead"))
        row("Phone", "${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        return JSONObject().put("rows", rows).toString()
    }

    private fun yesNo(b: Boolean) = if (b) "yes" else "no"

    private fun version(context: Context, pkg: String): String =
        runCatching { context.packageManager.getPackageInfo(pkg, 0).versionName }.getOrNull() ?: "not found"

    private fun hdcp(level: Int): String = when (level) {
        MediaDrm.HDCP_NONE -> "none"
        MediaDrm.HDCP_V1 -> "1.x"
        MediaDrm.HDCP_V2 -> "2.0"
        MediaDrm.HDCP_V2_1 -> "2.1"
        MediaDrm.HDCP_V2_2 -> "2.2"
        MediaDrm.HDCP_V2_3 -> "2.3"
        MediaDrm.HDCP_NO_DIGITAL_OUTPUT -> "built-in screen only"
        else -> "unknown"
    }
}
