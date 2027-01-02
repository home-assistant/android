package io.homeassistant.companion.android.database.widget.converters

import androidx.room3.ColumnTypeConverter
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.database.widget.GridWidgetEntity

class GridWidgetItemConverter {
    @ColumnTypeConverter
    fun fromJson(value: String?): List<GridWidgetEntity.Item>? {
        return value?.let { kotlinJsonMapper.decodeFromString<List<GridWidgetEntity.Item>>(it) }
    }

    @ColumnTypeConverter
    fun toJson(data: List<GridWidgetEntity.Item>?): String? {
        return data?.let { kotlinJsonMapper.encodeToString(it) }
    }
}
