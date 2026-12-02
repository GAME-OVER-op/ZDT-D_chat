package com.zdtd.chat.ui

import android.app.Application
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import com.zdtd.chat.store.AccountIdentity
import com.zdtd.chat.ui.theme.ZDTChatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AccountOnboardingScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun darkWelcomeExplainsBothPathsWithoutCreatingAnAccount() {
        compose.setContent { ZDTChatTheme(dark = true) { AccountOnboardingScreen(onReady = {}) } }
        compose.onNodeWithText("ZDT Чат").assertIsDisplayed()
        compose.onNodeWithText("Без номера телефона").assertIsDisplayed()
        compose.onNodeWithText("Создать новый аккаунт").assertIsDisplayed()
        compose.runOnIdle { assertFalse(AccountIdentity(compose.activity).exists()) }
        compose.onNodeWithText("Восстановить по 12 словам").performClick()
        compose.onNodeWithText("Фраза восстановления").assertIsDisplayed()
        compose.onNodeWithContentDescription("Назад").performClick()
        compose.onNodeWithText("ZDT Чат").assertIsDisplayed()
        compose.runOnIdle { assertFalse(AccountIdentity(compose.activity).exists()) }
    }

    @Test
    fun lightWelcomeCreatesAnAccountOnlyAfterExplicitAction() {
        val ready = AtomicBoolean()
        compose.setContent { ZDTChatTheme(dark = false) { AccountOnboardingScreen(onReady = { ready.set(true) }) } }
        compose.onNodeWithText("Создать новый аккаунт").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { ready.get() }
        compose.runOnIdle { assertTrue(AccountIdentity(compose.activity).exists()) }
    }

    @Test
    fun largeTextKeepsBothChoicesReachableWhenSecureInputIsUnavailable() {
        var created = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                Box(Modifier.widthIn(max = 320.dp)) {
                    ZDTChatTheme(dark = false) {
                        AccountWelcome(creating = false, canRestore = false, onCreate = { created = true },
                            onRestore = { error("Защищённый ввод недоступен") }, status = {})
                    }
                }
            }
        }

        compose.onNodeWithText("Восстановление недоступно на этом устройстве: нет защищённого ввода.")
            .performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("welcome-restore").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithTag("welcome-create").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(created) }
    }

    @Test
    fun inputIsProtectedByWindowAndClearedOnPause() {
        val show = mutableStateOf(true)
        compose.setContent { if (show.value) AccountOnboardingScreen(onReady = {}) }
        compose.onNodeWithText("Восстановить по 12 словам").performClick()

        compose.runOnIdle {
            val window = compose.activity.window
            assertNotEquals(0, window.attributes.flags and FLAG_SECURE)
            val field = checkNotNull(window.decorView.findEntry())
            assertFalse(field.isSaveEnabled)
            assertFalse(field.isSaveFromParentEnabled)
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, field.importantForAutofill)
            assertNotEquals(0, field.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
            field.setText("test only")
            field.selectAll()
            assertFalse(field.onTextContextMenuItem(android.R.id.copy))
            assertFalse(field.onTextContextMenuItem(android.R.id.cut))
            assertFalse(field.onTextContextMenuItem(android.R.id.paste))
        }
        compose.onNodeWithText("Показать введённые слова").performClick()
        compose.runOnIdle {
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, checkNotNull(compose.activity.window.decorView.findEntry()).importantForAccessibility)
        }

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.onActivity { activity ->
            val field = checkNotNull(activity.window.decorView.findEntry())
            assertEquals(0, field.length())
            assertTrue(field.transformationMethod is PasswordTransformationMethod)
            assertNotEquals(0, activity.window.attributes.flags and FLAG_SECURE)
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.runOnIdle { show.value = false }
        compose.runOnIdle { assertEquals(0, compose.activity.window.attributes.flags and FLAG_SECURE) }
    }

    @Test
    fun leavingDoesNotClearASecureFlagAlreadySetByTheHost() {
        compose.activityRule.scenario.onActivity { it.window.addFlags(FLAG_SECURE) }
        val show = mutableStateOf(true)
        compose.setContent { if (show.value) AccountOnboardingScreen(onReady = {}) }
        compose.runOnIdle { show.value = false }
        compose.runOnIdle { assertNotEquals(0, compose.activity.window.attributes.flags and FLAG_SECURE) }
    }

    private fun View.findEntry(): EditText? {
        if (this is EditText) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) getChildAt(index).findEntry()?.let { return it }
        }
        return null
    }
}
