/* SPDX-License-Identifier: GPL-3.0-only */
#ifndef GA_ROM_FD_H
#define GA_ROM_FD_H

#include "ga_core.h"
#include <errno.h>
#include <fcntl.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

/* Largest supported DS image. All offsets fit even a 32-bit off_t. */
#define GA_ROM_MAX_BYTES (1024ULL * 1024 * 1024)

/* Optional ga_core_load_checked_fd symbol, independent of the fixed v1/v2
 * tables. Check the final bytes before padding, parsing or replacing a cart.
 * The callback and image are borrowed only during this synchronous call.
 * The descriptor stays with the caller, including on rejection. */
typedef int (*ga_check_image_fn)(void* user, const uint8_t* data, size_t size);
typedef int (*ga_load_checked_fd_fn)(ga_core*, int, uint64_t, ga_check_image_fn, void*);

static inline int ga_check_rom_fd(int fd, uint64_t bytes) {
    struct stat st;
    if (fd < 0 || !bytes || bytes > GA_ROM_MAX_BYTES ||
        fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size != (off_t)bytes)
        return GA_ERR_INVALID;
    const int flags = fcntl(fd, F_GETFL);
    if (flags < 0 || (flags & O_ACCMODE) == O_WRONLY) return GA_ERR_INVALID;
    return GA_OK;
}

/* The adapter provides its FINAL ROM buffer. MAP_PRIVATE by itself does
 * not prevent SIGBUS on truncation. Only map a kernel-sealed source after
 * verifying length again. Otherwise read directly into the final buffer. */
static inline int ga_read_rom_fd(int fd, uint8_t* dest, size_t size) {
    if (!dest || ga_check_rom_fd(fd, size) != GA_OK) return GA_ERR_INVALID;
#if defined(F_GET_SEALS) && defined(F_SEAL_SHRINK) && defined(F_SEAL_GROW) && defined(F_SEAL_WRITE)
    const int need = F_SEAL_SHRINK | F_SEAL_GROW | F_SEAL_WRITE;
    const int seals = fcntl(fd, F_GET_SEALS);
    if (seals >= 0 && (seals & need) == need) {
        if (ga_check_rom_fd(fd, size) != GA_OK) return GA_ERR_IO;
        void* src = mmap(NULL, size, PROT_READ, MAP_PRIVATE, fd, 0);
        if (src != MAP_FAILED) {
            memcpy(dest, src, size);
            return munmap(src, size) == 0 ? GA_OK : GA_ERR_IO;
        }
    }
#endif
    for (size_t pos = 0; pos < size;) {
        ssize_t n = pread(fd, dest + pos, size - pos, (off_t)pos);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return GA_ERR_IO;
        pos += (size_t)n;
    }
    return ga_check_rom_fd(fd, size) == GA_OK ? GA_OK : GA_ERR_IO;
}

#endif
