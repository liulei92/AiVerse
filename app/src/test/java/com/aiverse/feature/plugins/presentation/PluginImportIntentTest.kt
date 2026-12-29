package com.aiverse.feature.plugins.presentation

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class PluginImportIntentTest {

    @Test
    fun parsesPluginDeepLink() {
        val intent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("aiverse://plugin?url=https%3A%2F%2Fexample.com%2Fdemo.zip")
        )

        assertEquals(
            PluginImportRequest.Url("https://example.com/demo.zip"),
            parsePluginImportRequest(intent)
        )
    }

    @Test
    fun parsesPluginDirectLinkOpenedFromOtherApp() {
        val url = "https://example.com/releases/demo_1.0.0.zip?download=1"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))

        assertEquals(PluginImportRequest.Url(url), parsePluginImportRequest(intent))
    }

    @Test
    fun parsesPluginDirectLinkWithHttpScheme() {
        val url = "http://192.168.1.10:8080/plugins/demo.zip"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))

        assertEquals(PluginImportRequest.Url(url), parsePluginImportRequest(intent))
    }

    @Test
    fun parsesZipOpenedFromFileManager() {
        val uri = Uri.parse("content://downloads/all_downloads/42")
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/zip")

        assertEquals(PluginImportRequest.File(uri), parsePluginImportRequest(intent))
    }

    @Test
    fun parsesZipSharedThroughExtraStream() {
        val uri = Uri.parse("content://com.example.provider/plugin.zip")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
        }

        assertEquals(PluginImportRequest.File(uri), parsePluginImportRequest(intent))
    }

    @Test
    fun fallsBackToClipDataWhenSenderOmitsExtraStream() {
        val uri = Uri.parse("content://com.example.provider/plugin.zip")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            clipData = ClipData.newRawUri("plugin", uri)
        }

        assertEquals(PluginImportRequest.File(uri), parsePluginImportRequest(intent))
    }

    @Test
    fun ignoresUnrelatedIntents() {
        assertNull(parsePluginImportRequest(Intent(Intent.ACTION_MAIN)))
        assertNull(
            parsePluginImportRequest(
                Intent(Intent.ACTION_VIEW, Uri.parse("aiverse://auth/confirmed"))
            )
        )
    }
}
