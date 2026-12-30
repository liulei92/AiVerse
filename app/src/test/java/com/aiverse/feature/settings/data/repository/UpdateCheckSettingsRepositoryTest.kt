package com.aiverse.feature.settings.data.repository

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, application = Application::class)
class UpdateCheckSettingsRepositoryTest {
    private val appContext: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        appContext.getSharedPreferences("update_check_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun repositoryFor(packageName: String): UpdateCheckSettingsRepository {
        val context = object : ContextWrapper(appContext) {
            override fun getPackageName(): String = packageName
        }
        return UpdateCheckSettingsRepository(context)
    }

    @Test
    fun autoCheckEnabled_defaultsToTrueOnlyForOfficialRelease() {
        assertTrue(repositoryFor("com.aiverse").autoCheckEnabled)
        assertFalse(repositoryFor("com.aiverse.beta").autoCheckEnabled)
        assertFalse(repositoryFor("com.aiverse.debug").autoCheckEnabled)
    }

    @Test
    fun autoCheckEnabled_explicitFalsePersistsInOfficialRelease() {
        repositoryFor("com.aiverse").autoCheckEnabled = false
        assertFalse(repositoryFor("com.aiverse").autoCheckEnabled)
    }

    @Test
    fun autoCheckEnabled_explicitTruePersistsInBeta() {
        repositoryFor("com.aiverse.beta").autoCheckEnabled = true
        assertTrue(repositoryFor("com.aiverse.beta").autoCheckEnabled)
    }
}
