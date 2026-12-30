package com.example.data.local.db

import androidx.room.TypeConverter
import com.example.domain.model.ActivitySeverity
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SessionStatus

class Converters {
    @TypeConverter
    fun fromSessionStatus(value: SessionStatus): String = value.name

    @TypeConverter
    fun toSessionStatus(value: String): SessionStatus =
        runCatching { SessionStatus.valueOf(value) }.getOrDefault(SessionStatus.ACTIVE)

    @TypeConverter
    fun fromProxyProtocol(value: ProxyProtocol): String = value.name

    @TypeConverter
    fun toProxyProtocol(value: String): ProxyProtocol =
        runCatching { ProxyProtocol.valueOf(value) }.getOrDefault(ProxyProtocol.HTTP)

    @TypeConverter
    fun fromActivitySeverity(value: ActivitySeverity): String = value.name

    @TypeConverter
    fun toActivitySeverity(value: String): ActivitySeverity =
        runCatching { ActivitySeverity.valueOf(value) }.getOrDefault(ActivitySeverity.INFO)
}
