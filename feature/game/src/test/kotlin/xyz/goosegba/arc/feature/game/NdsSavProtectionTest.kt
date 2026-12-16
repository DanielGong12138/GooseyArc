// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import java.lang.reflect.Proxy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import xyz.goosegba.arc.core.gamedata.GameDataStore
import xyz.goosegba.arc.core.model.Platform
import xyz.goosegba.arc.engine.api.*

class NdsSavProtectionTest {
    @get:Rule val files = TemporaryFolder()

    private fun checkStart(original: ByteArray, accepted: ByteArray?, cart: Int = 8192, refuse: Boolean = false) = runBlocking {
        val runtime = GameRuntime(CoreRegistry.MELONDS)
        val data = GameDataStore(files.newFolder(), "a".repeat(64))
        val game = GameSession(runtime, data, "test", Platform.NDS, null, false)
        val info = CoreInfo("melonds", "melonDS", "test", "GPL-3.0-only", setOf(CoreCapability.SAVE_RAM), false)
        val attempts = mutableListOf<ByteArray>()
        var frames = 0
        val core = Proxy.newProxyInstance(CoreSession::class.java.classLoader, arrayOf(CoreSession::class.java)) { _, m, args ->
            when (m.name) {
                "getInfo" -> info
                "loadSaveRam" -> {
                    val bytes = args!![0] as ByteArray
                    attempts.add(bytes)
                    if (cart == 0) CoreResult.UNSUPPORTED else if (bytes.size == cart && !refuse) CoreResult.OK else CoreResult.INVALID
                }
                "saveRam" -> if (cart == 0) null else ByteArray(cart)
                "runFrame" -> { frames++; CoreResult.OK }
                "takeRumble" -> false
                else -> error(m.name)
            }
        } as CoreSession
        try {
            data.sav.write(original)
            game.prepare()
            val session = runtime.bindLoaded(core)
            if (accepted == null) {
                assertFalse("rejected ${original.size} bytes admitted a game frame", runtime.runFrames(session, 1))
                assertEquals(0, frames)
                assertEquals(RuntimeState.Failed(if (cart == 0) CoreResult.UNSUPPORTED else CoreResult.INVALID), runtime.state.value)
                assertFalse(game.flushSav())
            } else {
                assertFalse(runtime.state.value is RuntimeState.Failed)
                assertArrayEquals(accepted, attempts.last())
            }
            assertArrayEquals(original, data.sav.read())
        } finally {
            game.close()
            runtime.close()
        }
    }

    @Test fun largerNonBlankTailCannotBeReplacedByAFreshSave() =
        checkStart(ByteArray(16384) { it.toByte() }, null)

    @Test fun ambiguousImageCannotStartWithEmptyBattery() = checkStart(ByteArray(8191), null)

    @Test fun missingChipCannotStartWithAStoredSave() = checkStart(ByteArray(8192), null, cart = 0)

    @Test fun refusedConvertedImageCannotStartEither() = checkStart(ByteArray(4096), null, refuse = true)

    @Test fun knownLayoutsRemainCompatibleAndNeverRewriteTheInputOnOpen() {
        val raw = ByteArray(8192) { it.toByte() }
        checkStart(raw, raw)
        checkStart(raw.copyOf(4096), raw.copyOf(4096) + ByteArray(4096) { -1 })
        checkStart(raw.copyOf(16384), raw)
        val mark = "|-DESMUME SAVE-|".toByteArray()
        checkStart(raw + ByteArray(122 - mark.size) + mark, raw)
    }
}
