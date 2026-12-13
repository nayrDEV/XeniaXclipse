/**
 ******************************************************************************
 * XeniaXclipse : Selective SPIR-V RelaxedPrecision (FP16) Pixel Shader Pass  *
 ******************************************************************************
 * Copyright 2026 XeniaXclipse Authors. SPDX-License-Identifier: BSD-3-Clause *
 ******************************************************************************
 */

#include "xenia/gpu/spirv_precision_analysis.h"

#include <cstdint>
#include <vector>

#include "xenia/gpu/shader.h"
#include "xenia/gpu/ucode.h"

namespace xe {
namespace gpu {

namespace {

using ucode::AluScalarOpcode;
using ucode::AluVectorOpcode;
using ucode::ControlFlowOpcode;
using ucode::FetchOpcode;

bool IsVectorOpcodeFp32Sink(AluVectorOpcode opcode) {
  switch (opcode) {
    case AluVectorOpcode::kSeq:
    case AluVectorOpcode::kSgt:
    case AluVectorOpcode::kSge:
    case AluVectorOpcode::kSne:
    case AluVectorOpcode::kCndEq:
    case AluVectorOpcode::kCndGe:
    case AluVectorOpcode::kCndGt:
    case AluVectorOpcode::kCube:
    case AluVectorOpcode::kSetpEqPush:
    case AluVectorOpcode::kSetpNePush:
    case AluVectorOpcode::kSetpGtPush:
    case AluVectorOpcode::kSetpGePush:
    case AluVectorOpcode::kKillEq:
    case AluVectorOpcode::kKillGt:
    case AluVectorOpcode::kKillGe:
    case AluVectorOpcode::kKillNe:
    case AluVectorOpcode::kMaxA:
      return true;
    default:
      return false;
  }
}

bool IsScalarOpcodeFp32Sink(AluScalarOpcode opcode) {
  switch (opcode) {
    case AluScalarOpcode::kSeqs:
    case AluScalarOpcode::kSgts:
    case AluScalarOpcode::kSges:
    case AluScalarOpcode::kSnes:
    case AluScalarOpcode::kMaxAs:
    case AluScalarOpcode::kMaxAsf:
    case AluScalarOpcode::kSetpEq:
    case AluScalarOpcode::kSetpNe:
    case AluScalarOpcode::kSetpGt:
    case AluScalarOpcode::kSetpGe:
    case AluScalarOpcode::kSetpInv:
    case AluScalarOpcode::kSetpPop:
    case AluScalarOpcode::kSetpClr:
    case AluScalarOpcode::kSetpRstr:
    case AluScalarOpcode::kKillsEq:
    case AluScalarOpcode::kKillsGt:
    case AluScalarOpcode::kKillsGe:
    case AluScalarOpcode::kKillsNe:
    case AluScalarOpcode::kKillsOne:
      return true;
    default:
      return false;
  }
}

bool DoesScalarOpcodeReadPrev(AluScalarOpcode opcode) {
  switch (opcode) {
    case AluScalarOpcode::kAddsPrev:
    case AluScalarOpcode::kMulsPrev:
    case AluScalarOpcode::kMulsPrev2:
    case AluScalarOpcode::kSubsPrev:
    case AluScalarOpcode::kRetainPrev:
      return true;
    default:
      return false;
  }
}

uint64_t CollectRegisterOperandMask(const InstructionOperand* operands,
                                    uint32_t count, bool& has_relative) {
  uint64_t mask = 0;
  for (uint32_t i = 0; i < count; ++i) {
    if (operands[i].storage_source != InstructionStorageSource::kRegister) {
      continue;
    }
    if (operands[i].storage_addressing_mode !=
        InstructionStorageAddressingMode::kAbsolute) {
      has_relative = true;
      continue;
    }
    if (operands[i].storage_index < ps_precision::kMaxRegisters) {
      mask |= (uint64_t(1) << operands[i].storage_index);
    } else {
      has_relative = true;
    }
  }
  return mask;
}

void ClassifyResultTarget(const InstructionResult& result, bool& writes_color,
                          bool& writes_fp32_target, uint8_t& dst_reg) {
  writes_color = false;
  writes_fp32_target = false;
  dst_reg = static_cast<uint8_t>(ps_precision::kNoReg);
  if (!result.GetUsedWriteMask()) {
    return;
  }
  switch (result.storage_target) {
    case InstructionStorageTarget::kNone:
      break;
    case InstructionStorageTarget::kRegister:
      if (result.storage_addressing_mode !=
              InstructionStorageAddressingMode::kAbsolute ||
          result.storage_index >= ps_precision::kMaxRegisters) {
        writes_fp32_target = true;
      } else {
        dst_reg = static_cast<uint8_t>(result.storage_index);
      }
      break;
    case InstructionStorageTarget::kColor:
      writes_color = true;
      break;
    default:
      writes_fp32_target = true;
      break;
  }
}

}  // namespace

void AnalyzePixelShaderPrecision(
    const Shader& shader, uint32_t param_gen_interpolator,
    ps_precision::PixelShaderPrecisionPlan& out) {
  out.Reset();

  if (shader.type() != xenos::ShaderType::kPixel || shader.writes_depth() ||
      shader.memexport_eM_written() != 0 ||
      shader.uses_register_dynamic_addressing() ||
      !shader.writes_color_targets() ||
      shader.register_static_address_bound() > ps_precision::kMaxRegisters) {
    return;
  }

  const std::vector<uint32_t>& ucode = shader.ucode_data();
  const uint32_t address_count = static_cast<uint32_t>(ucode.size() / 3u);
  if (address_count == 0) {
    return;
  }

  std::vector<ps_precision::OpRecord> ops;
  ops.reserve(address_count);

  for (uint32_t i = 0; i < shader.cf_pair_index_bound(); ++i) {
    ucode::ControlFlowInstruction cf_ab[2];
    ucode::UnpackControlFlowInstructions(ucode.data() + i * 3u, cf_ab);
    for (const auto& cf : cf_ab) {
      const ControlFlowOpcode opcode = cf.opcode();
      if (!ucode::IsControlFlowOpcodeExec(opcode)) {
        continue;
      }
      uint32_t sequence = cf.exec.sequence();
      for (uint32_t k = 0; k < cf.exec.count(); ++k, sequence >>= 2) {
        const uint32_t address = cf.exec.address() + k;
        if (address >= address_count) {
          continue;
        }
        const uint32_t* op_ptr = ucode.data() + address * 3u;
        if (sequence & 1u) {
          const auto& fetch_op =
              *reinterpret_cast<const ucode::FetchInstruction*>(op_ptr);
          const FetchOpcode fetch_opcode = fetch_op.opcode();
          if (fetch_opcode == FetchOpcode::kVertexFetch) {
            // Unexpected in a pixel shader; bail out conservatively.
            return;
          }
          ParsedTextureFetchInstruction tfetch{};
          ParseTextureFetchInstruction(fetch_op.texture_fetch(), tfetch);
          ps_precision::OpRecord rec;
          rec.address = address;
          rec.is_fetch = true;
          bool has_relative = false;
          rec.fetch_src_regs_mask = CollectRegisterOperandMask(
              tfetch.operands, static_cast<uint32_t>(tfetch.operand_count),
              has_relative);
          if (has_relative) {
            return;
          }
          ops.push_back(rec);
          continue;
        }

        ParsedAluInstruction alu{};
        ParseAluInstruction(
            *reinterpret_cast<const ucode::AluInstruction*>(op_ptr),
            shader.type(), alu);
        if (alu.IsNop()) {
          continue;
        }

        ps_precision::OpRecord rec;
        rec.address = address;
        rec.is_fetch = false;

        const bool vector_changes_state =
            ucode::GetAluVectorOpcodeInfo(alu.vector_opcode).changed_state;
        const bool vector_used =
            alu.vector_and_constant_result.GetUsedResultComponents() != 0 ||
            vector_changes_state;
        if (vector_used) {
          rec.vector_active = true;
          bool vec_rel = false;
          const uint32_t vec_op_count =
              alu.vector_opcode == AluVectorOpcode::kCube
                  ? 1u
                  : static_cast<uint32_t>(alu.vector_operand_count);
          rec.vector_src_regs_mask = CollectRegisterOperandMask(
              alu.vector_operands, vec_op_count, vec_rel);
          rec.vector_fp32_sink =
              vec_rel || IsVectorOpcodeFp32Sink(alu.vector_opcode);
          ClassifyResultTarget(alu.vector_and_constant_result,
                               rec.vector_writes_color,
                               rec.vector_writes_fp32_target,
                               rec.vector_dst_reg);
        }

        const bool scalar_retains =
            alu.scalar_opcode == AluScalarOpcode::kRetainPrev;
        const bool scalar_changes_state =
            ucode::GetAluScalarOpcodeInfo(alu.scalar_opcode).changed_state;
        const bool scalar_used =
            !scalar_retains ||
            alu.scalar_result.GetUsedWriteMask() != 0 ||
            scalar_changes_state;
        if (scalar_used) {
          rec.scalar_active = true;
          bool sca_rel = false;
          rec.scalar_src_regs_mask = CollectRegisterOperandMask(
              alu.scalar_operands,
              static_cast<uint32_t>(alu.scalar_operand_count), sca_rel);
          rec.scalar_reads_ps = DoesScalarOpcodeReadPrev(alu.scalar_opcode);
          rec.scalar_writes_ps = !scalar_retains;
          rec.scalar_fp32_sink =
              sca_rel || IsScalarOpcodeFp32Sink(alu.scalar_opcode);
          ClassifyResultTarget(alu.scalar_result, rec.scalar_writes_color,
                               rec.scalar_writes_fp32_target,
                               rec.scalar_dst_reg);
        }

        ops.push_back(rec);
      }
    }
  }

  uint64_t initial_fp32 = 0;
  if (param_gen_interpolator < ps_precision::kMaxRegisters) {
    initial_fp32 |= (uint64_t(1) << param_gen_interpolator);
  }
  out = ps_precision::ComputePixelShaderPrecisionPlan(ops, address_count,
                                                      initial_fp32);
}

}  // namespace gpu
}  // namespace xe
