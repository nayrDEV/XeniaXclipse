#!/usr/bin/env bash
# Host-side C++20 unit tests for selective pixel shader FP16 precision analysis.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

cat > "$TMP/ps_precision_test.cc" <<'CPP'
#include <cassert>
#include <vector>
#include "xenia/gpu/spirv_precision_analysis.h"

using namespace xe::gpu::ps_precision;

int main() {
  // 1. Pure lighting chain + UV fetch: r0 feeds tfetch, r1..r3 only feed color.
  {
    std::vector<OpRecord> ops;
    // addr 0: tfetch r1, r0 (UV in r0 -> r0 MUST be FP32, r1 safe!)
    OpRecord f0{};
    f0.address = 0;
    f0.is_fetch = true;
    f0.fetch_src_regs_mask = (1ull << 0);
    ops.push_back(f0);

    // addr 1: r2 = mul(r1, r3) (pure color lighting -> relaxed!)
    OpRecord a1{};
    a1.address = 1;
    a1.vector_active = true;
    a1.vector_dst_reg = 2;
    a1.vector_src_regs_mask = (1ull << 1) | (1ull << 3);
    ops.push_back(a1);

    // addr 2: oC0 = add(r2, r1) (writes color -> relaxed!)
    OpRecord a2{};
    a2.address = 2;
    a2.vector_active = true;
    a2.vector_writes_color = true;
    a2.vector_src_regs_mask = (1ull << 2) | (1ull << 1);
    ops.push_back(a2);

    auto plan = ComputePixelShaderPrecisionPlan(ops, 3, /*vPos=r7*/ (1ull << 7));
    assert(plan.eligible);
    assert(!plan.IsRegisterRelaxed(0));  // UV
    assert(!plan.IsRegisterRelaxed(7));  // vPos
    assert(plan.IsRegisterRelaxed(1));   // albedo sample
    assert(plan.IsRegisterRelaxed(2));   // lit color
    assert(plan.IsRegisterRelaxed(3));   // normal/light interpolant
    assert(plan.IsAluVectorRelaxed(1));
    assert(plan.IsAluVectorRelaxed(2));
  }

  // 2. Transitive backward propagation into UV computation (r4 -> r5 -> tfetch).
  {
    std::vector<OpRecord> ops;
    OpRecord a0{};
    a0.address = 0;
    a0.vector_active = true;
    a0.vector_dst_reg = 5;
    a0.vector_src_regs_mask = (1ull << 4);
    ops.push_back(a0);

    OpRecord f1{};
    f1.address = 1;
    f1.is_fetch = true;
    f1.fetch_src_regs_mask = (1ull << 5);
    ops.push_back(f1);

    // Unrelated pure color math on r6 -> oC0
    OpRecord a2{};
    a2.address = 2;
    a2.vector_active = true;
    a2.vector_writes_color = true;
    a2.vector_src_regs_mask = (1ull << 6);
    ops.push_back(a2);

    auto plan = ComputePixelShaderPrecisionPlan(ops, 3, 0);
    assert(plan.eligible);
    assert(!plan.IsRegisterRelaxed(4));
    assert(!plan.IsRegisterRelaxed(5));
    assert(!plan.IsAluVectorRelaxed(0));
    assert(plan.IsRegisterRelaxed(6));
    assert(plan.IsAluVectorRelaxed(2));
  }

  // 3. Shadow comparison sink (kSge on r1 vs r2 -> r3, then r3 * r4 -> oC0).
  //    Operands r1, r2 stay FP32; result r3 stays FP32 because sink writes r3,
  //    while final color combine oC0 = r3 * r4 stays relaxed!
  {
    std::vector<OpRecord> ops;
    OpRecord cmp{};
    cmp.address = 0;
    cmp.vector_active = true;
    cmp.vector_fp32_sink = true;
    cmp.vector_dst_reg = 3;
    cmp.vector_src_regs_mask = (1ull << 1) | (1ull << 2);
    ops.push_back(cmp);

    OpRecord col{};
    col.address = 1;
    col.vector_active = true;
    col.vector_writes_color = true;
    col.vector_src_regs_mask = (1ull << 3) | (1ull << 4);
    ops.push_back(col);

    auto plan = ComputePixelShaderPrecisionPlan(ops, 2, 0);
    assert(plan.eligible);
    assert(!plan.IsRegisterRelaxed(1));
    assert(!plan.IsRegisterRelaxed(2));
    assert(!plan.IsRegisterRelaxed(3));
    assert(!plan.IsAluVectorRelaxed(0));
    assert(plan.IsRegisterRelaxed(4));
    assert(plan.IsAluVectorRelaxed(1));
  }

  // 4. Scalar previous_scalar (ps) propagation: if a sink reads ps, scalar ops stay FP32.
  {
    std::vector<OpRecord> ops;
    OpRecord s0{};
    s0.address = 0;
    s0.scalar_active = true;
    s0.scalar_writes_ps = true;
    s0.scalar_src_regs_mask = (1ull << 10);
    ops.push_back(s0);

    OpRecord s1{};
    s1.address = 1;
    s1.scalar_active = true;
    s1.scalar_fp32_sink = true;
    s1.scalar_reads_ps = true;
    s1.scalar_writes_ps = true;
    ops.push_back(s1);

    auto plan = ComputePixelShaderPrecisionPlan(ops, 2, 0);
    assert(plan.eligible);
    assert(!plan.IsPreviousScalarRelaxed());
    assert(!plan.IsRegisterRelaxed(10));
    assert(!plan.IsAluScalarRelaxed(0));
    assert(!plan.IsAluScalarRelaxed(1));
  }

  return 0;
}
CPP

g++ -std=c++20 -Wall -Wextra -Werror \
  -I"$ROOT/emulator-core/src/main/cpp/xenia/src" \
  "$TMP/ps_precision_test.cc" -o "$TMP/ps_precision_test"
"$TMP/ps_precision_test"
echo "ps_precision_test: ALL PASSED"
