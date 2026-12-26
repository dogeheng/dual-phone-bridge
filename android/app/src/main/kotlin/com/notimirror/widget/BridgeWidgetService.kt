package com.notimirror.widget

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import com.notimirror.R

class BridgeWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        BridgeWidgetFactory(applicationContext)
}

private class BridgeWidgetFactory(
    private val context: Context
) : RemoteViewsService.RemoteViewsFactory {

    private var items: List<WidgetMessageItem> = emptyList()

    override fun onCreate() {
        items = BridgeWidgetStore.loadMessages(context)
    }

    override fun onDataSetChanged() {
        items = BridgeWidgetStore.loadMessages(context)
    }

    override fun onDestroy() {
        items = emptyList()
    }

    override fun getCount(): Int = items.size

    override fun getViewAt(position: Int): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_bridge_item)
        val item = items.getOrNull(position) ?: return rv

        rv.setTextViewText(R.id.item_app, item.appName.ifBlank { "iPhone" })
        rv.setTextViewText(R.id.item_time, item.timeLabel)

        if (item.title.isNotBlank()) {
            rv.setViewVisibility(R.id.item_title, View.VISIBLE)
            rv.setTextViewText(R.id.item_title, item.title)
        } else {
            rv.setViewVisibility(R.id.item_title, View.GONE)
        }

        if (item.body.isNotBlank()) {
            rv.setViewVisibility(R.id.item_body, View.VISIBLE)
            rv.setTextViewText(R.id.item_body, item.body)
        } else {
            rv.setViewVisibility(R.id.item_body, View.GONE)
        }

        // Fill-in intent for clicking an item to open MainActivity
        rv.setOnClickFillInIntent(R.id.widget_item_root, Intent())
        return rv
    }

    override fun getLoadingView(): RemoteViews? = null
    override fun getViewTypeCount(): Int = 1
    override fun getItemId(position: Int): Long = items.getOrNull(position)?.id?.hashCode()?.toLong() ?: position.toLong()
    override fun hasStableIds(): Boolean = true
}
