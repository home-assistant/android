package io.homeassistant.companion.android.widgets.template

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.os.BundleCompat
import androidx.core.text.HtmlCompat
import com.google.android.material.color.DynamicColors
import dagger.hilt.android.AndroidEntryPoint
import io.homeassistant.companion.android.R
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.FailFast
import io.homeassistant.companion.android.database.widget.TemplateWidgetDao
import io.homeassistant.companion.android.database.widget.TemplateWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetBackgroundType
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.launch.intentLaunchWithNavigateTo
import io.homeassistant.companion.android.util.getAttribute
import io.homeassistant.companion.android.widgets.ACTION_APPWIDGET_CREATED
import io.homeassistant.companion.android.widgets.BaseWidgetProvider.Companion.UPDATE_WIDGETS
import io.homeassistant.companion.android.widgets.EXTRA_WIDGET_ENTITY
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import timber.log.Timber

/** The [template] a widget follows the updates of, and the [job] following them. */
private data class TemplateSubscription(val template: String, val job: Job)

@AndroidEntryPoint
class TemplateWidget : AppWidgetProvider() {
    companion object {
        const val UPDATE_VIEW =
            "io.homeassistant.companion.android.widgets.template.TemplateWidget.UPDATE_VIEW"
        private var widgetScope: CoroutineScope = newCoroutineScopeProvider()
        private val widgetSubscriptions = ConcurrentHashMap<Int, TemplateSubscription>()

        private fun newCoroutineScopeProvider(): CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    }

    @Inject
    lateinit var serverManager: ServerManager

    @Inject
    lateinit var templateWidgetDao: TemplateWidgetDao

    private var lastIntent = ""

    init {
        setupWidgetScope()
    }

    private fun setupWidgetScope() {
        if (!widgetScope.isActive) {
            widgetScope = newCoroutineScopeProvider()
        }
    }

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // There may be multiple widgets active, so update all of them
        for (appWidgetId in appWidgetIds) {
            widgetScope.launch {
                val views = getWidgetRemoteViews(context, appWidgetId)
                appWidgetManager.updateAppWidget(appWidgetId, views)
            }
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        // When the user deletes the widget, delete the preference associated with it.
        widgetScope.launch {
            templateWidgetDao.deleteAll(appWidgetIds)
            appWidgetIds.forEach {
                widgetSubscriptions.remove(it)?.job?.cancel()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        lastIntent = intent.action.toString()
        val appWidgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, -1)

        super.onReceive(context, intent)

        setupWidgetScope()

        when (lastIntent) {
            UPDATE_VIEW -> widgetScope.launch { updateView(context, appWidgetId) }
            UPDATE_WIDGETS, Intent.ACTION_SCREEN_ON -> widgetScope.launch { onScreenOn(context) }
            Intent.ACTION_SCREEN_OFF -> onScreenOff()
            ACTION_APPWIDGET_CREATED -> {
                widgetScope.launch {
                    if (appWidgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
                        FailFast.fail { "Missing appWidgetId in intent to add widget in DAO" }
                    } else {
                        val entity = intent.extras?.let {
                            BundleCompat.getSerializable(
                                it,
                                EXTRA_WIDGET_ENTITY,
                                TemplateWidgetEntity::class.java,
                            )
                        }
                        entity?.let {
                            templateWidgetDao.add(entity.copyWithWidgetId(appWidgetId))
                        } ?: FailFast.fail { "Missing $EXTRA_WIDGET_ENTITY or it's of the wrong type in intent." }
                    }
                    onScreenOn(context)
                }
            }
        }
    }

    private suspend fun onScreenOn(context: Context) {
        if (!serverManager.isRegistered()) return
        updateAllWidgets(context)

        val allWidgets = templateWidgetDao.getAll()
        val widgetsWithDifferentTemplate = allWidgets.filter { it.template != widgetSubscriptions[it.id]?.template }
        if (widgetsWithDifferentTemplate.isNotEmpty()) {
            widgetsWithDifferentTemplate.forEach { widget ->
                widgetSubscriptions[widget.id]?.job?.cancel()

                val templateUpdates =
                    if (serverManager.getServer(widget.serverId) != null) {
                        serverManager.integrationRepository(widget.serverId).getTemplateUpdates(widget.template)
                    } else {
                        null
                    }
                if (templateUpdates != null) {
                    val job = widgetScope.launch(start = CoroutineStart.LAZY) {
                        templateUpdates.collect {
                            onTemplateChanged(context, widget.id, it)
                        }
                        // Only completes when the updates cannot be followed, remove data to make it
                        // retry on the next update, unless a newer job already replaced this one
                        Timber.w("Template updates ended for widget ${widget.id} not watching")
                        widgetSubscriptions.remove(
                            widget.id,
                            TemplateSubscription(widget.template, coroutineContext.job),
                        )
                    }
                    widgetSubscriptions[widget.id] = TemplateSubscription(widget.template, job)
                    job.start()
                } else { // Remove data to make it retry on the next update
                    widgetSubscriptions.remove(widget.id)
                }
            }
        }
    }

    private fun onScreenOff() {
        try {
            widgetScope.cancel()
        } catch (e: IllegalStateException) {
            Timber.w(e, "Calling onScreenOff without any job started")
        }
        widgetSubscriptions.clear()
    }

    private suspend fun updateAllWidgets(context: Context) {
        val appWidgetManager = AppWidgetManager.getInstance(context) ?: return
        val systemWidgetIds = appWidgetManager.getAppWidgetIds(
            ComponentName(context, TemplateWidget::class.java),
        ).toSet()
        val dbWidgetIds = templateWidgetDao.getAll().map { it.id }

        val invalidWidgetIds = dbWidgetIds.minus(systemWidgetIds)
        if (invalidWidgetIds.isNotEmpty()) {
            Timber.i("Found widgets $invalidWidgetIds in database, but not in AppWidgetManager - sending onDeleted")
            onDeleted(context, invalidWidgetIds.toIntArray())
        }

        dbWidgetIds.filter { systemWidgetIds.contains(it) }.forEach {
            updateView(context, it)
        }
    }

    private suspend fun updateView(
        context: Context,
        appWidgetId: Int,
        appWidgetManager: AppWidgetManager = AppWidgetManager.getInstance(context),
    ) {
        val views = getWidgetRemoteViews(context, appWidgetId)
        appWidgetManager.updateAppWidget(appWidgetId, views)
    }

    private suspend fun getWidgetRemoteViews(
        context: Context,
        appWidgetId: Int,
        suggestedTemplate: String? = null,
    ): RemoteViews {
        // Every time AppWidgetManager.updateAppWidget(...) is called, the button listener
        // and label need to be re-assigned, or the next time the layout updates
        // (e.g home screen rotation) the widget will fall back on its default layout
        // without any click listener being applied

        val widget = templateWidgetDao.get(appWidgetId)

        val useDynamicColors =
            widget?.backgroundType == WidgetBackgroundType.DYNAMICCOLOR && DynamicColors.isDynamicColorAvailable()
        return RemoteViews(
            context.packageName,
            if (useDynamicColors) {
                R.layout.widget_template_wrapper_dynamiccolor
            } else {
                R.layout.widget_template_wrapper_default
            },
        ).apply {
            val dashboardPath = widget?.dashboardPath?.takeIf { widget.tapAction == WidgetTapAction.OPEN_DASHBOARD }
            val pendingIntent = if (widget != null && dashboardPath != null) {
                PendingIntent.getActivity(
                    context,
                    appWidgetId,
                    context.intentLaunchWithNavigateTo(FrontendTarget.Path("/$dashboardPath"), widget.serverId),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            } else {
                PendingIntent.getBroadcast(
                    context,
                    appWidgetId,
                    Intent(context, TemplateWidget::class.java).apply {
                        action = UPDATE_VIEW
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            setOnClickPendingIntent(
                R.id.widgetLayout,
                pendingIntent,
            )
            if (widget != null) {
                // Theming
                if (widget.backgroundType == WidgetBackgroundType.TRANSPARENT) {
                    var textColor = context.getAttribute(
                        R.attr.colorWidgetOnBackground,
                        ContextCompat.getColor(context, commonR.color.colorWidgetButtonLabel),
                    )
                    widget.textColor?.let { textColor = it.toColorInt() }

                    setInt(R.id.widgetLayout, "setBackgroundColor", Color.TRANSPARENT)
                    setTextColor(R.id.widgetTemplateText, textColor)
                }

                // Content
                var renderedTemplate: String? =
                    templateWidgetDao.get(appWidgetId)?.lastUpdate ?: context.getString(commonR.string.loading)
                try {
                    renderedTemplate =
                        suggestedTemplate
                            ?: serverManager.integrationRepository(
                                widget.serverId,
                            ).renderTemplate(widget.template, emptyMap()).toString()
                    templateWidgetDao.updateTemplateWidgetLastUpdate(
                        appWidgetId,
                        renderedTemplate,
                    )
                    setViewVisibility(R.id.widgetTemplateError, View.GONE)
                } catch (e: Exception) {
                    Timber.e(e, "Unable to render template: ${widget.template}")
                    setViewVisibility(R.id.widgetTemplateError, View.VISIBLE)
                }
                setTextViewText(
                    R.id.widgetTemplateText,
                    renderedTemplate?.let {
                        HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_LEGACY)
                    },
                )
                setTextViewTextSize(
                    R.id.widgetTemplateText,
                    TypedValue.COMPLEX_UNIT_SP,
                    widget.textSize,
                )
            } else {
                setTextViewText(R.id.widgetTemplateText, "")
            }
        }
    }

    private suspend fun onTemplateChanged(context: Context, appWidgetId: Int, template: String?) {
        val views = getWidgetRemoteViews(context, appWidgetId, template)
        AppWidgetManager.getInstance(context).updateAppWidget(appWidgetId, views)
    }
}
