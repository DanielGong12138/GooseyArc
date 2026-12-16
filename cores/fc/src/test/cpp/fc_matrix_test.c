// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 Little Goosey
// Linux or Android API 30+, synthetic iNES inputs. No cartridge assets required.
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include <sys/mman.h>
#include "ga_core.h"
int main(void) {
  const ga_core_api *a = ga_core_get_api();
  const ga_core_api_v2* ext = ga_core_query_api(2, sizeof(*ext));
  assert(ext && ext->base == a);
  ga_core *c = a->create(NULL);
  int fd=memfd_create("cart",0);
  assert(fd>=0);
  unsigned passed=0, backed=0;
  const uint8_t profile[][4] = {{1,2,0,1},{2,16,0,16},{2,16,0,0},{1,2,1,4},{2,32,0,32}};
  uint8_t bytes[8192] = { 0x82 };
  static uint8_t image[16 + 512*1024 + 256*1024];
  uint8_t saved[8192];
  for (unsigned m=0;m<5;++m) {
    const uint8_t *s=profile[m];
    for(unsigned p=s[0];p<=s[1];p*=2)
    for(unsigned t=s[2];t<=s[3];t=t?t*2:1)
    for(unsigned f=0;f<4;++f) {
      const uint8_t h[] = {'N','E','S',0x1a,p,t,m*16+f,0,f%2,0,0,0,0,0,0,0};
      off_t n = 16+16384*p+8192*t;
      assert(!ftruncate(fd,0) && !ftruncate(fd,n));
      assert(pwrite(fd,h,sizeof h,0)==sizeof h);
      /* Write the marker, advance a persistent launch counter at $7fff, then spin. */
      const uint8_t init[] = {0x78,0xa9,0xab,0x8d,0,0x60,0xee,0xff,0x7f,0x4c,9,0xe0};
      const uint8_t boot[] = {0,0xe0};
      assert(pwrite(fd,init,sizeof init,16+16384*p-8192)==sizeof init);
      assert(pwrite(fd,boot,sizeof boot,16+16384*p-4)==sizeof boot);
      assert(ext->load_game_fd(c,fd,n)==GA_OK && a->save_ram_size(c)==((f&2)?8192:0));
      assert(a->save_ram_load(c,bytes,8192)==((f&2)?GA_OK:GA_ERR_UNSUPPORTED));
      assert(a->run_frame(c,NULL)==GA_OK);
      if(f&2){ ++backed; assert(a->save_ram_dirty(c) && a->save_ram_data(c)[0]==0xab); }
      if(f&2) {
        memcpy(saved,a->save_ram_data(c),sizeof(saved));
        assert(saved[8191]==1);
      }
      a->unload_game(c);
      /* The library now hands exactly the verified, private byte snapshot to load_game. */
      assert(pread(fd,image,n,0)==n && a->load_game(c,image,n)==GA_OK);
      memset(image,0,n);
      if(f&2) {
        assert(a->save_ram_load(c,saved,sizeof(saved))==GA_OK && !a->save_ram_dirty(c));
        assert(!memcmp(a->save_ram_data(c),saved,sizeof(saved)));
        assert(a->run_frame(c,NULL)==GA_OK && a->save_ram_dirty(c));
        assert(a->save_ram_data(c)[8191]==2);
      } else {
        assert(a->save_ram_load(c,bytes,sizeof(bytes))==GA_ERR_UNSUPPORTED);
        assert(a->run_frame(c,NULL)==GA_OK && !a->save_ram_dirty(c));
      }
      ++passed;
    }
  }
  printf("FD v2 + snapshot reload PASS %u loaded, %u battery\n",passed,backed);
  close(fd);
  a->destroy(c);
}
