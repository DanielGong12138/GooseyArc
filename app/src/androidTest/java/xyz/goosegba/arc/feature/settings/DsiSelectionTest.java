// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.settings;

import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Only descriptor semantics. No firmware, real user grants or changes to saved selections. */
public class DsiSelectionTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private static void inspect(ParcelFileDescriptor pfd, DsiDumpCheck.Result expected) {
        assertEquals(expected, DsiFilesKt.inspectDsiSelection(DsiDumpCheck.Slot.ARM9, pfd));
        try {
            pfd.getFd();
            fail("descriptor left open");
        } catch (IllegalStateException closed) {
            // AutoCloseInputStream took ownership, also on early rejection.
        }
    }

    @Test public void rejectWritableFilesBeforeInspectingContents() throws IOException {
        File empty = temp.newFile();
        inspect(ParcelFileDescriptor.open(empty, ParcelFileDescriptor.MODE_READ_ONLY), DsiDumpCheck.Result.INVALID);
        inspect(ParcelFileDescriptor.open(empty, ParcelFileDescriptor.MODE_READ_WRITE), null);
        inspect(ParcelFileDescriptor.open(empty, ParcelFileDescriptor.MODE_WRITE_ONLY), null);
    }

    @Test public void rejectPipeWithoutReading() throws IOException {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        pipe[1].close();
        inspect(pipe[0], null);
    }
}
