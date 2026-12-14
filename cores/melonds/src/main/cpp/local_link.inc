// SPDX-License-Identifier: GPL-3.0-only
// Only ordinary local radio frames. There is no LAN or access-point transport.
// One thread runs both machines, so the bounded mailbox requires no locking.
#include "ga_local_link.h"
namespace {
struct DsLink {
    struct Message {
        uint8_t data[2048]; // capacity of Wifi::RXBuffer
        int length;
        uint64_t timestamp;
    };
    struct Mailbox {
        Message frames[8];
        unsigned head = 0, count = 0;
    };
    ga_core* boards[2];
    Mailbox inbox[2];
};
void* connect_ds(ga_core* a, ga_core* b) {
    if (!a || !b || a==b || !a->loaded || !b->loaded || a->local_link || b->local_link ||
        a->nds->ConsoleType != 0 || b->nds->ConsoleType != 0) return nullptr;
    auto* p = new (std::nothrow) DsLink();
    if (!p) return nullptr;
    // Both generated DS firmwares start with the same unicast address.
    // Give seat 2 a locally administered address before either cartridge
    // reads SPI. Keep this identity through unplug/reconnect, never touch
    // the host network interface or any external firmware.
    auto& header = b->nds->GetFirmware().GetHeader();
    if (!a->frames && !b->frames && header.MacAddr == melonDS::DEFAULT_MAC &&
        header.MacAddr == a->nds->GetFirmware().GetHeader().MacAddr) {
        header.MacAddr[0] |= 2;
        header.UpdateChecksum();
    }
    p->boards[0] = a;
    p->boards[1] = b;
    a->local_link = b->local_link = p;
    return p;
}
void disconnect_ds(void* link) {
    auto* p = static_cast<DsLink*>(link);
    if (!p) return;
    for (auto* board : p->boards) board->local_link = nullptr;
    delete p;
}
int run_ds(void* link, const ga_input_state inputs[2]) {
    auto* p = static_cast<DsLink*>(link);
    if (!p || !inputs) return GA_ERR_STATE;
    for (int i=0; i<2; ++i) {
        int result = md_run_frame(p->boards[i], &inputs[i]);
        if (result != GA_OK) return result;
    }
    return GA_OK;
}
} // namespace
extern "C" GA_EXPORT const ga_local_link* ga_query_local_link(uint32_t version, uint32_t size) {
    static const ga_local_link wireless{connect_ds,run_ds,disconnect_ds};
    return version == 1 && size == sizeof(wireless) ? &wireless : nullptr;
}
