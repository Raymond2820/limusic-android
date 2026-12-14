package com.simohypers.limusic.data.db

import androidx.room.Room
import androidx.room.RoomDatabase
import com.simohypers.limusic.common.DB_NAME
import com.simohypers.limusic.data.appSupportDir

actual fun getDatabaseBuilder(converters: Converters): RoomDatabase.Builder<MusicDatabase> =
    Room
        .databaseBuilder<MusicDatabase>(name = getDatabasePath())
        .addTypeConverter(converters)
        .withMigrationsAndCallbacks()

actual fun getDatabasePath(): String = "${appSupportDir()}/$DB_NAME"
