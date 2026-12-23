package com.advancedvirtualspace.data.database

import androidx.room.TypeConverter
import java.util.Date

class Converters {
    @TypeConverter
    fun fromTimestamp(value: Long?): Date? {
        return value?.let { Date(it) }
    }

    @TypeConverter
    fun dateToTimestamp(date: Date?): Long? {
        return date?.time
    }

    @TypeConverter
    fun fromBoolean(value: Boolean?): Boolean {
        return value ?: false
    }

    @TypeConverter
    fun booleanToBoolean(value: Boolean): Boolean {
        return value
    }

    @TypeConverter
    fun fromInstanceState(value: InstanceState?): String {
        return value?.name ?: InstanceState.UNKNOWN.name
    }

    @TypeConverter
    fun instanceStateFromString(value: String): InstanceState {
        return InstanceState.valueOf(value)
    }
}

enum class InstanceState {
    IDLE,
    RUNNING,
    STOPPED,
    CRASHED,
    INSTALLING,
    BACKING_UP,
    RESTORING
}
