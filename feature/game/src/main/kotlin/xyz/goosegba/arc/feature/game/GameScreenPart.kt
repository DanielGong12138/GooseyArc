// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import androidx.compose.runtime.Composable

/**
 * REVIEW-GPQ-03 (addendum 03 §6): GameScreen had grown into one method of about 34,000 DEX code units after R8, over
 * ART's 10,000-unit limit for compiling a method, so it always ran in the interpreter. Each part of its UI tree is
 * wrapped in [GameScreenPart]: the block becomes a composable lambda, which the compiler emits as a method of its own
 * class. What is drawn, where and when does not change (the block still runs in the same place of the same tree);
 * only the code moves out of the one big method. A composable lambda is stored by the runtime, so R8 cannot inline
 * it back (checked with tools/gpq/dex_methods.py after every build).
 */
@Composable
internal fun GameScreenPart(content: @Composable () -> Unit) = content()
