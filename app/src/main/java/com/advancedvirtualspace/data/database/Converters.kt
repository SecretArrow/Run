package com.advancedvirtualspace.data.database

import androidx.room.TypeConverter
import com.advancedvirtualspace.data.entity.CrashType
import com.advancedvirtualspace.data.entity.DiagnosticStatus
import com.advancedvirtualspace.data.entity.DiagnosticType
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

    @TypeConverter
    fun fromCrashType(value: CrashType?): String {
        return value?.name ?: CrashType.UNKNOWN.name
    }

    @TypeConverter
    fun crashTypeFromString(value: String): CrashType {
        return CrashType.valueOf(value)
    }

    @TypeConverter
    fun fromDiagnosticType(value: DiagnosticType?): String {
        return value?.name ?: DiagnosticType.HEALTH_CHECK.name
    }

    @TypeConverter
    fun diagnosticTypeFromString(value: String): DiagnosticType {
        return DiagnosticType.valueOf(value)
    }

    @TypeConverter
    fun fromDiagnosticStatus(value: DiagnosticStatus?): String {
        return value?.name ?: DiagnosticStatus.PENDING.name
    }

    @TypeConverter
    fun diagnosticStatusFromString(value: String): DiagnosticStatus {
        return DiagnosticStatus.valueOf(value)
    }
}

enum class InstanceState {
    IDLE,
    RUNNING,
    STOPPED,
    CRASHED,
    INSTALLING,
    BACKING_UP,
    RESTORING,
    UNKNOWN
}
