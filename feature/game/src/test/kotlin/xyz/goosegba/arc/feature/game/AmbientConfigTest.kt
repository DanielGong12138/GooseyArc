// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** E4-B (X-DISPLAY-02): the ambient settings model — per-mode parameters, reset, storage, scopes, limits. */
class AmbientConfigTest {
    @Test fun t01_defaultIsOffAndGlowIsStronger() {
        val c = AmbientConfig()
        assertFalse(c.on)
        assertEquals(AmbientConfig(), AmbientConfig.fromJson(null))
        assertEquals(AmbientConfig(), AmbientConfig.fromJson("garbage"))
        val old = 0.6f // the glow strength of the first preview (7a7358d)
        val glow = AmbientConfig.DEFAULTS.getValue(AmbientMode.GLOW)
        assertTrue(glow.strength - old in 0.10f..0.15f)
        assertTrue(AmbientConfig.reachDp(glow.range) > 14f + 46f * old) // reaches farther than before
    }

    @Test fun t02_eachModeKeepsItsOwnParameters() {
        var c = AmbientConfig(AmbientMode.COLOR)
        c = c.withParams(AmbientMode.COLOR, c.params.with(AmbientParam.STRENGTH, 0.9f))
        c = c.copy(mode = AmbientMode.GLOW)
        c = c.withParams(AmbientMode.GLOW, c.params.with(AmbientParam.RANGE, 0.2f))
        c = c.copy(mode = AmbientMode.COLOR)
        assertEquals(0.9f, c.strength, 1e-4f)
        assertEquals(0.2f, c.paramsOf(AmbientMode.GLOW).range, 1e-4f)
        assertEquals(AmbientConfig.DEFAULTS.getValue(AmbientMode.BLUR), c.paramsOf(AmbientMode.BLUR))
    }

    @Test fun t03_resetOnlyTheCurrentEffect() {
        var c = AmbientConfig(AmbientMode.BLUR)
            .withParams(AmbientMode.BLUR, AmbientConfig.DEFAULTS.getValue(AmbientMode.BLUR).with(AmbientParam.BLUR, 0.1f))
            .withParams(AmbientMode.GLOW, AmbientConfig.DEFAULTS.getValue(AmbientMode.GLOW).with(AmbientParam.STRENGTH, 1f))
        assertFalse(c.isDefault(AmbientMode.BLUR))
        c = c.resetParams(AmbientMode.BLUR)
        assertTrue(c.isDefault(AmbientMode.BLUR))
        assertEquals(AmbientMode.BLUR, c.mode)
        assertEquals(1f, c.paramsOf(AmbientMode.GLOW).strength, 1e-4f)
    }

    @Test fun t04_jsonRoundTripV2() {
        val c = AmbientConfig(AmbientMode.GLOW)
            .withParams(AmbientMode.COLOR, AmbientConfig.DEFAULTS.getValue(AmbientMode.COLOR).with(AmbientParam.SATURATION, 1.2f))
            .withParams(AmbientMode.BLUR, AmbientConfig.DEFAULTS.getValue(AmbientMode.BLUR).with(AmbientParam.BLUR, 0.25f).with(AmbientParam.BRIGHTNESS, 0.1f))
            .withParams(AmbientMode.GLOW, AmbientConfig.DEFAULTS.getValue(AmbientMode.GLOW).with(AmbientParam.RANGE, 0.9f).with(AmbientParam.STRENGTH, 0.3f))
        val back = AmbientConfig.fromJson(c.toJson())
        assertEquals(c.mode, back.mode)
        for (m in AmbientConfig.EFFECTS) for (p in AmbientConfig.PARAMS.getValue(m)) assertEquals("$m $p", c.paramsOf(m).get(p), back.paramsOf(m).get(p), 1e-3f)
        // defaults are not written: only what the player changed
        assertFalse(AmbientConfig(AmbientMode.COLOR).toJson().contains("\"color\":{"))
    }

    @Test fun t05_readsTheFirstPreviewFormat() {
        val v1 = "{\"v\":1,\"mode\":\"blur\",\"strength\":0.800,\"brightness\":-0.100,\"saturation\":0.700,\"blur\":0.300,\"speed\":0.900}"
        val c = AmbientConfig.fromJson(v1)
        assertEquals(AmbientMode.BLUR, c.mode)
        assertEquals(0.8f, c.strength, 1e-3f); assertEquals(0.3f, c.blur, 1e-3f); assertEquals(0.9f, c.speed, 1e-3f)
        assertTrue(c.isDefault(AmbientMode.COLOR) && c.isDefault(AmbientMode.GLOW))
    }

    @Test fun t06_valuesAreClamped() {
        val s = "{\"v\":2,\"mode\":\"glow\",\"glow\":{\"strength\":7,\"range\":-3,\"brightness\":5,\"saturation\":9,\"speed\":-1}}"
        val p = AmbientConfig.fromJson(s).params
        assertEquals(1f, p.strength, 0f); assertEquals(0f, p.range, 0f); assertEquals(1f, p.brightness, 0f)
        assertEquals(1.5f, p.saturation, 0f); assertEquals(0f, p.speed, 0f)
        assertTrue(AmbientConfig.glowAlpha(1f) <= 0.92f)
    }

    @Test fun t07_onlyTheParametersAModeUses() {
        assertTrue(AmbientParam.RANGE in AmbientConfig.PARAMS.getValue(AmbientMode.GLOW))
        assertFalse(AmbientParam.RANGE in AmbientConfig.PARAMS.getValue(AmbientMode.COLOR))
        assertFalse(AmbientParam.BLUR in AmbientConfig.PARAMS.getValue(AmbientMode.GLOW))
        assertTrue(AmbientParam.BLUR in AmbientConfig.PARAMS.getValue(AmbientMode.BLUR))
        assertTrue(AmbientConfig.PARAMS.getValue(AmbientMode.OFF).isEmpty())
    }

    @Test fun t08_scopesFollowTheBackgroundPriority() {
        val glow = AmbientConfig(AmbientMode.GLOW).toJson(); val color = AmbientConfig(AmbientMode.COLOR).toJson()
        val v = mapOf(AmbientConfig.key(BgScope(null, null)) to color, AmbientConfig.key(BgScope(LayoutFamily.NDS, false)) to glow)
        assertEquals(AmbientMode.GLOW, AmbientConfig.resolve(v, LayoutFamily.NDS, false).mode)
        assertEquals(AmbientMode.COLOR, AmbientConfig.resolve(v, LayoutFamily.NDS, true).mode)
        assertEquals(AmbientMode.COLOR, AmbientConfig.resolve(v, LayoutFamily.GB, false).mode)
        assertEquals("ambient.GBA.land", AmbientConfig.key(BgScope(LayoutFamily.GBA, true)))
        // an explicit "off" in a narrower scope wins over a wider effect
        val off = v + (AmbientConfig.key(BgScope(LayoutFamily.GB, null)) to AmbientConfig(AmbientMode.OFF).toJson())
        assertFalse(AmbientConfig.resolve(off, LayoutFamily.GB, true).on)
    }

    @Test fun t09_brightPicturesAreCompressed() {
        val out = FloatArray(3)
        AmbientConfig.compress(255f, 255f, 255f, out, 0)
        assertTrue(out[0] < 205f)
        AmbientConfig.compress(60f, 90f, 120f, out, 0)
        assertEquals(60f, out[0], 0f); assertEquals(120f, out[2], 0f) // dark and mid colours untouched
    }
}
