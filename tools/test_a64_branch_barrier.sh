#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cat > "$TMP_DIR/test_a64_branch_barrier.cc" <<'EOF'
#include <cassert>
#include <cstdio>
#include <vector>

#include "xenia/cpu/compiler/passes/cross_block_context_analysis.h"
#include "xenia/cpu/ppc/ppc_context_barrier_policy.h"

namespace cb = xe::cpu::compiler::passes::cross_block;
using xe::cpu::ppc::IsBranchSyncOpcode;
using xe::cpu::ppc::PPCOpcode;
using xe::cpu::ppc::ShouldEmitContextBarrierBeforeOpcode;

static void TestBranchBarrierPolicy() {
  // Branch opcodes tagged kSync: omitted in normal optimized release mode.
  for (PPCOpcode op : {PPCOpcode::bcx, PPCOpcode::bx, PPCOpcode::bclrx,
                       PPCOpcode::bcctrx}) {
    assert(IsBranchSyncOpcode(op));
    assert(!ShouldEmitContextBarrierBeforeOpcode(op, true, true, false, false,
                                                 false));
    // Retained when disabled, debugging, store_all_context, or keep_stores.
    assert(ShouldEmitContextBarrierBeforeOpcode(op, true, false, false, false,
                                                false));
    assert(ShouldEmitContextBarrierBeforeOpcode(op, true, true, true, false,
                                                false));
    assert(ShouldEmitContextBarrierBeforeOpcode(op, true, true, false, true,
                                                false));
    assert(ShouldEmitContextBarrierBeforeOpcode(op, true, true, false, false,
                                                true));
  }

  // Non-branch kSync opcodes ALWAYS keep their ContextBarrier.
  for (PPCOpcode op :
       {PPCOpcode::mfmsr, PPCOpcode::mtmsr, PPCOpcode::mtmsrd, PPCOpcode::sc}) {
    assert(!IsBranchSyncOpcode(op));
    assert(ShouldEmitContextBarrierBeforeOpcode(op, true, true, false, false,
                                                false));
  }

  // General (non-kSync) opcodes never emit a ContextBarrier.
  assert(!ShouldEmitContextBarrierBeforeOpcode(PPCOpcode::addi, false, true,
                                               false, false, false));
  assert(!ShouldEmitContextBarrierBeforeOpcode(PPCOpcode::addi, false, false,
                                               true, true, true));
}

static void TestCrossBlockDseAndLoopPromoWithoutBranchBarrier() {
  const cb::ContextLayout layout{};
  const uint32_t cr6_off = layout.cr_offset + 6 * 4;
  const uint32_t r5_off = layout.r_offset + 5 * 8;

  // 1. Cross-block DSE: two blocks where cr6 is written before a conditional
  //    branch and overwritten on both fall-through and target paths.
  auto make_dse_cfg = [&](bool with_barrier) {
    std::vector<cb::LivenessBlock> blocks(2);
    // Block 0: store cr6 (4x1B), [optional barrier], bcond -> block 1, store cr6 (4B), ret
    for (uint32_t b = 0; b < 4; ++b) {
      blocks[0].instrs.push_back(
          {cb::LivenessInstrKind::kStoreContext, cr6_off + b, 1, UINT32_MAX});
    }
    if (with_barrier) {
      blocks[0].instrs.push_back(
          {cb::LivenessInstrKind::kContextBarrier, 0, 0, UINT32_MAX});
    }
    blocks[0].instrs.push_back(
        {cb::LivenessInstrKind::kBranchCond, 0, 0, 1});
    // Fall-through overwrites all 4 bytes of cr6.
    for (uint32_t b = 0; b < 4; ++b) {
      blocks[0].instrs.push_back(
          {cb::LivenessInstrKind::kStoreContext, cr6_off + b, 1, UINT32_MAX});
    }
    blocks[0].instrs.push_back(
        {cb::LivenessInstrKind::kVolatile, 0, 0, UINT32_MAX});
    blocks[0].successors = {1};

    // Block 1: overwrites all 4 bytes of cr6, then returns.
    for (uint32_t b = 0; b < 4; ++b) {
      blocks[1].instrs.push_back(
          {cb::LivenessInstrKind::kStoreContext, cr6_off + b, 1, UINT32_MAX});
    }
    blocks[1].instrs.push_back(
        {cb::LivenessInstrKind::kVolatile, 0, 0, UINT32_MAX});
    return cb::SolveCrossBlockContextLiveness(blocks, layout, true, true);
  };

  auto dse_with = make_dse_cfg(true);
  for (size_t i = 0; i < 4; ++i) {
    assert(!dse_with.dead_store[0][i]);  // blocked by kContextBarrier
  }
  auto dse_without = make_dse_cfg(false);
  for (size_t i = 0; i < 4; ++i) {
    assert(dse_without.dead_store[0][i]);  // all 4 dead CR stores eliminated!
  }

  // 2. LoopContextPromotionPass: self-loop reading/writing r5 with back-edge.
  auto make_loop_cfg = [&](bool with_barrier) {
    std::vector<cb::LoopBlock> blocks(2);
    blocks[0].fallthrough_block = 1;
    blocks[0].instrs.push_back(
        {cb::LoopInstrKind::kOther, 0, 0, UINT32_MAX, false, false});

    blocks[1].fallthrough_block = UINT32_MAX;
    blocks[1].instrs.push_back(
        {cb::LoopInstrKind::kLoadContext, r5_off, 8, UINT32_MAX, false, false});
    blocks[1].instrs.push_back(
        {cb::LoopInstrKind::kStoreContext, r5_off, 8, UINT32_MAX, false, false});
    if (with_barrier) {
      blocks[1].instrs.push_back(
          {cb::LoopInstrKind::kContextBarrier, 0, 0, UINT32_MAX, false, false});
    }
    blocks[1].instrs.push_back(
        {cb::LoopInstrKind::kBranchCond, 0, 0, 1, false, false});
    cb::LoopAnalysisOptions opts{};
    return cb::SelectPromotableLoops(blocks, layout, opts);
  };

  assert(make_loop_cfg(true).empty());
  auto plans = make_loop_cfg(false);
  assert(plans.size() == 1);
  assert(plans[0].header == 1);
  assert(plans[0].promoted.size() == 1);
  assert(plans[0].promoted[0].offset == r5_off);
}

int main() {
  TestBranchBarrierPolicy();
  TestCrossBlockDseAndLoopPromoWithoutBranchBarrier();
  std::printf("test_a64_branch_barrier: ALL PASSED\n");
  return 0;
}
EOF

c++ -std=c++20 -O2 -Wall -Wextra -Werror \
    -fsanitize=address,undefined \
    -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
    "$TMP_DIR/test_a64_branch_barrier.cc" \
    -o "$TMP_DIR/test_a64_branch_barrier"

"$TMP_DIR/test_a64_branch_barrier"
