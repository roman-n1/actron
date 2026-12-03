@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.UnsafeNumber::class)

package actron.observability.file

import kotlinx.cinterop.convert
import platform.posix.stat

internal actual fun stat.modifiedMillis(): Long = st_mtimespec.tv_sec.convert<Long>() * 1000 + st_mtimespec.tv_nsec.convert<Long>() / 1_000_000
