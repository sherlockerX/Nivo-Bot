package io.github.nanomuse.net

import android.security.NetworkSecurityPolicy
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.security.cert.Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 读取设备实际生效的网络策略和信任锚，防止副屏兼容修复改变原有网络边界。 */
@RunWith(AndroidJUnit4::class)
class NetworkSecurityPolicyInstrumentedTest {
    /** 测试只允许运行于隔离安装，不访问网络、不安装证书、不修改设备信任库。 */
    @Before
    fun requireIsolatedInstallation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Only the isolated test installation is allowed", context.packageName.endsWith(".uitest"))
    }

    /** 原配置允许自定义HTTP端点，移除冗余域规则后本地和普通域名均应保持一致。 */
    @Test
    fun should_preserveCleartextPolicy_when_readingEffectivePlatformPolicy() {
        val policy = NetworkSecurityPolicy.getInstance()
        assertTrue("The existing global cleartext policy must remain enabled", policy.isCleartextTrafficPermitted)
        listOf("localhost", "127.0.0.1", "192.168.1.10", "example.com").forEach { hostname ->
            assertTrue("The existing cleartext policy changed for $hostname", policy.isCleartextTrafficPermitted(hostname))
        }
    }

    /** 默认TLS信任锚必须与设备已启用的系统证书完全一致，不增加用户或测试证书。 */
    @Test
    fun should_trustOnlySystemAnchors_when_loadingDefaultTlsTrustManager() {
        val store = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
        val aliases = store.aliases()
        val systemAnchors = mutableSetOf<String>()
        while (aliases.hasMoreElements()) {
            val alias = aliases.nextElement()
            if (alias.startsWith("system:")) {
                store.getCertificate(alias)?.let { systemAnchors.add(encodedCertificate(it)) }
            }
        }
        assertTrue("The device must expose enabled system trust anchors", systemAnchors.isNotEmpty())

        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        val manager = factory.trustManagers.filterIsInstance<X509TrustManager>().single()
        val appAnchors = manager.acceptedIssuers.map(::encodedCertificate).toSet()
        assertEquals("The app must retain exactly the system trust anchors", systemAnchors, appAnchors)
    }

    /** 使用完整DER编码比较证书，避免名称相同但密钥不同的证书被误判相等。 */
    private fun encodedCertificate(certificate: Certificate): String =
        Base64.encodeToString(certificate.encoded, Base64.NO_WRAP)
}
