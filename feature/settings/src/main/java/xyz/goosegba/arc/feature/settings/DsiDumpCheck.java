// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.settings;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Structural preflight only. Never read the device identity following the NAND marker. */
final class DsiDumpCheck {
    enum Slot { ARM9, ARM7, ARM9I, ARM7I, FIRMWARE, NAND, CARTRIDGE }
    enum Result { INVALID, STRUCTURE, DS, ENHANCED, DSI_ONLY }
    private static final byte[] FOOTER = "DSi eMMC CID/CPU".getBytes(StandardCharsets.US_ASCII);

    private static byte[] read(FileChannel file, long offset, int length) throws IOException {
        ByteBuffer buf = ByteBuffer.allocate(length);
        while (buf.hasRemaining()) {
            if (file.read(buf, offset + buf.position()) <= 0) throw new IOException("incomplete dump");
        }
        return buf.array();
    }

    // Both 64 KiB slots have passed inspect. Match the native session's full comparison
    // even for separately copied files. Positional reads leave the caller's cursor alone.
    static boolean sameBios(FileChannel arm9i, FileChannel arm7i) throws IOException {
        return Arrays.equals(read(arm9i, 0, 65536), read(arm7i, 0, 65536));
    }

    // NDSHeader executable descriptors store an unsigned length 12 bytes after the ROM offset.
    private static boolean section(ByteBuffer h, int field, long size, boolean optional) {
        long offset = Integer.toUnsignedLong(h.getInt(field));
        long length = Integer.toUnsignedLong(h.getInt(field + 12));
        if (length == 0) return optional && offset == 0;
        return offset >= 4096 && length <= size - offset;
    }

    // Match ga_dsi::cartridge_header in dsi_session.h. Inspect only metadata through
    // DSiTitleIDHigh. A matching layout says nothing about authenticity or bootability.
    private static Result cartridge(FileChannel file, long size) throws IOException {
        if (size < 512 || size > (512L << 20)) return Result.INVALID;
        ByteBuffer h = ByteBuffer.wrap(read(file, 0, (int) Math.min(size, 0x238))).order(ByteOrder.LITTLE_ENDIAN);
        int unit = h.get(0x12);
        if (unit == 0) return Result.DS; // Legacy DS files do not require the extended header.
        if ((unit != 2 && unit != 3) || size < 65536) return Result.INVALID;
        if (h.getInt(0x234) == 0x00030004 || (h.getInt(0x1b0) & 0x3f) == 0) return Result.INVALID;
        long regionStart = (long) Short.toUnsignedInt(h.getShort(0x92)) << 19;
        if (regionStart + 0x3000 > size || Integer.toUnsignedLong(h.getInt(0x80)) > size
                || Integer.toUnsignedLong(h.getInt(0x84)) > size
                || Integer.toUnsignedLong(h.getInt(0x210)) > size) return Result.INVALID;
        if ((h.getInt(0x20) & 3) != 0 || !section(h, 0x20, size, false) || !section(h, 0x30, size, false)
                || (h.getInt(0x1cc) == 0 && h.getInt(0x1dc) == 0)
                || !section(h, 0x1c0, size, true) || !section(h, 0x1d0, size, true)) return Result.INVALID;
        return unit == 2 ? Result.ENHANCED : Result.DSI_ONLY;
    }

    static Result inspect(Slot slot, FileChannel file) throws IOException {
        long size = file.size();
        switch (slot) {
            case ARM9:
            case ARM7:
            case ARM9I:
            case ARM7I:
                if (size != (slot == Slot.ARM9 ? 4096 : slot == Slot.ARM7 ? 16384 : 65536))
                    return Result.INVALID;
                byte[] start = read(file, 0, 32);
                for (byte b : start) if (b != start[0]) return Result.STRUCTURE;
                break;
            case FIRMWARE:
                // SPI_Firmware.h, FirmwareHeader.ConsoleType.
                if ((size == 131072 || size == 262144 || size == 524288)
                        && read(file, 0x1d, 1)[0] == 0x57) return Result.STRUCTURE;
                break;
            case NAND:
                // melonDS 1.1 DSi_NAND.cpp reads the no$gba marker at either position.
                if (size < (128L << 20) || size > (512L << 20)) return Result.INVALID;
                if ((size % 512 == 64 || size % 512 == 0)
                        && (Arrays.equals(FOOTER, read(file, size - 64, FOOTER.length))
                        || Arrays.equals(FOOTER, read(file, 0xff800, FOOTER.length)))) return Result.STRUCTURE;
                break;
            case CARTRIDGE:
                return cartridge(file, size);
        }
        return Result.INVALID;
    }

    private DsiDumpCheck() {}
}
