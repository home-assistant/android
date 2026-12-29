package io.homeassistant.companion.android.common.compose.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.v2.createComposeRule
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class HAThemeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `Given light theme when rendering content then the primary content colors are provided`() {
        assertThemeContentColors(darkTheme = false, expectedColor = LightHAColorScheme.colorTextPrimary)
    }

    @Test
    fun `Given dark theme when rendering content then the primary content colors are provided`() {
        assertThemeContentColors(darkTheme = true, expectedColor = DarkHAColorScheme.colorTextPrimary)
    }

    private fun assertThemeContentColors(darkTheme: Boolean, expectedColor: Color) {
        var actualColor = Color.Unspecified
        lateinit var actualScheme: ColorScheme
        composeRule.setContent {
            HATheme(darkTheme = darkTheme) {
                actualColor = LocalContentColor.current
                actualScheme = MaterialTheme.colorScheme
            }
        }
        composeRule.waitForIdle()
        assertEquals("LocalContentColor", expectedColor, actualColor)
        assertEquals("onSurface", expectedColor, actualScheme.onSurface)
        assertEquals("onBackground", expectedColor, actualScheme.onBackground)
    }
}
