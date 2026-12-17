package io.homeassistant.companion.android.util

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class ViewExtensionsTest {

    @Test
    fun `Given a focused text field when ending text input then it loses the focus and can take it again`() {
        val content = contentOfNewActivity()
        val textField = EditText(content.context).focusedIn(content)

        content.endTextInput()

        assertFalse(textField.hasFocus())
        assertTrue(textField.requestFocus())
    }

    @Test
    fun `Given a focused view that is not a text field when ending text input then it keeps the focus`() {
        val content = contentOfNewActivity()
        val view = View(content.context).apply { isFocusableInTouchMode = true }.focusedIn(content)

        content.endTextInput()

        assertTrue(view.hasFocus())
    }

    private fun contentOfNewActivity(): ViewGroup = Robolectric.buildActivity(Activity::class.java).setup().get().findViewById(android.R.id.content)

    private fun <T : View> T.focusedIn(parent: ViewGroup): T = apply {
        parent.addView(this)
        shadowOf(Looper.getMainLooper()).idle()
        check(requestFocus()) { "The view could not take the focus" }
    }
}
