package io.github.nanomuse.widget

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.nanomuse.account.AccountData
import io.github.nanomuse.todo.widget.TodoWidgetActions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 新桌面点击可覆盖保存状态，普通历史Intent仍按系统恢复处理。 */
@RunWith(AndroidJUnit4::class)
class WidgetLaunchInstrumentedTest {
    private val context: android.content.Context = ApplicationProvider.getApplicationContext()

    /** 每个用例独立验证，不借用前一个用例的导航。 */
    @After fun clearPending() { WidgetLinks.pending.value = null }

    @Test fun should_recognizeOnlyAnExplicitWidgetTicket_whenActivityIsRestored() {
        val restoredIntent = Intent()
        assertFalse(WidgetLinks.hasDeliveryTicket(restoredIntent))

        restoredIntent.putExtra("nm_widget_ticket", "")
        assertFalse(WidgetLinks.hasDeliveryTicket(restoredIntent))

        restoredIntent.putExtra("nm_widget_ticket", "fresh-widget-click")
        assertTrue(WidgetLinks.hasDeliveryTicket(restoredIntent))
    }

    @Test fun should_consumeOnlyCurrentTicketOnce_whenQuickWidgetIsOpened() {
        val target = WidgetTarget.MOSAIC
        val id = 85621
        val ticket = "valid-ticket"
        val prefs = WidgetLinks.prefs(context, target, id)
        prefs.edit().putString("nm_widget_ticket", ticket).commit()
        val owner = TodoWidgetActions.ownerToken(AccountData.key(context))
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("minis://views/mosaic?widget=$id&owner=$owner"))
            .putExtra("nm_widget_ticket", ticket)

        assertTrue(WidgetLinks.consume(context, intent))
        assertEquals(target, WidgetLinks.pending.value?.target)
        assertNotEquals(ticket, prefs.getString("nm_widget_ticket", null))
        assertFalse(WidgetLinks.consume(context, intent))

        val replay = Intent(Intent.ACTION_VIEW, intent.data).putExtra("nm_widget_ticket", ticket)
        assertFalse(WidgetLinks.consume(context, replay))
        prefs.edit().clear().commit()
    }

    @Test fun should_keepAcceptedClick_whenAStaleDuplicateArrives() {
        val target = WidgetTarget.MOSAIC
        val id = 85622
        val prefs = WidgetLinks.prefs(context, target, id)
        val accepted = WidgetLaunch(WidgetTarget.FOCUS, "current", emptyList())
        WidgetLinks.pending.value = accepted
        prefs.edit().putString("nm_widget_ticket", "new-ticket").commit()

        val stale = Intent(Intent.ACTION_VIEW,
            Uri.parse("minis://views/mosaic?widget=$id&owner=space&arg=CAMERA"))
            .putExtra("nm_widget_ticket", "old-ticket")

        assertFalse(WidgetLinks.consume(context, stale))
        assertEquals(accepted, WidgetLinks.pending.value)

        prefs.edit().clear().commit()
        WidgetLinks.pending.value = null
    }

    /** 账号迁移前签发的点击不清除当前空间新凭证。 */
    @Test fun should_preserveFreshTicket_whenOwnerDoesNotMatch() {
        val target = WidgetTarget.MOSAIC
        val id = 85623
        val ticket = "other-owner-ticket"
        val prefs = WidgetLinks.prefs(context, target, id)
        prefs.edit().putString("nm_widget_ticket", ticket).commit()
        val intent = Intent(Intent.ACTION_VIEW,
            Uri.parse("minis://views/mosaic?widget=$id&owner=another-owner"))
            .putExtra("nm_widget_ticket", ticket)

        assertFalse(WidgetLinks.consume(context, intent))
        assertEquals(ticket, prefs.getString("nm_widget_ticket", null))
        assertNull(WidgetLinks.pending.value)
        prefs.edit().clear().commit()
    }
}
