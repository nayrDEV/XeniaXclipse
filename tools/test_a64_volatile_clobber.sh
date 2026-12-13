#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

cat > "$TMP/test_a64_volatile_clobber.cc" << 'EOF'
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <vector>

#include "xenia/cpu/compiler/passes/cross_block_context_analysis.h"
#include "xenia/cpu/compiler/passes/volatile_gpr_clobber.h"

namespace vc = xe::cpu::compiler::passes::volatile_clobber;
namespace cb = xe::cpu::compiler::passes::cross_block;

static cb::LoopBlock MakeHotLoopBlock(bool precise, bool has_possible_mmio,
                                      bool mid_block_preempt) {
  cb::ContextLayout layout;
  cb::LoopBlock blk;
  blk.fallthrough_block = UINT32_MAX;

  // 0. Block-head CHECK_PREEMPT (injected by PreemptCheckInjectionPass).
  {
    cb::LoopInstr ins;
    ins.kind = cb::LoopInstrKind::kCheckPreempt;
    ins.clobbers_volatile_gprs =
        vc::LoopInstrClobbersVolatileGprs(true, true, /*at_block_head=*/true,
                                          precise);
    blk.instrs.push_back(ins);
  }

  // 1..5. Five hot guest GPRs r4..r8 read and written in the loop body.
  for (uint32_t reg = 4; reg <= 8; ++reg) {
    const uint32_t off = layout.r_offset + reg * 8u;
    cb::LoopInstr ld;
    ld.kind = cb::LoopInstrKind::kLoadContext;
    ld.offset = off;
    ld.size = 8u;
    blk.instrs.push_back(ld);

    cb::LoopInstr st;
    st.kind = cb::LoopInstrKind::kStoreContext;
    st.offset = off;
    st.size = 8u;
    blk.instrs.push_back(st);
  }

  // 6. A 32-bit guest memory load inside the loop body.
  {
    cb::LoopInstr mem;
    mem.kind = cb::LoopInstrKind::kMemory;
    const uint16_t flags =
        has_possible_mmio ? vc::kLoadStoreFlagPossibleMmio : 0u;
    const bool raw_clobber = vc::LoadStore32ClobbersVolatileGprs(
        /*is_32bit_candidate=*/true, flags, precise,
        /*emit_inline_mmio_checks=*/false);
    mem.clobbers_volatile_gprs = vc::LoopInstrClobbersVolatileGprs(
        raw_clobber, /*is_check_preempt=*/false, /*at_block_head=*/false,
        precise);
    blk.instrs.push_back(mem);
  }

  if (mid_block_preempt) {
    cb::LoopInstr mid;
    mid.kind = cb::LoopInstrKind::kCheckPreempt;
    mid.clobbers_volatile_gprs = vc::LoopInstrClobbersVolatileGprs(
        true, /*is_check_preempt=*/true, /*at_block_head=*/false, precise);
    blk.instrs.push_back(mid);
  }

  // Back-edge to block 0.
  {
    cb::LoopInstr br;
    br.kind = cb::LoopInstrKind::kBranchCond;
    br.target_block = 0u;
    blk.instrs.push_back(br);
  }

  return blk;
}

int main() {
  // 1. Is32BitLoadStoreMmioCandidate matrix.
  assert(vc::Is32BitLoadStoreMmioCandidate(true, false, false, true, false, false));
  assert(!vc::Is32BitLoadStoreMmioCandidate(true, false, false, false, true, true));
  assert(vc::Is32BitLoadStoreMmioCandidate(false, true, false, false, true, false));
  assert(!vc::Is32BitLoadStoreMmioCandidate(false, true, false, true, false, true));
  assert(vc::Is32BitLoadStoreMmioCandidate(false, false, true, false, false, true));
  assert(!vc::Is32BitLoadStoreMmioCandidate(false, false, true, true, true, false));
  assert(!vc::Is32BitLoadStoreMmioCandidate(false, false, false, true, true, true));

  // 2. LoadStore32ClobbersVolatileGprs: non-MMIO 32-bit does not clobber in
  //    precise mode, but always clobbers when inline checks, MMIO bit, or
  //    legacy mode are active.
  assert(!vc::LoadStore32ClobbersVolatileGprs(true, 0u, true, false));
  assert(!vc::LoadStore32ClobbersVolatileGprs(true, 0x3u, true, false));  // swap+noskew
  assert(vc::LoadStore32ClobbersVolatileGprs(true, vc::kLoadStoreFlagPossibleMmio,
                                             true, false));
  assert(vc::LoadStore32ClobbersVolatileGprs(true, 0u, true, true));   // inline checks
  assert(vc::LoadStore32ClobbersVolatileGprs(true, 0u, false, false)); // legacy A/B off
  assert(!vc::LoadStore32ClobbersVolatileGprs(false, vc::kLoadStoreFlagPossibleMmio,
                                              true, true));

  // 3. ShouldEmitMmioAwareLoadStore32: race-free snapshot contract.
  //    Even if live accessed_mmio flips true mid-compile, precise mode obeys
  //    the pre-RA snapshot bit strictly.
  assert(!vc::ShouldEmitMmioAwareLoadStore32(0u, true, true));
  assert(vc::ShouldEmitMmioAwareLoadStore32(vc::kLoadStoreFlagPossibleMmio, true,
                                           false));
  assert(vc::ShouldEmitMmioAwareLoadStore32(0u, false, true));
  assert(!vc::ShouldEmitMmioAwareLoadStore32(0u, false, false));

  // 4. LoopInstrClobbersVolatileGprs: only head-of-block CHECK_PREEMPT is
  //    exempted in precise mode.
  assert(!vc::LoopInstrClobbersVolatileGprs(true, true, true, true));
  assert(vc::LoopInstrClobbersVolatileGprs(true, true, false, true));
  assert(vc::LoopInstrClobbersVolatileGprs(true, true, true, false));
  assert(vc::LoopInstrClobbersVolatileGprs(true, false, true, true));
  assert(!vc::LoopInstrClobbersVolatileGprs(false, false, false, false));

  // 5. Integration with SelectPromotableLoops:
  //    5 hot GPRs + head CHECK_PREEMPT + 32-bit guest load.
  cb::ContextLayout layout;
  cb::LoopAnalysisOptions opts;
  opts.promote_vec128 = true;
  opts.defer_stores_across_memory = false;
  opts.max_regs = 6u;

  // 5a. Legacy mode -> clobbers_volatile_gprs=true -> capped at 3 GPRs.
  {
    std::vector<cb::LoopBlock> blocks = {
        MakeHotLoopBlock(/*precise=*/false, /*has_possible_mmio=*/false,
                         /*mid_block_preempt=*/false)};
    const auto plans = cb::SelectPromotableLoops(blocks, layout, opts);
    assert(plans.size() == 1u);
    assert(plans[0].clobbers_volatile_gprs == true);
    assert(plans[0].promoted.size() == 3u);
  }

  // 5b. Precise mode (non-MMIO load + head CHECK_PREEMPT) -> 5 GPRs promoted!
  {
    std::vector<cb::LoopBlock> blocks = {
        MakeHotLoopBlock(/*precise=*/true, /*has_possible_mmio=*/false,
                         /*mid_block_preempt=*/false)};
    const auto plans = cb::SelectPromotableLoops(blocks, layout, opts);
    assert(plans.size() == 1u);
    assert(plans[0].clobbers_volatile_gprs == false);
    assert(plans[0].promoted.size() == 5u);
  }

  // 5c. Precise mode WITH LOAD_STORE_POSSIBLE_MMIO -> safely stays capped at 3.
  {
    std::vector<cb::LoopBlock> blocks = {
        MakeHotLoopBlock(/*precise=*/true, /*has_possible_mmio=*/true,
                         /*mid_block_preempt=*/false)};
    const auto plans = cb::SelectPromotableLoops(blocks, layout, opts);
    assert(plans.size() == 1u);
    assert(plans[0].clobbers_volatile_gprs == true);
    assert(plans[0].promoted.size() == 3u);
  }

  // 5d. Precise mode WITH mid-block CHECK_PREEMPT -> safely stays capped at 3.
  {
    std::vector<cb::LoopBlock> blocks = {
        MakeHotLoopBlock(/*precise=*/true, /*has_possible_mmio=*/false,
                         /*mid_block_preempt=*/true)};
    const auto plans = cb::SelectPromotableLoops(blocks, layout, opts);
    assert(plans.size() == 1u);
    assert(plans[0].clobbers_volatile_gprs == true);
    assert(plans[0].promoted.size() == 3u);
  }

  std::puts("test_a64_volatile_clobber: ALL PASSED");
  return 0;
}
EOF

c++ -std=c++20 -Wall -Wextra -Werror -fsanitize=address,undefined \
    -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
    "$TMP/test_a64_volatile_clobber.cc" -o "$TMP/test_a64_volatile_clobber"
"$TMP/test_a64_volatile_clobber"
