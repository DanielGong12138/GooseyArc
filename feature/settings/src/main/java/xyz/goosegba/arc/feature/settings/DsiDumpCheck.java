// SPDX-License-Identifier: GPL-3.0-only
package xyz.goosegba.arc.feature.settings;

import java.io.IOException;
import java.nio.ByteBuffer;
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
                if (size < 512 || size > (512L << 20)) return Result.INVALID;
                // Identify by the unit code only, without claiming an authentic or runnable cartridge.
                switch (read(file, 0x12, 1)[0]) {
                    case 0: return Result.DS;
                    case 2: return Result.ENHANCED;
                    case 3: return Result.DSI_ONLY;
                    default: return Result.INVALID;
                }
        }
        return Result.INVALID;
    }

    private DsiDumpCheck() {}
}
