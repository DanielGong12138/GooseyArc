// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc

internal enum class UpdateStage {
    IDLE, CHECKING, CURRENT, AVAILABLE, WAITING, TRANSFER, PAUSED, CHECKSUM, READY,
    APPROVAL, DENIED, CANCELLED, INVALID, RETRY, STORE, INSTALLING, UNAVAILABLE
}
internal data class ReleaseInfo(
    val code: Int,
    val name: String = "",
    val size: Long = 0,
    val published: Long = 0,
    val zh: String = "",
    val en: String = "",
    val sha256: String = "",
    val signer: String = "",
    val minimum: Int = 1,
) {
    fun notes(chinese: Boolean) = if (chinese) zh.ifBlank { en } else en.ifBlank { zh }
}

internal data class UpdateOptions(
    val daily: Boolean = true,
    val wifiOnly: Boolean = true,
    val download: Boolean = false,
    val remind: Boolean = true,
)

internal data class UpdateState(
    val stage: UpdateStage = UpdateStage.IDLE,
    val latest: ReleaseInfo? = null,
    val history: List<ReleaseInfo> = emptyList(),
    val options: UpdateOptions = UpdateOptions(),
    val done: Long = 0,
    val rate: Long = 0,
    val binding: String = "",
    val later: Boolean = false,
    val offlineHistory: Boolean = false,
) {
    val active get() = stage == UpdateStage.TRANSFER || stage == UpdateStage.CHECKSUM ||
        stage == UpdateStage.INSTALLING || stage == UpdateStage.WAITING
    fun notify(code: Int) = (latest?.code ?: 0) > code && options.remind && !later &&
        stage !in listOf(UpdateStage.CURRENT, UpdateStage.UNAVAILABLE, UpdateStage.INVALID)
    val remainingSeconds: Long? get() {
        val left = (latest?.size ?: 0L) - done
        return if (rate > 0 && left > 0) (left - 1) / rate + 1 else null
    }
}

internal enum class UpdateAction { CHECK, DOWNLOAD, PAUSE, CANCEL, INSTALL, LATER, VERIFY, ORDERS, STORE, HISTORY }

internal fun allowAutomaticCheck(enabled: Boolean, last: Long, now: Long): Boolean =
    enabled && (last <= 0 || now < last || now - last >= 86_400_000L)

internal const val OFFICIAL_ID = "com.gooseyarc.emulator"
internal const val G2_SHA256 = "2e615e7b0d822a071beef1dd1e2c08248ed04f6bd02f72f12604416f3dfef326"

internal data class PackageIdentity(val id: String, val code: Long, val name: String, val signer: String?) {
    val official get() = id == OFFICIAL_ID && signer == G2_SHA256
}
