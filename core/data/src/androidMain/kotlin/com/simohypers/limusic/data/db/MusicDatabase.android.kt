package com.simohypers.limusic.data.db

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import com.simohypers.limusic.common.DB_NAME
import org.koin.mp.KoinPlatform.getKoin

actual fun getDatabaseBuilder(converters: Converters) : RoomDatabase.Builder<MusicDatabase> =
    Room
        .databaseBuilder(getKoin().get(), MusicDatabase::class.java, DB_NAME)
        .addTypeConverter(converters)
        .withMigrationsAndCallbacks()

actual fun getDatabasePath(): String {
    return getKoin().get<Context>().getDatabasePath(DB_NAME).path
}
