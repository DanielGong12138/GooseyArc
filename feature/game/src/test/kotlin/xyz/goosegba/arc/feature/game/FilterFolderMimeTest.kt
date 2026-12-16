// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.game

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilterFolderMimeTest {
    @Test fun extensionlessArchivesJoinTheExistingPriorityOrderWithoutOpeningUnrelatedFiles() {
        val scanner = FilterScanner { _, _, _ -> error("No reads during enumeration") }
        scanner.addFile("zip", "Summer", "application/zip")
        scanner.addFile("unknown", "Photo", "application/octet-stream")
        scanner.addFile("apk", "Pastels", "application/vnd.android.package-archive")
        scanner.addFile("zip2", "Rain", "APPLICATION/X-ZIP-COMPRESSED")
        scanner.addFile("missing", "Other", null)
        scanner.addFile("loose", "Morning.CUBE", "application/octet-stream")
        scanner.addFile("renamed", "Default.APK.1", "application/zip")
        val opened = mutableListOf<Pair<String, Boolean>>()
        scanner.visitFiles { id, _, more -> opened += id to more }
        assertEquals(listOf("loose" to true, "apk" to true, "renamed" to true, "zip" to true, "zip2" to false), opened)
    }

    @Test fun archiveMimeDoesNotMakeRawBytesAnImportableFilter() {
        val scanner = FilterScanner { _, _, _ -> error("Unexpected filter") }
        scanner.addFile("bad", "Invalid", "application/zip")
        scanner.visitFiles { _, name, more ->
            scanner.readDocument(name, "LUT_1D_SIZE 2\n1 1 1\n0 0 0".byteInputStream(), more)
        }
        assertEquals(1, scanner.result.skipped)
        assertTrue(scanner.result.imported.isEmpty())
    }
}
