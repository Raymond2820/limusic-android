package com.simohypers.limusic.kotlinytmusicscraper.extractor

// AVPlayer cannot play WebM/Opus: only the AAC .m4a formats are offered on iOS.
internal actual val playsWebmAudio: Boolean = false
