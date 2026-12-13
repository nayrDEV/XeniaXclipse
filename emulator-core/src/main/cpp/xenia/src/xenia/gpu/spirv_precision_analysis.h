/**
 ******************************************************************************
 * XeniaXclipse : Selective SPIR-V RelaxedPrecision (FP16) Pixel Shader Pass  *
 ******************************************************************************
 * Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause *
 *                                                                            *
 * Pure backward fixpoint FP32-sensitivity dataflow analysis for Xenos pixel  *
 * shaders. Proves which temporary registers and ALU operations only feed     *
 * color lighting / shading outputs (oC0..oC3) and never reach precision-     *
 * sensitive sinks (texture fetch UVs/LODs/gradients, vPos, oDepth, memexport,*
 * kills, predicates, address register a0, or float comparisons used for      *
 * shadow/depth testing).                                                     *
 ******************************************************************************
 */

#ifndef XENIA_GPU_SPIRV_PRECISION_ANALYSIS_H_
#define XENIA_GPU_SPIRV_PRECISION_ANALYSIS_H_

#include <cstdint>
#include <vector>

namespace xe {
namespace gpu {

class Shader;

namespace ps_precision {

constexpr uint32_t kMaxRegisters = 64u;
constexpr uint32_t kNoReg = 0xFFu;
constexpr uint32_t kMaxFixpointIterations = 64u;

constexpr uint8_t kRelaxedVectorBit = 1u << 0;
constexpr uint8_t kRelaxedScalarBit = 1u << 1;

// Compact instruction abstraction for pure host-testable backward dataflow.
struct OpRecord {
  uint32_t address = 0;
  bool is_fetch = false;

  // For fetches: registers consumed as coordinates / LOD / gradients.
  uint64_t fetch_src_regs_mask = 0;

  // For ALU vector half:
  bool vector_active = false;
  bool vector_fp32_sink = false;
  bool vector_writes_color = false;
  bool vector_writes_fp32_target = false;
  uint8_t vector_dst_reg = static_cast<uint8_t>(kNoReg);
  uint64_t vector_src_regs_mask = 0;
  bool vector_reads_ps = false;

  // For ALU scalar half:
  bool scalar_active = false;
  bool scalar_fp32_sink = false;
  bool scalar_writes_color = false;
  bool scalar_writes_fp32_target = false;
  uint8_t scalar_dst_reg = static_cast<uint8_t>(kNoReg);
  uint64_t scalar_src_regs_mask = 0;
  bool scalar_reads_ps = false;
  bool scalar_writes_ps = false;
};

struct PixelShaderPrecisionPlan {
  bool eligible = false;
  // Bit i == 1 means r[i] MUST stay strict FP32; bit i == 0 means r[i] is
  // proven pure color/lighting and safe for RelaxedPrecision (FP16).
  uint64_t fp32_regs_mask = ~uint64_t(0);
  bool fp32_previous_scalar = true;
  // Indexed by ucode instruction address (bit 0 = vector, bit 1 = scalar).
  std::vector<uint8_t> alu_relaxed;

  void Reset() {
    eligible = false;
    fp32_regs_mask = ~uint64_t(0);
    fp32_previous_scalar = true;
    alu_relaxed.clear();
  }

  bool IsRegisterRelaxed(uint32_t reg_index) const {
    return eligible && reg_index < kMaxRegisters &&
           ((fp32_regs_mask & (uint64_t(1) << reg_index)) == 0);
  }

  bool IsPreviousScalarRelaxed() const {
    return eligible && !fp32_previous_scalar;
  }

  bool IsAluVectorRelaxed(uint32_t address) const {
    return eligible && address < alu_relaxed.size() &&
           ((alu_relaxed[address] & kRelaxedVectorBit) != 0);
  }

  bool IsAluScalarRelaxed(uint32_t address) const {
    return eligible && address < alu_relaxed.size() &&
           ((alu_relaxed[address] & kRelaxedScalarBit) != 0);
  }
};

inline PixelShaderPrecisionPlan ComputePixelShaderPrecisionPlan(
    const std::vector<OpRecord>& ops, uint32_t address_count,
    uint64_t initial_fp32_regs_mask) {
  PixelShaderPrecisionPlan plan;
  if (ops.empty() || address_count == 0) {
    return plan;
  }

  uint64_t fp32_regs = initial_fp32_regs_mask;
  bool fp32_ps = false;

  // Seed direct FP32 sinks (texture coordinates, comparisons, kills, depth/a0).
  for (const OpRecord& op : ops) {
    if (op.is_fetch) {
      fp32_regs |= op.fetch_src_regs_mask;
      continue;
    }
    if (op.vector_active &&
        (op.vector_fp32_sink || op.vector_writes_fp32_target)) {
      fp32_regs |= op.vector_src_regs_mask;
      if (op.vector_reads_ps) {
        fp32_ps = true;
      }
      if (op.vector_dst_reg < kMaxRegisters) {
        fp32_regs |= (uint64_t(1) << op.vector_dst_reg);
      }
    }
    if (op.scalar_active &&
        (op.scalar_fp32_sink || op.scalar_writes_fp32_target)) {
      fp32_regs |= op.scalar_src_regs_mask;
      if (op.scalar_reads_ps) {
        fp32_ps = true;
      }
      if (op.scalar_dst_reg < kMaxRegisters) {
        fp32_regs |= (uint64_t(1) << op.scalar_dst_reg);
      }
      if (op.scalar_writes_ps) {
        fp32_ps = true;
      }
    }
  }

  // Backward fixpoint propagation across all registers and previous scalar.
  bool converged = false;
  for (uint32_t iter = 0; iter < kMaxFixpointIterations; ++iter) {
    const uint64_t prev_regs = fp32_regs;
    const bool prev_ps = fp32_ps;
    for (auto it = ops.rbegin(); it != ops.rend(); ++it) {
      const OpRecord& op = *it;
      if (op.is_fetch) {
        continue;
      }
      if (op.vector_active) {
        const bool dst_tainted =
            op.vector_fp32_sink || op.vector_writes_fp32_target ||
            (op.vector_dst_reg < kMaxRegisters &&
             ((fp32_regs & (uint64_t(1) << op.vector_dst_reg)) != 0));
        if (dst_tainted) {
          fp32_regs |= op.vector_src_regs_mask;
          if (op.vector_reads_ps) {
            fp32_ps = true;
          }
        }
      }
      if (op.scalar_active) {
        const bool dst_tainted =
            op.scalar_fp32_sink || op.scalar_writes_fp32_target ||
            (op.scalar_writes_ps && fp32_ps) ||
            (op.scalar_dst_reg < kMaxRegisters &&
             ((fp32_regs & (uint64_t(1) << op.scalar_dst_reg)) != 0));
        if (dst_tainted) {
          fp32_regs |= op.scalar_src_regs_mask;
          if (op.scalar_reads_ps) {
            fp32_ps = true;
          }
        }
      }
    }
    if (fp32_regs == prev_regs && fp32_ps == prev_ps) {
      converged = true;
      break;
    }
  }
  if (!converged) {
    return plan;
  }

  plan.eligible = true;
  plan.fp32_regs_mask = fp32_regs;
  plan.fp32_previous_scalar = fp32_ps;
  plan.alu_relaxed.assign(address_count, 0u);
  std::vector<bool> seen(address_count, false);

  for (const OpRecord& op : ops) {
    if (op.is_fetch || op.address >= address_count) {
      continue;
    }
    uint8_t flags = 0u;
    if (op.vector_active && !op.vector_fp32_sink &&
        !op.vector_writes_fp32_target) {
      const bool dst_safe_reg =
          op.vector_dst_reg < kMaxRegisters &&
          ((fp32_regs & (uint64_t(1) << op.vector_dst_reg)) == 0);
      if (op.vector_writes_color || dst_safe_reg) {
        flags |= kRelaxedVectorBit;
      }
    }
    if (op.scalar_active && !op.scalar_fp32_sink &&
        !op.scalar_writes_fp32_target && !fp32_ps) {
      const bool dst_safe_reg =
          op.scalar_dst_reg < kMaxRegisters &&
          ((fp32_regs & (uint64_t(1) << op.scalar_dst_reg)) == 0);
      if (op.scalar_writes_color || dst_safe_reg || op.scalar_writes_ps) {
        flags |= kRelaxedScalarBit;
      }
    }
    if (seen[op.address]) {
      // Intersect if an instruction address is reachable from multiple execs.
      plan.alu_relaxed[op.address] &= flags;
    } else {
      plan.alu_relaxed[op.address] = flags;
      seen[op.address] = true;
    }
  }
  return plan;
}

}  // namespace ps_precision

void AnalyzePixelShaderPrecision(
    const Shader& shader, uint32_t param_gen_interpolator,
    ps_precision::PixelShaderPrecisionPlan& out);

}  // namespace gpu
}  // namespace xe

#endif  // XENIA_GPU_SPIRV_PRECISION_ANALYSIS_H_
