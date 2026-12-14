// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.settings;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static xyz.goosegba.arc.feature.settings.DsiDumpCheck.Result.*;

/** Metadata and sparse extents only. No executable, firmware or device data. */
public class DsiCartridgeTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    private static final int SIZE = 1 << 20;

    private static ByteBuffer header(int unit) {
        return ByteBuffer.allocate(0x238).order(ByteOrder.LITTLE_ENDIAN)
                .put(0x12, (byte) unit).putInt(0x1b0, 1)
                .putInt(0x20, 0x4000).putInt(0x2c, 0x1000)
                .putInt(0x30, 0x8000).putInt(0x3c, 0x1000)
                .putShort(0x92, (short) 1)
                .putInt(0x1c0, 0x84000).putInt(0x1cc, 0x1000)
                .putInt(0x1d0, SIZE - 0x1000).putInt(0x1dc, 0x1000);
    }

    private void check(ByteBuffer header, int length, DsiDumpCheck.Result expected) throws IOException {
        File item = temp.newFile();
        try (RandomAccessFile out = new RandomAccessFile(item, "rw")) {
            out.write(header.array());
            out.setLength(length);
        }
        try (FileChannel in = FileChannel.open(item.toPath(), StandardOpenOption.READ)) {
            in.position(19);
            assertEquals(expected, DsiDumpCheck.inspect(DsiDumpCheck.Slot.CARTRIDGE, in));
            assertEquals(19, in.position());
        }
    }

    @Test public void distinguishCartridgesFromDownloadTitles() throws IOException {
        check(header(2).putInt(0x234, 0x00030004), SIZE, INVALID);
        check(header(3).putInt(0x234, 0x00030004), SIZE, INVALID);
        check(header(2).putInt(0x1b0, -1), SIZE, ENHANCED);
        check(header(3), SIZE, DSI_ONLY);
        check(header(0), SIZE, DS);
    }

    @Test public void rejectShortAndOverdeclaredMedia() throws IOException {
        check(header(3), 512, INVALID);
        check(header(2), SIZE - 1, INVALID);
        for (int offset : new int[] {0x80, 0x84, 0x210}) {
            check(header(3).putInt(offset, SIZE + 1), SIZE, INVALID);
            check(header(2).putInt(offset, -1), SIZE, INVALID);
        }
        check(header(3).putInt(0x210, SIZE), SIZE, DSI_ONLY);
    }

    @Test public void rejectReservedRegionsAndWrappedOffsets() throws IOException {
        check(header(3).putInt(0x1b0, 0x40), SIZE, INVALID);
        check(header(2).putShort(0x92, (short) 0x2000), SIZE, INVALID);
        check(header(2).putInt(0x20, 0x4001), SIZE, INVALID);
        for (int section : new int[] {0x20, 0x30, 0x1c0, 0x1d0}) {
            check(header(3).putInt(section, -16), SIZE, INVALID);
            check(header(2).putInt(section + 12, -1), SIZE, INVALID);
            check(header(2).putInt(section, 0xfff), SIZE, INVALID);
        }
    }

    @Test public void oneDsiExecutableMayBeAbsentButNotBoth() throws IOException {
        ByteBuffer h = header(2).putInt(0x1dc, 0);
        check(h, SIZE, INVALID);
        check(h.putInt(0x1d0, 0), SIZE, ENHANCED);
        check(h.putInt(0x1c0, 0).putInt(0x1cc, 0), SIZE, INVALID);
        check(header(3).putInt(0x1c0, 0).putInt(0x1cc, 0), SIZE, DSI_ONLY);
    }
}
