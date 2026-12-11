package com.aiverse.feature.plugins.presentation

import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.aiverse.R
import com.aiverse.core.theme.Spacing
import com.aiverse.core.ui.AdaptiveModalBottomSheet

/** 站点证书里登录页会展示的字段，全部取自叶子证书本身。 */
internal data class SiteCertificateInfo(
    val commonName: String,
    val organization: String,
    val organizationalUnit: String,
    val issuerCommonName: String,
    val issuerOrganization: String,
    val issuedAt: String,
    val expiresAt: String,
    val certificateFingerprint: String,
    val publicKeyFingerprint: String,
    val chainLength: Int
)

/** 证书面板的三种状态。 */
internal sealed interface SiteCertificateState {
    data object Loading : SiteCertificateState
    data class Loaded(val info: SiteCertificateInfo) : SiteCertificateState
    data class Failed(val message: String?) : SiteCertificateState
}

/**
 * 独立拉一次 TLS 握手取证书链。
 *
 * WebView 不把成功加载时的证书交给调用方（`onReceivedSslError` 只在出错时给），
 * 所以想看 CN / 有效期 / SHA-256 指纹只能自己连一次 443。握手只取证书，不发起任何 HTTP 请求。
 */
internal object SiteCertificateProbe {

    private const val HTTPS_PORT = 443
    private const val TIMEOUT_MS = 8000
    private val DATE_FORMAT = "yyyy年M月d日 HH:mm"

    suspend fun fetch(host: String): SiteCertificateInfo = withContext(Dispatchers.IO) {
        val context = SSLContext.getInstance("TLS")
        context.init(null, null, null)
        (context.socketFactory.createSocket() as SSLSocket).use { socket ->
            socket.connect(InetSocketAddress(host, HTTPS_PORT), TIMEOUT_MS)
            socket.soTimeout = TIMEOUT_MS
            // 共享 IP 的站点要靠 SNI 才发对证书，否则拿到的可能是默认站点的证书；
            // 纯 IP 主机没有 SNI，SNIHostName 会抛异常，这里跳过而不是让整个读取失败。
            val sni = runCatching { SNIHostName(host) }.getOrNull()
            socket.sslParameters = socket.sslParameters.apply {
                if (sni != null) serverNames = listOf(sni)
            }
            socket.startHandshake()
            val chain = socket.session.peerCertificates
            val leaf = chain.firstOrNull() as? X509Certificate
                ?: error("no X.509 certificate from $host")
            leaf.toInfo(chain.size)
        }
    }

    private fun X509Certificate.toInfo(chainLength: Int): SiteCertificateInfo {
        val subject = subjectX500Principal.name
        val issuer = issuerX500Principal.name
        val formatter = SimpleDateFormat(DATE_FORMAT, Locale.getDefault())
        return SiteCertificateInfo(
            commonName = dnValue(subject, "CN").orDash(),
            organization = dnValue(subject, "O").orDash(),
            organizationalUnit = dnValue(subject, "OU").orDash(),
            issuerCommonName = dnValue(issuer, "CN").orDash(),
            issuerOrganization = dnValue(issuer, "O").orDash(),
            issuedAt = formatter.format(notBefore),
            expiresAt = formatter.format(notAfter),
            certificateFingerprint = sha256Hex(encoded),
            publicKeyFingerprint = sha256Hex(publicKey.encoded),
            chainLength = chainLength
        )
    }

    /** 从 `CN=x,O=y` 里取某个键；DN 里的逗号可能被反斜杠转义，按转义规则切。 */
    private fun dnValue(dn: String, key: String): String? =
        Regex("(?:^|,)\\s*${Regex.escape(key)}=((?:[^,\\\\]|\\\\.)*)")
            .find(dn)
            ?.groupValues
            ?.get(1)
            ?.replace("\\,", ",")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }

    private fun String?.orDash(): String = this ?: "—"
}

/** 站点信息面板：地址 + 是否 HTTPS，两个入口进证书 / Cookie。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SiteInfoSheet(
    domain: String,
    secure: Boolean,
    onViewCertificate: () -> Unit,
    onViewCookies: () -> Unit,
    onDismiss: () -> Unit
) {
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        // 默认的 half-expanded 会把底部按钮挡在屏幕外，这三个面板一律直接展开。
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.lg)
        ) {
            Text(
                text = domain.ifBlank { "—" },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = stringResource(
                    if (secure) R.string.plugin_webview_login_site_secure else R.string.plugin_webview_login_site_insecure
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (secure) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = Spacing.xs)
            )
            Spacer(modifier = Modifier.height(Spacing.md))
            HorizontalDivider()
            SiteInfoAction(
                title = stringResource(R.string.plugin_webview_login_view_certificate),
                enabled = secure,
                onClick = onViewCertificate
            )
            HorizontalDivider()
            SiteInfoAction(
                title = stringResource(R.string.plugin_webview_login_view_cookies),
                enabled = true,
                onClick = onViewCookies
            )
            HorizontalDivider()
        }
    }
}

/** 站点信息面板里的一行入口；HTTP 页面没有证书可看，置灰但仍可进并给出说明。 */
@Composable
private fun SiteInfoAction(
    title: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = Spacing.xs)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** 证书面板：点空白 / 下滑关闭，字段只读。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SiteCertificateSheet(
    state: SiteCertificateState,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        // 默认的 half-expanded 会把底部按钮挡在屏幕外，这三个面板一律直接展开。
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.lg)
        ) {
            Text(
                text = stringResource(R.string.plugin_webview_login_certificate_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            when (state) {
                SiteCertificateState.Loading -> Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = Spacing.xl),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(Spacing.xl))
                }

                is SiteCertificateState.Failed -> Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = state.message
                            ?: stringResource(R.string.plugin_webview_login_certificate_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = Spacing.md)
                    )
                    TextButton(onClick = onRetry) {
                        Text(stringResource(R.string.plugin_webview_login_certificate_retry))
                    }
                }

                is SiteCertificateState.Loaded -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(top = Spacing.sm)
                ) {
                    val info = state.info
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_common_name),
                        value = info.commonName
                    )
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_organization),
                        value = info.organization
                    )
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_org_unit),
                        value = info.organizationalUnit
                    )
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_issuer),
                        value = info.issuerCommonName
                    )
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_issuer_org),
                        value = info.issuerOrganization
                    )
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_issued_at),
                        value = info.issuedAt
                    )
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_expires_at),
                        value = info.expiresAt
                    )
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_fingerprint),
                        value = info.certificateFingerprint,
                        monospace = true
                    )
                    CertificateField(
                        label = stringResource(R.string.plugin_webview_login_certificate_public_key),
                        value = info.publicKeyFingerprint,
                        monospace = true
                    )
                }
            }
        }
    }
}

@Composable
private fun CertificateField(
    label: String,
    value: String,
    monospace: Boolean = false
) {
    Column(modifier = Modifier.padding(vertical = Spacing.sm)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = if (monospace) FontFamily.Monospace else null,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = Spacing.xs)
        )
    }
}

/**
 * Cookie 面板：点空白关闭，底部左「删除」、右「复制」，中间「取消」。
 * Cookie 串是明文（含 HttpOnly），只在内存里展示，不落盘、不写日志。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SiteCookiesSheet(
    cookie: String,
    onDelete: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    AdaptiveModalBottomSheet(
        onDismissRequest = onDismiss,
        // 默认的 half-expanded 会把底部按钮挡在屏幕外，这三个面板一律直接展开。
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.lg)
                .padding(bottom = Spacing.lg)
        ) {
            Text(
                text = stringResource(R.string.plugin_webview_login_cookies_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = cookie.ifBlank { stringResource(R.string.plugin_webview_login_cookies_empty) },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = if (cookie.isBlank()) null else FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.md)
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState())
            )
            HorizontalDivider(modifier = Modifier.padding(top = Spacing.md))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDelete, enabled = cookie.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.plugin_webview_login_cookies_delete),
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.plugin_webview_login_cookies_cancel))
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = onCopy, enabled = cookie.isNotBlank()) {
                    Text(stringResource(R.string.plugin_webview_login_cookies_copy))
                }
            }
        }
    }
}
