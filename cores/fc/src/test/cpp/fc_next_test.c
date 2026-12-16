/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Self-contained FC test: new boards, NES 2.0, state, cheats and P1/P2.
 * The optional Skyline cartridge and art are original GPL-3.0-only fixtures.
 * Pass --capture to export the test ROM and a real 256x240 RGBA framebuffer. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include "ga_core.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static const ga_core_api* a;
static ga_core* core;
static uint8_t rom[16 + 512 + 512*1024 + 256*1024];
static uint8_t pixels[240 * 256 * 4];
static size_t sound, picture;
static uint32_t audio_hash, video_hash;
static unsigned channels[2];

static uint32_t hash(const void* data, size_t size) {
    const uint8_t* p = data;
    uint32_t h = 2166136261u;
    while (size--) h = (h ^ *p++) * 16777619u;
    return h;
}
static void video(void* ctx, const ga_video_frame* f) {
    assert(f->format == GA_PIXEL_RGBA8888 && f->width == 256 && f->height == 240 && f->pitch_bytes == 1024);
    memcpy(pixels, f->pixels, sizeof(pixels));
    video_hash = hash(pixels, sizeof(pixels));
    ++picture;
}
static void audio(void* ctx, const int16_t* data, size_t frames) {
    assert(frames > 0 && frames <= 1024);
    for (size_t i = 0; i < 2 * frames; ++i) channels[i % 2] |= data[i] != 0;
    audio_hash = hash(data, frames * 4);
    sound += frames;
}
static void run(unsigned count, uint32_t buttons) {
    ga_input_state input = {.buttons = buttons};
    for (unsigned i = 0; i < count; ++i) assert(a->run_frame(core, &input) == GA_OK);
}
static const uint8_t* ram(void) {
    assert(a->save_ram_size(core) == 8192);
    return a->save_ram_data(core);
}
static void save_file(const char* name, const void* p, size_t size) {
    FILE* f = fopen(name, "wb");
    assert(f && fwrite(p, 1, size, f) == size && !fclose(f));
}
static void header(unsigned board, unsigned prg, unsigned chr, unsigned sub) {
    memset(rom, 0, sizeof(rom));
    memcpy(rom, "NES\x1a", 4);
    rom[4] = prg;
    rom[5] = chr;
    rom[6] = (board << 4) | 2;
    rom[7] = (board & 0xf0) | 8;
    rom[8] = sub << 4;
    rom[10] = 0x70;
    rom[11] = chr ? 0 : 7;
    rom[15] = 1;
}

/* Write a bank select, read both PRG windows and fetch CHR byte $0000.
 * Every bank contains the same code plus a different marker. */
static void board_test(unsigned board, unsigned prg, unsigned chr, unsigned sub,
                       unsigned select, unsigned low, unsigned high, unsigned tile) {
    header(board, prg, chr, sub);
    if (board == 4) rom[6] |= 8;
    rom[6] |= 4;
    rom[16] = 0x4d;
    rom[16+511] = 0xd4;
    size_t n = 528 + prg * 16384 + chr * 8192;
    uint8_t* base = rom + 528;
    const uint8_t guest[] = {
        0x78, 0xa9, select, 0x8d, 0x00, 0xc1,  /* STA $C100 */
        0xad, 0x00, 0x82, 0x8d, 0, 0x60,
        0xad, 0x00, 0xc2, 0x8d, 1, 0x60,
        0xa9, 0, 0x8d, 6, 0x20, 0x8d, 6, 0x20,
        0xad, 7, 0x20, 0xad, 7, 0x20, 0x8d, 2, 0x60,
        0x4c, 6, 0x80, /* Repeat reads without reselecting banks. */
    };
    for (unsigned i = 0; i < prg; ++i) {
        uint8_t* p = base + 16384 * i;
        memcpy(p, guest, sizeof(guest));
        p[0x100] = 0x00; /* Submapper 2 bus conflict suppresses the write. */
        p[0x200] = 0x40 + i;
        p[16384-3] = 0x80;
    }
    for (unsigned i = 0; i < chr; ++i) base[prg * 16384 + 8192 * i] = 0x30 + i;
    assert(a->load_game(core, rom, n) == GA_OK);
    assert(ram()[0x1000] == 0x4d && ram()[0x11ff] == 0xd4 && !a->save_ram_dirty(core));
    run(3, 0);
    printf("mapper=%u.%u PRG=%u/%u CHR=%u\n", board, sub, ram()[0]-0x40, ram()[1]-0x40, ram()[2]);
    assert(ram()[0] == 0x40 + low && ram()[1] == 0x40 + high && ram()[2] == tile);
    size_t bytes = a->state_size(core);
    void* state = malloc(bytes);
    assert(state && a->state_save(core, state, bytes) == GA_OK);
    assert(a->load_game(core, rom, n-1) == GA_ERR_INVALID);
    assert(a->load_game(core, rom, n+1) == GA_ERR_INVALID);
    assert(a->load_game(core, rom, n) == GA_OK); /* Force reset of every bank pointer. */
    assert(a->state_load(core, state, bytes) == GA_OK);
    uint8_t blank[8192]={0};
    assert(a->save_ram_load(core,blank,sizeof(blank))==GA_OK);
    run(1, 0);
    assert(ram()[0] == 0x40 + low && ram()[1] == 0x40 + high && ram()[2] == tile);
    free(state);
}

/* Four nametable writes must survive both MMC3 mirroring commands. */
static void four_screen(void) {
    header(4,2,0,0);
    rom[6]|=8;
    uint8_t* p=rom+16;
    *p++=0x78;
    for (unsigned phase=0; phase<2; ++phase) {
        const uint8_t mirror[]={0xa9,phase,0x8d,0,0xa0};
        memcpy(p,mirror,sizeof(mirror)); p+=sizeof(mirror);
        for (int i=0; i<4; ++i) {
            const uint8_t addr[]={0xa9,0x20+4*i,0x8d,6,0x20,0xa9,0,0x8d,6,0x20};
            const uint8_t write[]={0xa9,0x40+i,0x8d,7,0x20};
            const uint8_t read[]={0xad,7,0x20,0xad,7,0x20,0x8d,i,0x60};
            memcpy(p,addr,sizeof(addr)); p+=sizeof(addr);
            memcpy(p,phase?read:write,phase?sizeof(read):sizeof(write));
            p+=phase?sizeof(read):sizeof(write);
        }
    }
    p[0]=0x4c; p[1]=(uint8_t)(p-rom-16); p[2]=0x80;
    rom[16+32768-3]=0x80;
    assert(a->load_game(core,rom,16+32768)==GA_OK);
    run(1,0);
    for (int i=0; i<4; ++i) assert(ram()[i]==0x40+i);
    puts("PASS MMC3 four independent nametables survive mirroring changes");
}

static void boards(void) {
    board_test(0, 2, 1, 0, 0, 0, 1, 0x30);
    board_test(1, 4, 1, 0, 0, 0, 3, 0x30);
    board_test(2, 4, 0, 1, 2, 2, 3, 0);
    board_test(2, 4, 0, 2, 2, 0, 3, 0);
    board_test(3, 2, 4, 1, 2, 0, 1, 0x32);
    board_test(3, 2, 4, 2, 2, 0, 1, 0x30);
    board_test(4, 32, 32, 0, 0, 0, 31, 0x30);
    board_test(7, 16, 0, 1, 0x13, 6, 7, 0);
    board_test(7, 16, 0, 2, 0x13, 0, 1, 0);
    board_test(11, 8, 16, 0, 0xd3, 6, 7, 0x3d);
    board_test(66, 8, 4, 0, 0x32, 6, 7, 0x32);
    board_test(71, 16, 0, 0, 0x0d, 13, 15, 0);
    board_test(94, 8, 0, 0, 0x18, 6, 7, 0);
    board_test(180, 8, 0, 0, 5, 0, 5, 0);
    puts("PASS NES 2.0, 11 mapper families, bus conflicts, trainers, exact length, mapped slots");
}


/* Tiny hand-lettered typeface. Each value is one column, bit 0 at top. */
static const uint8_t glyphs[26][5] = {
    ['A'-'A']={126,9,9,9,126}, ['C'-'A']={62,65,65,65,34},
    ['E'-'A']={127,73,73,65,65}, ['F'-'A']={127,9,9,1,1},
    ['G'-'A']={62,65,73,73,122}, ['I'-'A']={0,65,127,65,0},
    ['K'-'A']={127,8,20,34,65}, ['L'-'A']={127,64,64,64,64},
    ['N'-'A']={127,4,8,16,127}, ['O'-'A']={62,65,65,65,62},
    ['P'-'A']={127,9,9,9,6}, ['R'-'A']={127,9,25,41,70},
    ['S'-'A']={38,73,73,73,50}, ['T'-'A']={1,1,127,1,1},
    ['W'-'A']={63,64,56,64,63}, ['Y'-'A']={3,4,120,4,3},
};
static uint8_t scene[240][256];
static void label(int x, int y, const char* s, int scale, int ink) {
    for (; *s; ++s, x += scale * 6) if (*s != ' ') {
        for (int i=0; i<5*scale; ++i) for (int j=0; j<7*scale; ++j)
            if (glyphs[*s-'A'][i/scale] & (1 << (j/scale))) scene[y+j][x+i] = ink;
    }
}
static void background(uint8_t* prg, uint8_t* chr) {
    memset(scene, 0, sizeof(scene));
    for (int i=1; i<40; ++i) {
        int x = 2 + i * 113 % 248, y = 2 + i * i * 37 % 84;
        if (x < 170 && y < 66) continue;
        scene[y][x] = i%3+1;
        if (i%6==1) scene[y+1][x]=scene[y-1][x]=scene[y][x+1]=scene[y][x-1]=2;
    }
    for (int y=-19; y<=19; ++y) for (int x=-19; x<=19; ++x) {
        if (x*x+y*y <= 361 && (x-8)*(x-8)+(y+7)*(y+7)>316)
            scene[y+44][x+207] = y<12 ? 3 : 2;
    }
    for (int x=0; x<256; ++x) {
        int ridge = abs((x+12)%80-40)/2+70;
        int near = abs((x+6)%112-56)/2+94;
        for (int y=ridge; y<96; ++y) scene[y][x] = y<ridge+4 && ridge<76 ? 3 : 1;
        for (int y=96; y<144; ++y)
            scene[y][x] = y<near ? 3 : y<128+(x%16)/3 ? 2 : 1;
        for (int y=144; y<192; ++y)
            scene[y][x] = y<146 ? 2 : y<150 || (x/8+y/8)%2==0 ? 1 : 0;
        for (int y=192; y<240; ++y) scene[y][x] = 1;
        scene[192][x] = 3;
    }
    for (int x=4; x<253; x+=16) {
        int top=104+(x%3)*6;
        for (int y=top; y<136; ++y) {
            int w=1+((y-top)%10)/2+(y-top)/9;
            for (int dx=-w; dx<=w; ++dx) if (x+dx>=0 && x+dx<256) scene[y][x+dx]=1;
        }
    }
    for (int k=0; k<40; ++k) {
        int x=k*89%240, y=152+k*13%39;
        memset(scene[y]+x, x>188 && x<224 ? 3 : 2, 4+k%11);
    }
    label(19,14,"GOOSEYARC",1,2);
    label(18,33,"SKYLINE",3,1);
    label(18,30,"SKYLINE",3,3);
    label(20,210,"P ONE",1,2);
    label(108,210,"FC",1,3);
    label(193,210,"P TWO",1,2);

    unsigned count=0;
    for (unsigned y=0; y<30; ++y) for (unsigned x=0; x<32; ++x) {
        uint8_t tile[16]={0};
        for (int i=0; i<8; ++i) for (int j=0; j<8; ++j) {
            unsigned b=scene[y*8+i][x*8+j];
            tile[i] |= (b & 1) << (7-j);
            tile[8+i] |= (b >> 1) << (7-j);
        }
        unsigned t=0;
        while (t<count && memcmp(tile, chr+16*t, 16)) ++t;
        if (t==count) { assert(t<256); memcpy(chr+t*16,tile,16); ++count; }
        prg[0x800+y*32+x] = t;
        unsigned palette = y<12 ? 0 : y<18 ? 1 : y<24 ? 2 : 3;
        prg[0x800+960+y/4*8+x/4] |= palette << ((y&2)*2 + (x&2));
    }
}
static void sprites(uint8_t* prg, uint8_t* chr) {
    static const char* shape[] = {
        "             ####       ",
        "           ##++++##     ",
        "          #++++++++#    ",
        "          #+++++##+#    ",
        "          #+++++##+##   ",
        "          #+++++++oo##  ",
        "          #++++++ooooo# ",
        "           #++++++####  ",
        "            #++++#      ",
        "            #++++#      ",
        "            #++++#      ",
        "           #+++++#      ",
        "    #######++++++#      ",
        " ###++++++++++++++#     ",
        " #+++++###++++++++#     ",
        "  #++++++++#++++++#     ",
        "   #++#++++#++++++#     ",
        "   #++#####++++++#      ",
        "    #+++++++++++#       ",
        "     ##++++++++#        ",
        "       ########         ",
    };
    for (unsigned y=0; y<21; ++y) for (unsigned x=0; x<24; ++x) {
        char ch=shape[y][x];
        unsigned ink = ch=='#' ? 1 : ch=='+' ? 2 : ch=='o' ? 3 : 0;
        uint8_t* p=chr+4096+16*(y/8*3+x/8)+(y&7);
        p[0] |= (ink & 1) << (7-(x&7));
        p[8] |= (ink >> 1) << (7-(x&7));
    }
    memset(prg+0xc00,0xff,256);
    for (int k=0; k<18; ++k) {
        unsigned j=k%9;
        uint8_t* sprite=prg+0xc00+4*k;
        sprite[0] = 139+(j/3)*8;
        sprite[1] = j;
        sprite[2] = k<9 ? 0 : 0x41;
        sprite[3] = k<9 ? 52+(j%3)*8 : 191-(j%3)*8;
    }
}

static size_t skyline(void) {
    header(0, 2, 1, 0);
    uint8_t* prg = rom + 16;
    uint8_t* chr = prg + 32768;
    background(prg, chr);
    sprites(prg, chr);
    const uint8_t palette[] = {
        0x01,0x12,0x28,0x30, 0x01,0x0f,0x02,0x12,
        0x01,0x11,0x21,0x28, 0x01,0x0f,0x30,0x28,
        0x01,0x0f,0x30,0x27, 0x01,0x0f,0x28,0x27,
        0x01,0x0f,0x30,0x27, 0x01,0x0f,0x28,0x27,
    };
    memcpy(prg+0x700, palette, sizeof(palette));
    const uint8_t boot[] = {
        0x78,0xd8,0xa2,0xff,0x9a,                       /* SEI, CLD, LDX #FF, TXS */
        0xa9,0,0x8d,0,0x20,0x8d,1,0x20,
        0x2c,2,0x20,0x10,0xfb,0x2c,2,0x20,0x10,0xfb,    /* Two vblanks */
        0xa9,1,0x8d,0x15,0x40,0xa9,0xb8,0x8d,0,0x40,   /* Pulse */
        0xa9,0xfd,0x8d,2,0x40,0xa9,8,0x8d,3,0x40,
        0xa9,0x3f,0x8d,6,0x20,0xa9,0,0x8d,6,0x20,
        0xa2,0,0xbd,0,0x87,0x8d,7,0x20,0xe8,0xe0,32,0xd0,0xf5,
        0xa9,0x20,0x8d,6,0x20,0xa9,0,0x8d,6,0x20,
        0xa2,0,0xbd,0,0x88,0x8d,7,0x20,0xe8,0xd0,0xf7,
        0xbd,0,0x89,0x8d,7,0x20,0xe8,0xd0,0xf7,
        0xbd,0,0x8a,0x8d,7,0x20,0xe8,0xd0,0xf7,
        0xbd,0,0x8b,0x8d,7,0x20,0xe8,0xd0,0xf7,
        0xbd,0,0x8c,0x9d,0,2,0xe8,0xd0,0xf7,          /* Initial sprites */
        0x2c,2,0x20,0x10,0xfb,
        0xa9,0,0x8d,6,0x20,0x8d,6,0x20,0x8d,3,0x20,
        0xa9,8,0x8d,0,0x20,0xa9,0x1e,0x8d,1,0x20,
        0x4c,0,0x81,
    };
    memcpy(prg,boot,sizeof(boot));
    const uint8_t poll[] = {
        0x2c,2,0x20,0x10,0xfb,
        0xa9,2,0x8d,0x14,0x40,                         /* Sprite DMA */
        0xa9,1,0x8d,0x16,0x40,0xa9,0,0x8d,0x16,0x40,  /* Latch both pads */
        0xa2,0,
        0xad,0x16,0x40,0x29,1,0x9d,0,0x60,
        0xad,0x17,0x40,0x29,1,0x9d,8,0x60,
        0xe8,0xe0,8,0xd0,0xeb,
        0xee,0,0x61,                                   /* INC frame marker */
        0xad,0,0x82,0x8d,0x10,0x60,                    /* Game Genie probe */
    };
    uint8_t* p=prg+0x100;
    memcpy(p,poll,sizeof(poll));
    p+=sizeof(poll);
    for (int port=0; port<2; ++port) for (int right=0; right<2; ++right) {
        const uint8_t move[]={
            0xad,6+port*8+right,0x60,0xf0,13,
            0xa2,port*36, right?0xfe:0xde,3,2,          /* INC/DEC X positions */
            0xe8,0xe8,0xe8,0xe8,0xe0,(port+1)*36,0xd0,0xf5,
        };
        memcpy(p,move,sizeof(move));
        p+=sizeof(move);
    }
    *p++=0x4c; *p++=0; *p++=0x81;
    assert(p<prg+0x200);
    prg[0x200]=0x33;
    prg[32768-3]=0x80;
    return 16+32768+8192;
}

static void cartridge_edges(void) {
    size_t n=skyline();
    static const uint8_t bad[][2] = {
        {6,10}, {7,9}, {8,1}, {8,0x10}, {9,0x10}, {9,1}, {10,0},
        {10,0x77}, {11,7}, {12,3}, {13,1}, {14,1}, {15,2}
    };
    for (size_t i=0; i<sizeof(bad)/sizeof(bad[0]); ++i) {
        unsigned o=bad[i][0];
        uint8_t old=rom[o];
        rom[o]=bad[i][1];
        assert(a->load_game(core,rom,n)==GA_ERR_INVALID);
        rom[o]=old;
    }
    rom[4]=15<<2;
    rom[5]=13<<2;
    rom[9]=0xff;
    rom[12]=2; /* Dual-region, default to NTSC. */
    assert(a->load_game(core,rom,n)==GA_OK);
    run(8,0);
    assert(ram()[0x10]==0x33);
    rom[4]|=1;
    assert(a->load_game(core,rom,n)==GA_ERR_INVALID);
    rom[4]=0xfc;
    assert(a->load_game(core,rom,n)==GA_ERR_INVALID);
    n=skyline();
    rom[6]=0;
    rom[10]=0;
    assert(a->load_game(core,rom,n)==GA_OK && !a->save_ram_size(core));
    assert(a->cheat_set(core,0,1,"6000:11",13|0x100)==GA_ERR_INVALID);
    rom[10]=7;
    assert(a->load_game(core,rom,n)==GA_OK && !a->save_ram_size(core));
    assert(a->cheat_set(core,0,1,"6000:11",13|0x100)==GA_OK);
    for (int nes2=0; nes2<2; ++nes2) {
        n=skyline();
        if (nes2) rom[12]=1;
        else { memset(rom+7,0,9); rom[9]=1; }
        assert(a->load_game(core,rom,n)==GA_OK);
        ga_av_info av={0};
        a->get_av_info(core,&av);
        assert(av.fps>=49.9 && av.fps<=50.1);
        size_t start=sound;
        run(50,0);
        printf("PAL %s %.4f FPS %zu samples\n",nes2?"NES2":"iNES",av.fps,sound-start);
        assert(sound-start>=47000 && sound-start<=48100);
        size_t bytes=a->state_size(core);
        void* state=malloc(bytes);
        assert(state && a->state_save(core,state,bytes)==GA_OK);
        assert(a->state_load(core,state,bytes)==GA_OK);
        free(state);
    }
    puts("PASS NES2 exponent, reserved flags, PRG-RAM declared versus absent, PAL");
}


static void dual_pad(void) {
    static const unsigned buttons[] = {GA_BTN_A,GA_BTN_B,GA_BTN_SELECT,GA_BTN_START,
                                        GA_BTN_UP,GA_BTN_DOWN,GA_BTN_LEFT,GA_BTN_RIGHT};
    for (unsigned i=0; i<8; ++i) {
        run(2,buttons[i] | (buttons[7-i]<<16));
        for (unsigned j=0; j<8; ++j) {
            assert(ram()[j] == (i==j));
            assert(ram()[8+j] == (7-i==j));
        }
    }
    run(2,0);
    for (unsigned j=0; j<16; ++j) assert(!ram()[j]);
    puts("PASS independent P1/P2 A B Select Start Up Down Left Right and release");
}

static void states_and_saves(size_t n) {
    size_t bytes=a->state_size(core);
    assert(bytes && bytes<512*1024);
    uint8_t* pool=malloc(4*bytes+1);
    assert(pool);
    uint8_t* start=pool+1; /* Deliberate unaligned save/load. */
    uint8_t* earlier=start+bytes;
    uint8_t* later=earlier+bytes;
    uint8_t* current=later+bytes;
    assert(a->load_game(core,rom,n)==GA_OK);
    assert(a->state_save(core,start,bytes)==GA_OK);
    run(8,0);
    assert(a->state_load(core,start,bytes)==GA_OK);
    run(12,0);
    assert(a->save_ram_dirty(core));
    uint8_t battery[8192];
    memcpy(battery,ram(),sizeof(battery));
    a->save_ram_mark_clean(core);
    assert(!a->save_ram_dirty(core));
    assert(a->state_save(core,earlier,bytes)==GA_OK);
    uint32_t old_hash=video_hash;
    uint32_t move=GA_BTN_RIGHT | (GA_BTN_LEFT<<16);
    run(24,move);
    uint32_t new_hash=video_hash, sample=audio_hash;
    assert(new_hash!=old_hash && a->save_ram_dirty(core));
    assert(a->state_save(core,later,bytes)==GA_OK);
    assert(a->state_load(core,earlier,bytes)==GA_OK);
    assert(!a->save_ram_dirty(core) && old_hash==video_hash && !memcmp(ram(),battery,sizeof(battery)));
    run(24,move);
    assert(video_hash==new_hash && audio_hash==sample);
    assert(a->state_save(core,current,bytes)==GA_OK && !memcmp(later,current,bytes));
    a->reset(core);
    run(8,0);
    assert(a->state_load(core,later,bytes)==GA_OK && video_hash==new_hash);
    assert(a->state_load(core,earlier,bytes-1)==GA_ERR_INVALID);
    earlier[bytes-4]^=1;
    assert(a->state_load(core,earlier,bytes)==GA_ERR_INVALID);
    earlier[bytes-4]^=1;
    assert(a->state_save(core,current,bytes)==GA_OK && !memcmp(later,current,bytes));
    a->unload_game(core);
    assert(!a->state_size(core));
    rom[16+0x201]^=1;
    assert(a->load_game(core,rom,n)==GA_OK);
    assert(a->state_load(core,earlier,bytes)==GA_ERR_INVALID);
    rom[16+0x201]^=1;
    assert(a->load_game(core,rom,n)==GA_OK);
    assert(a->save_ram_load(core,battery,sizeof(battery))==GA_OK);
    assert(!memcmp(ram(),battery,sizeof(battery)) && !a->save_ram_dirty(core));
    assert(a->state_load(core,later,bytes)==GA_OK && a->save_ram_dirty(core));
    a->save_ram_mark_clean(core);
    assert(a->state_load(core,earlier,bytes)==GA_OK && a->save_ram_dirty(core));
    size_t before=sound;
    for (int t=0; t<120; ++t) {
        run(1, t%2 ? GA_BTN_LEFT : GA_BTN_RIGHT);
        assert(a->state_save(core,current,bytes)==GA_OK);
        assert(a->state_load(core,current,bytes)==GA_OK);
    }
    assert(channels[0] && channels[1] && sound-before>95000 && sound-before<96200);
    printf("PASS %zu-byte slots, repeat frame %08x -> %08x stereo %08x, 120 restores / %zu samples, battery, CRC and cross-cart rejection\n",
           bytes,old_hash,new_hash,sample,sound-before);
    free(pool);
}

static void cheats(size_t n) {
    assert(a->cheat_set(core,0,1,"ypa-aaz",12)==GA_OK); /* $8200 = $17 */
    run(2,0);
    assert(ram()[0x10]==0x17);
    assert(a->cheat_set(core,0,1,"PPEAAZLL",12|0x100)==GA_OK);
    run(1,0);
    assert(ram()[0x10]==0x17);
    assert(a->cheat_set(core,0,1,"PPEAAZLL",12)==GA_OK); /* compare $33 */
    run(1,0);
    assert(ram()[0x10]==0x11);
    assert(a->cheat_set(core,0,1,"PPEAAZLP",12)==GA_OK); /* mismatch */
    run(1,0);
    assert(ram()[0x10]==0x33);
    assert(a->cheat_set(core,1,1,"8200:33:7F\r\n1FFF:11\n60D0:00:56\n0010 FE",13)==GA_OK);
    assert(a->cheat_set(core,1,1,"0000:01\n2000:00",13)==GA_ERR_INVALID);
    assert(a->cheat_set(core,1,1,"5FFF:00",13)==GA_ERR_INVALID);
    assert(a->cheat_set(core,1,1,"AAAMAA",12)==GA_ERR_INVALID);
    assert(a->cheat_set(core,1,1,"AAAAAAA",12)==GA_ERR_INVALID);
    assert(a->cheat_set(core,1,1,"",13)==GA_ERR_INVALID);
    assert(a->cheat_set(core,64,1,"0000:00",13)==GA_ERR_INVALID);
    run(2,0);
    assert(ram()[0x10]==0x7f && ram()[0xd0]==0x56);
    uint8_t value=0;
    assert(a->memory_read(core,GA_MEM_WORK_RAM,0x7ff,&value,1)==GA_OK && value==0x11);
    assert(a->memory_read(core,GA_MEM_WORK_RAM,0x10,&value,1)==GA_OK && value==0xfe);
    assert(a->memory_read(core,GA_MEM_SAVE_RAM,0xd0,&value,1)==GA_OK && value==0x56);
    assert(a->memory_read(core,GA_MEM_WORK_RAM,0x800,&value,1)==GA_ERR_INVALID);
    assert(a->memory_read(core,GA_MEM_WORK_RAM,1,&value,SIZE_MAX)==GA_ERR_INVALID);
    assert(a->memory_read(core,GA_MEM_SAVE_RAM,0x2000,&value,1)==GA_ERR_INVALID);
    size_t bytes=a->state_size(core);
    void* state=malloc(bytes);
    assert(state && a->state_save(core,state,bytes)==GA_OK);
    assert(a->cheat_set(core,1,0,"8200:50",13)==GA_OK);
    assert(a->state_load(core,state,bytes)==GA_OK);
    free(state);
    run(1,0);
    assert(ram()[0x10]==0x33);
    assert(a->cheat_set(core,63,1,"8200:50",13)==GA_OK);
    run(1,0);
    assert(ram()[0x10]==0x50);
    assert(a->cheat_set(core,63,0,NULL,0)==GA_OK);
    run(1,0);
    assert(ram()[0x10]==0x33);
    assert(a->cheat_set(core,1,1,"8200:52",13)==GA_OK);
    a->cheat_clear(core);
    run(1,0);
    assert(ram()[0x10]==0x33);
    assert(a->cheat_set(core,0,1,"8200:52",13)==GA_OK);
    assert(a->load_game(core,rom,n)==GA_OK);
    run(9,0);
    assert(ram()[0x10]==0x33);
    puts("PASS Game Genie 6/8, RAW CPU/PRG/ROM, compare, memory search bounds, check-only, clear, slot rejection and reload");
}

int main(int argc, char** argv) {
    setbuf(stdout,NULL);
    a=ga_core_get_api();
    ga_callbacks cb={NULL,video,audio};
    core=a->create(&cb);
    assert(core);
    boards();
    four_screen();
    cartridge_edges();
    size_t n=skyline();
    assert(a->load_game(core,rom,n)==GA_OK);
    run(12,0);
    dual_pad();
    states_and_saves(n);
    cheats(n);
    if (argc>1 && !strcmp(argv[1],"--capture")) {
        save_file("Skyline.nes",rom,n);
        save_file("Skyline.rgba",pixels,sizeof(pixels));
        run(44,GA_BTN_RIGHT | (GA_BTN_LEFT<<16));
        save_file("Skyline-move.rgba",pixels,sizeof(pixels));
    }
    a->destroy(core);
    printf("FC NEXT PASS %zu frames incl. restore previews, %zu PCM stereo pairs\n",picture,sound);
    return 0;
}
