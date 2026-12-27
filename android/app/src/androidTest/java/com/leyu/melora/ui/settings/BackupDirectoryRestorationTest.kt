package com.leyu.melora.ui.settings

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.leyu.melora.playback.WebDavConfig
import com.leyu.melora.playback.WebDavConfigStore
import com.leyu.melora.ui.awaitStable
import com.leyu.melora.ui.theme.MeloraTheme
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupDirectoryRestorationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun directoryResultForBothDestinationsWaitsForRestoredConnection() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "backup-picker-").toFile()
        val prefs = ConcurrentHashMap.newKeySet<String>()
        val reloading = AtomicBoolean()
        val resultSent = AtomicBoolean()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val directory = CountDownLatch(1)
        val fixture = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir() = root
            override fun getSharedPreferences(name: String, mode: Int): android.content.SharedPreferences {
                if (name == "webdav-sync" && reloading.get()) {
                    started.countDown()
                    check(release.await(15, TimeUnit.SECONDS))
                }
                return super.getSharedPreferences("${root.name}.$name".also { prefs.add(it) }, mode)
            }
            // 截止于首次请求访问目录。测试不向外部目录写入，不连接服务器。
            override fun getContentResolver(): ContentResolver {
                if (resultSent.get()) {
                    directory.countDown()
                    error("测试已收到目录请求")
                }
                return super.getContentResolver()
            }
        }
        var pending: Int? = null
        val registry = object : ActivityResultRegistry(), ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry get() = this
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                pending = requestCode
            }
        }
        val visible = mutableStateOf(true)
        try {
            WebDavConfigStore.save(fixture, WebDavConfig("https://backup.example.invalid/"))
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                if (visible.value) {
                    val activity = LocalContext.current
                    val wrapper = remember(activity) {
                        object : ContextWrapper(activity) { override fun getApplicationContext(): Context = fixture }
                    }
                    CompositionLocalProvider(
                        LocalContext provides wrapper,
                        LocalActivityResultRegistryOwner provides registry,
                    ) {
                        MeloraTheme { SettingsPageContent(SettingsSubPage.Sync, onBack = {}) }
                    }
                }
            }
            val entry = hasText("备份") and hasClickAction()
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(entry)
            val backup = compose.onNode(entry)
            compose.waitUntil(5_000) { runCatching { backup.assertIsEnabled() }.isSuccess }
            backup.performClick()
            val both = compose.onNode(hasText("备份至本地与网络") and hasClickAction())
            compose.awaitStable(both)
            both.assertIsEnabled().performClick()
            compose.waitUntil(5_000) { compose.runOnIdle { pending != null } }
            reloading.set(true)
            restoration.emulateSavedInstanceStateRestore()
            assertTrue(started.await(5, TimeUnit.SECONDS))
            compose.runOnIdle {
                resultSent.set(true)
                val result = Intent().setData(Uri.parse("content://fixture.invalid/tree/test"))
                check(registry.dispatchResult(checkNotNull(pending), Activity.RESULT_OK, result))
            }
            compose.waitForIdle()
            assertFalse("尚未读回网络配置，不能先提交单份目录", directory.await(300, TimeUnit.MILLISECONDS))
            release.countDown()
            // IO 完成还要回到 Compose 调度器设置 ready，不能阻塞测试时钟。
            compose.waitUntil(5_000) { directory.count == 0L }
        } finally {
            release.countDown()
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            prefs.forEach { base.deleteSharedPreferences(it) }
            root.deleteRecursively()
        }
    }
}
