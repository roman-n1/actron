@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package actron.observability.file

import platform.posix.stat

internal actual fun stat.modifiedMillis(): Long = st_mtim.tv_sec.toLong() * 1000 + st_mtim.tv_nsec.toLong() / 1_000_000
