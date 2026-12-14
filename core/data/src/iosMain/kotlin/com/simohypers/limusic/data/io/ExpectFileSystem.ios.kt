package com.simohypers.limusic.data.io

import com.simohypers.limusic.data.appSupportDir
import okio.FileSystem

actual fun fileSystem(): FileSystem = FileSystem.SYSTEM

actual fun fileDir(): String = appSupportDir()
