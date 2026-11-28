package com.zdtd.chat.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AccountOnboardingScreenTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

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

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.onActivity { activity ->
            assertEquals(0, checkNotNull(activity.window.decorView.findEntry()).length())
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
