package io.homeassistant.companion.android.onboarding

import android.content.Context
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltTestApplication
import io.mockk.mockk
import io.mockk.verifySequence
import java.net.URI
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class ServerListAdapterTest {

    private val first = HomeAssistantInstance("First", URI.create("http://127.0.0.1:8123").toURL(), "1.0")
    private val second = HomeAssistantInstance("Second", URI.create("http://127.0.0.1:8124").toURL(), "1.0")
    private val observer = mockk<RecyclerView.AdapterDataObserver>(relaxUnitFun = true)
    private val adapter = ServerListAdapter().apply { registerAdapterDataObserver(observer) }

    @Test
    fun `Given an empty list when servers come and go then only the visible row is inserted and removed`() {
        assertEquals(3, adapter.itemCount)
        adapter.addServer(first)
        adapter.addServer(first)
        adapter.addServer(second)
        assertEquals(4, adapter.itemCount)

        adapter.removeServer(second)
        adapter.removeServer(second)
        adapter.removeServer(first)

        assertEquals(3, adapter.itemCount)
        verifySequence {
            observer.onItemRangeInserted(1, 1)
            observer.onItemRangeRemoved(1, 1)
        }
    }

    @Test
    fun `Given two servers when the first is lost then the same row opens the second server`() {
        var clicked: HomeAssistantInstance? = null
        adapter.onInstanceClicked = { clicked = it }
        adapter.addServer(first)
        adapter.addServer(second)
        val parent = FrameLayout(ApplicationProvider.getApplicationContext<Context>())
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(1))
        adapter.onBindViewHolder(holder, 1)
        holder.itemView.performClick()
        assertEquals(first, clicked)

        adapter.removeServer(first)

        assertEquals(4, adapter.itemCount)
        verifySequence {
            observer.onItemRangeInserted(1, 1)
            observer.onItemRangeChanged(1, 1, null)
        }
        adapter.onBindViewHolder(holder, 1)
        holder.itemView.performClick()
        assertEquals(second, clicked)
    }
}
