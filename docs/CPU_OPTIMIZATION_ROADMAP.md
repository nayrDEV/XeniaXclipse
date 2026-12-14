# Roadmap de Otimizações de CPU / JIT / Scheduler

> **Status:** Fase B de CPU/Scheduler/SharedMemory já concluída e verificada no Galaxy A55 (commit `bbff232d5`), além das correções de sincronização/áudio do Portal GOD na Fase D (commit `77558bec9`). Este documento registra o que foi feito e os próximos alvos de **CPU / JIT `a64` / Scheduler / Áudio**.

---

## 1. Hardware & Baseline Medido no Exynos 1480 (Galaxy A55)

- **Topologia:** `4× Cortex-A55 @ 2.05 GHz` (Little, `cpu0..3`) + `4× Cortex-A78 @ 2.75 GHz` (Big, `cpu4..7`).
- **Extensões ISA suportadas em todos os 8 núcleos:** `atomics` (LSE), `lrcpc`, `crc32`, `aes`, `pmull`, `sha1`, `sha2`, `asimddp` (DotProd).
- **Build nativa (`emulator-core/build.gradle`):** `-O3` em Release e `-DXENDROID_ARM64_MARCH=armv8.2-a`.

### O que já foi implementado e validado em hardware

1. **Afinidade Big/Little global para Exynos (`ShouldPinGuestCpuToBigCores` — commit `bbff232d5`):**
   - `xclipse_hal/xclipse_cpu_affinity.{h,cc}` + `kernel/guest_scheduler.cc`: em SoCs Exynos com `≥ 4` núcleos Big/Prime (Exynos 1480/2200/2400/2500), fixa **todos os 6 threads `Guest CPU 0..5`** nos núcleos Big/Prime (`cpu4..7`), enquanto **todos os workers `Guest I/O`** e `VulkanPipelineCache::CreationThread` ficam nos núcleos Little (`cpu0..3`).
   - `GPU Commands` e `GPU Submit` (com `XclipseAdpfSession`, alvo `16,67 ms`) ficam nos núcleos Big (`cpu4..7`).
   - **Impacto medido:** eliminou o estrangulamento em que a thread principal de vários jogos (ex.: `Guest CPU 2` em NFS Most Wanted, `62%` de CPU) ficava presa em núcleos in-order Cortex-A55 enquanto núcleos A78 ficavam ociosos. Verificado via `ps -T` no Galaxy A55.
2. **Hoisting de uploads `SharedMemory` não usados no submission (`shm_hoist_unused_in_submission` — commit `bbff232d5`):**
   - `gpu/shared_memory.cc`: marca atomicamente páginas usadas dentro do submission atual em `MakeRangeValid` e restringe a invalidação mid-pass apenas às páginas realmente lidas naquele submission (default `true`, matematicamente exato).
   - **Impacto medido no NFS Most Wanted (corrida na pista):** quebras de render pass por `shared_memory` caíram de **`125,6 → 44,5 / frame` (-64,6%)**, `rp_begins` **`160 → 84 / frame` (-47,5%)** e `1600×1600` shadow pass **`73,2 → 9,8 passes` (`1,89 → 0,89 ms`)**.
3. **Estabilização de Startup/Relaunch de Áudio & Atomics no Portal: Still Alive (`58410960` — commit `77558bec9`):**
   - `AppChooser_360.dll` dispara duas threads de XAudio (`XThread000A` CPU 4 + `XThread000B` CPU 5) que travavam intermitentemente em spinlock (`lr=8A013E94`) durante a intro/relaunch sob `a64_native_reserved_ops=true` e bursts de `apu_pump_topup`.
   - Quirk específico para `0x58410960` (`a64_native_reserved_ops=false`, `apu_pump_topup=false`, `apu_adaptive_queue=false`) elevou a taxa de boot completo GOD→Menu 3D de `1/6` para **`5/5` (100%)** sem perda de FPS (`29,9 FPS` cravados na Câmara 00).
4. **Rastreamento preciso de clobber de GPRs voláteis (`a64_precise_load_clobber` — default `true`):**
   - **Problema encontrado:** `RegisterAllocationPass::ClobbersVolatileGprs()` marcava **todo** `LOAD`/`LOAD_OFFSET`/`STORE`/`STORE_OFFSET` de 32 bits como destrutivo para `x5–x13` mesmo com `emit_inline_mmio_checks=false`, e `LoopContextPromotionPass` penalizava o limite de GPRs fixados (`5 → 3`) por causa de `lwz`/`stw` comuns e de `OPCODE_CHECK_PREEMPT` no início do bloco.
   - **Implementação (race-free):** `hir::LOAD_STORE_POSSIBLE_MMIO` (`opcodes.h`) + `StampPossibleMmioFlags()` em `ppc_translator.cc` (snapshot único de `InfoCacheFlags::accessed_mmio` antes de `Compiler::Compile`) + helper puro `volatile_gpr_clobber.h` compartilhado entre `RegisterAllocationPass`, `LoopContextPromotionPass` e `a64_seq_memory.cc`, validado com ASan/UBSan em `tools/test_a64_volatile_clobber.sh` (**ALL PASSED**). Props de diagnóstico: `debug.xendroid.a64_precise_load_clobber` e `debug.xendroid.a64_ra_stats`.
   - **Medições reais no Galaxy A55 (`0` vs `1`):**
     - **The Sims 3 (14.000 funções PowerPC):** `gpr_vol` (`x5–x13`) **`75,5% → 98,3%`** (`gpr_callee` `-93,0%`: `535.787 → 37.330`); `gpr_spills` **`1.356 → 177` (`-87,0%`)**; `gpr_remat` **`2.193 → 410` (`-81,3%`)**; spills+remats totais **`3.549 → 587` (`-83,5%`)**.
     - **Gears of War 1 (12.000 funções PowerPC, Ato 1 cela 3D):** `gpr_vol` **`70,7% → 97,9%`** (`gpr_callee` `-92,8%`: `427.390 → 30.752`); `gpr_spills` **`263 → 12` (`-95,4%`)**; `gpr_remat` **`951 → 29` (`-97,0%`)**; spills+remats totais **`1.214 → 41` (`-96,6%`)**. Imagem 100% idêntica (`30,00 FPS` cravados, `Guest CPU 3` `81,8%` vs `81,9%` @ `2016 MHz`).
   - **Conclusão de engenharia:** intra-block GPR spills representavam apenas `~0,08–0,16%` das alocações totais.
5. **Mordida 2 — LSE atomics no HLE sync inline, `a64_perf_map=false` em Release e `<profileable>` (commit `3ecca50c5`):**
   - `a64_emitter.cc` (`TryEmitInlineHleSync`): usa instruções ARMv8.1 LSE (`casal` / `ldaddal` preservando semântica Acquire-Release) em `RtlEnterCriticalSection`, `RtlTryEnterCriticalSection`, `RtlLeaveCriticalSection`, `KeAcquireSpinLockAtRaisedIrql` e `KfAcquireSpinLock` quando `kA64EmitLSE` está ativo (com fallback LL/SC intacto).
   - `a64_code_cache.cc`: muda default de `a64_perf_map` para `false` (overridable via `debug.xendroid.a64_perf_map=1`) e faz flush em lote a cada 128 funções, eliminando >18.000 syscalls `write()` no boot Release.
   - `AndroidManifest.xml`: `<profileable android:enabled="true" android:shell="true" />` desbloqueou `simpleperf stat` e `simpleperf record` (PMU de hardware + símbolos `libe.so` e JIT `perf-<pid>.map`) em APKs Release `-O3` sem root nem perda de saves.
6. **Mordida 3 — Remoção de `OPCODE_CONTEXT_BARRIER` redundante antes de branches PPC (`a64_omit_branch_context_barrier`, default `true`) + fix de overlap em `DelayCountdownCollapsePass`:**
   - **Causa raiz descoberta via `simpleperf` + `fndump`:** `ppc_opcode_table_gen.cc` marca `bcx`/`bx`/`bclrx`/`bcctrx` como `PPCOpcodeType::kSync` (para save-states em `StepToGuestSafePoint`), e `ppc_hir_builder.cc` emitia `ContextBarrier()` antes de **todo** branch em Release. Isso silenciosamente travava **4 passes ao mesmo tempo**:
     1. `ContextPromotionPass` não fazia forwarding de CR/GPR antes de `bcx`/`bclrx`/`bcctrx` (`ldrb` extra em todo branch condicional);
     2. `DeadContextStoreEliminationPass` resetava `live = all_tracked` antes de todo branch;
     3. `LoopContextPromotionPass` desqualificava **literalmente 100%** dos loops PPC (`0` loops promovidos em 12–18 mil funções!);
     4. `DelayCountdownCollapsePass` rejeitava o loop de espera da GPU do GOW1 (`8222F47C`, `24–35%` de toda a CPU) por causa do `load_context` extra e de dois stores counter-derived sobrepostos em `r11`.
   - **Implementação:** helper puro `ppc/ppc_context_barrier_policy.h` (mantém `ContextBarrier` em `mfmsr`/`mtmsr`/`mtmsrd`/`sc` e em modos debug/`KEEP_CONTEXT_STORES`; omite apenas em `bcx`/`bx`/`bclrx`/`bcctrx` pois calls/returns já carregam `OPCODE_FLAG_VOLATILE`), fix em `delay_countdown_collapse_pass.cc` para permitir stores counter-derived sobrepostos preservando ordem (rejeitando ainda overlap com stores invariantes), props live `debug.xendroid.a64_omit_branch_barrier` / `a64_loop_promo` / `a64_delay_collapse`, e teste ASan/UBSan `tools/test_a64_branch_barrier.sh` (**ALL PASSED**).
   - **Medições reais no Galaxy A55 (`simpleperf stat` + `record`, resfriado ≤ 50 °C entre rodadas):**
     - **Gears of War 1 (Ato 1 cela 3D parada, 30,00 FPS cravados, visual idêntico):**
       - `A64LoopPromoStats`: **`0 → 3.500+ loops promovidos`** (`cap5=3429` [98,0% com teto 5 graças à Mordida 1!], `cap3=71`, `promoted_gprs=8.053`).
       - `DelayCollapse`: colapsou `8222F47C` (`sled=8 ctx_fixups=3`), expondo o busy-wait da GPU em `8222F460` (`89,5%` de espera no menu, `35,26%` dos ciclos totais no Ato 1, assinatura XXH3 `997C9AAB10870430`).
       - `A64RAStats` (12.000 funções): alocações de GPR caíram `1.445.003 → 1.334.297` (**`-7,7%`**).
       - `fndump` das 4 funções mais quentes: `ldrb` caiu **`-40%` a `-45%`** (`15→9`, `14→8`, `56→34`, `18→11`).
       - PMU 8s (`A_baseline` → `B_no_barrier` → `C_full_bite3`): IPC **`1,38 → 1,83 → 1,86`**; `L1-icache-load-misses:u` **`110,27M (3,43%) → 108,08M (2,96%) → 104,27M (2,82%)`** (**`-17,8%` na taxa de miss L1i**); `LoopContextPromotionPass` isolado (`B → C`) cortou `L1-dcache-loads:u` em **`-4,4%`** (`8,31B → 7,94B`) e `L1-icache-misses` em **`-3,5%`**.
     - **NFS Most Wanted 2005 (`454107D9`, 60,00 FPS cravados, visual idêntico):**
       - `A64LoopPromoStats`: **`0 → 3.500+ loops promovidos`** (`cap5=2675`, `cap3=825`, `promoted_gprs=8.369`).
       - `A64RAStats` (10.000 funções): alocações de GPR caíram `974.633 → 890.722` (**`-8,6%`**).
       - PMU 8s: IPC **`2,67 → 2,87`**, taxa de miss L1i **`1,08% → 0,98%` (`-9,3%`)**, `GPU Commands` CPU **`13,6% → 10,8%`**.
   - **Descobertas acionáveis para Mordidas 4+:**
     1. **`SpinPark` no GOW1 (`8222F460:997C9AAB10870430`) e NFS MW (`825A5D18:0DC1A595665D1133`)** — **CONCLUÍDO na Mordida 4!**
     2. **Inchaço ARM64 (`mov wN, wN`, `preferred_reg` bug no RA, `LOAD_OFFSET/STORE_OFFSET` offset=0, `SINGLE_BITS_TO_DOUBLE` NaN fixup)**: `fndump_825EF0E8.txt` tem `316` `mov wN, wN` inúteis e `199×` `fcmp+b.vs+ubfx+bfi`.
     3. **`DeadContextStoreEliminationPass` vs `kMemory` para CRs**: `kMemory` ainda força `live = all_tracked` em `cr0..cr7`, impedindo a fusão `cmp + b.cc` (`ConsumeFusedCompareBranch`).
     4. **`[linker]tlsdesc_resolver_dynamic` + `gettid()`** em `PreemptCurrentFiber`: `3–5%` de CPU no NFS MW / `~2%` no GOW1.
7. **Mordida 4 — `SpinPark` em Direct3D GPU-waits para GOW1 e NFS Most Wanted 2005 + entry-hook para XDK sem `db16cyc`:**
   - **Implementação:** exportou `IsSpinParkGuestFunction` e `SpinWaitParkThunk` (`a64_sequences.h` / `a64_seq_memory.cc`, zero duplicação); `A64Emitter::Emit` aplica o hook `SpinWaitParkThunk` na entrada de funções listadas em `spin_park_guest_functions` que não possuem `OPCODE_SPIN_BACKOFF` interno (caso do XDK 2005 do NFS MW `825A5D18`). Promovidos os quirks assinados por XXH3 em `game_quirks.cc` para **GOW1 (`0x4D5307D5`: `8222F460:997C9AAB10870430`)** e **NFS Most Wanted (`0x454107D9`: `825A5D18:0DC1A595665D1133`)**.
   - **Medições reais em A/B ao vivo na mesma cena (toggle `debug.xendroid.spin_park` `0 → 1` no Galaxy A55):**
     - **Gears of War 1 (Ato 1 cela 3D):** `Guest CPU 3` **`75,5% → 35,2%` (`-53,4%`)**; `cpu-cycles:u` (8s) **`9,99B → 6,53B` (`-34,6%`)**; `instructions:u` **`16,95B → 8,45B` (`-50,1%`)**; `L1-dcache-loads:u` **`8,37B → 3,76B` (`-55,1%`)**; FPS **`29,80 (min 27,1) → 30,00 (min 30,00)`**; GPU clock `1263 → 1300 MHz`; temp `67,2 → 65,1 °C`; `waits/s=30,0 avg=18,5ms parked=55,2%`.
     - **NFS Most Wanted 2005 (`454107D9`):** `Guest CPU 2` **`74,8% → 21,0%` (`-71,9%`)**; `cpu-cycles:u` (8s) **`6,71B → 1,98B` (`-70,5%`)**; `instructions:u` **`15,04B → 1,31B` (`-91,3%`)**; `L1-dcache-loads:u` **`8,25B → 0,50B` (`-93,9%`)**; Big CPU clock `2016 → 1312 MHz`; FPS **`60,00 (min 59,8) → 60,00 (min 60,00, 16,67 ms)`**; temp `47,4 → 45,6 °C`; `waits/s=60,0 avg=12,0ms parked=70,1%`.
8. **Mordida 5 — Peepholes globais de codegen A64 e redução de L1i (`a64_codegen_peepholes`, default `true`, prop `debug.xendroid.a64_peephole`):**
   - **Implementação:** helper puro `cpu/backend/a64/a64_codegen_peephole.h` + teste ASan/UBSan `tools/test_a64_codegen_peephole.sh` (**ALL PASSED**):
     1. Fix do bug latente `if (preferred_reg.set)` em `register_allocation_pass.cc:232` (sempre falso!) via `CanCoalescePreferredRegister` — coalesce `dest == src1` em ops copy-like preservando alocação volatile-first + contagem em `A64RAStats`.
     2. `ZERO_EXTEND_I64_I32`: elide `mov wD, wD` quando `src1` vem de um produtor comprovadamente `WReg` de 32 bits (`IsKnownZeroExtended32Producer`, disjunto de `TRUNCATE`/`ASSIGN`).
     3. `TRUNCATE_I32_I64`: expande `TruncationOnlyReadAsWord` para consumidores estritamente 32 bits (`STORE`/`STORE_OFFSET`/`STORE_CONTEXT`/`STORE_LOCAL`, ALU/bswap 32b, `BRANCH_*`, `CAST`, `SIGN_EXTEND`, excluindo `ZERO_EXTEND`/`ASSIGN`).
     4. `GuestMemOperandOffset`: dobra `offset == 0` em `LOAD_OFFSET_I8/I16/I32/I64` e `STORE_OFFSET_I8/I16/I32/I64` para `[x21, wBASE, uxtw]` eliminando `mov w0, wBASE`.
   - **Medições reais (`fndump` + A/B controlado no Galaxy A55, GOW1 Ato 1 cela 3D @ 30,00 FPS, resfriado ≤ 50 °C):**
     - `fndump` das 4 funções quentes (`Bite 3 → Bite 5`):
       - `sub_825EF0E8` (#1 CPU hotspot): `8.300 → 7.896` insns (**`-404 insns / -4,9% / -1,6 KiB`**), `mov wN, wN`: **`316 → 0` (`-100%`)**, `mov w0, wX`: **`87 → 1` (`-98,9%`)**, `mov w, w`: **`423 → 12` (`-97,2%`)**.
       - `sub_822306A0`: `1.139 → 1.091` insns (`-4,2%`), `mov w, w`: `69 → 15` (`-78,3%`).
       - `sub_82221A68`: `446 → 426` insns (`-4,5%`), `mov w, w`: `31 → 9` (`-71,0%`).
       - `sub_8222F460`: `356 → 340` insns (`-4,5%`), `mov w, w`: `24 → 8` (`-66,7%`).
     - A/B ao vivo (`a64_peephole=0` vs `1`): `sub_825EF0E8` caiu **`3,96% (2.238) → 3,74% (2.107)` (`-5,9%`)**; `sub_8260AD80` `1,25% → 1,18%` (`-5,7%`); `L1-icache-loads:u` `-1,4%`; `L1-icache-load-misses:u` **`-1,7%`** (`101,90M → 100,21M`); `Guest CPU 4` `24,3% → 23,4%`; clock Big CPU `1876 → 1784 MHz` (`-4,9%`).
9. **Mordida 6 — Otimizações globais de A64 VMX128/FPCR, Mutex/Clock/Kernel e vazamento de 40 MiB no APU/XMA:**
   - **A64 / HIR:**
     - `EmitVmxFpBinOp_V128` e helper unificado `EmitVmxFpMaxMin_V128` (`a64_seq_util.h`, `a64_sequences.cc`, `a64_seq_vector.cc`): fast-path zero-copy de 1 instrução (`fadd/fsub/fmul/fdiv/fmax/fmin`) quando `kA64FZFlushesInputs && !a64_vmx_nan_fixup` (antes 4 insns em binários e 11 insns em `MAX/MIN_V128`).
     - `NEG_V128` / `ABS_V128`: removido `EmitWithVmxFpcr` espúrio; `HostToGuestThunk` (`a64_backend.cc`) e `SET_ROUNDING_MODE` (`a64_sequences.cc`) agora comparam antes de executar `msr FPCR`.
     - `MUL_I32`/`MUL_I64` (`a64_codegen_peephole.h` + `TryDecomposeShiftAddMul`, testado com ASan/UBSan): decompõe `*1`, `*-1`, `(1<<k)+1`, `(1<<k)-1` e `((1<<k)+1)<<s` em `add+lsl`/`lsl+sub`/`neg` (corrigindo a regressão de `SimplifyAddWithSHL` no ARM64); `MIN_I32`/`MIN_I64` sem cópias inúteis; fix de cópia+UB em `DeadCodeEliminationPass::Run` (`locals()`).
     - `A64Emitter::CallNativeNoVec`: usado no entry-hook `SpinWaitParkThunk` e em `EmitPreemptCheck` fora de loops com VECs fixados (elimina 896 B de spill de 28 Q-regs por yield); `PreemptCheckInjectionPass` pula funções folha estritamente acíclicas e usa vetores planos com snapshot seguro.
   - **Base / Kernel / APU:**
     - `base/mutex.{h,cc}`: spin loop **TTAS** em `xe_global_mutex`/`xe_fast_mutex` + `asm volatile("mrs %0, tpidr_el0")` (`uintptr_t owner_`) em ARM64 dentro dos métodos `XE_NOINLINE` (elimina `gettid()` + TLSDESC preservando `#187`).
     - `base/clock.cc`: `clock_source_raw=true` por padrão em ARM64 (`cntvct_el0`, ~2 ns) + cache da razão reduzida `10000000 / guest_tick_frequency_` (sem GCD por chamada).
     - `kernel/xevent.cc` & `xobject.cc`: `XEvent::RecordSetter()` e `XObject::RecordCooperativeSignal()` atrás de `kernel_trace_event_signals=false` (remove 2× `QueryGuestUptimeMillis()`, `trace_budget.fetch_sub(1)`, 6.000 `XELOGI` de boot e `g_signal_ring_lock`).
     - `kernel/xthread.h` & `guest_scheduler.{h,cc}`: `ScopedCheckpointYield` limpa só metadados escalares (pula `wait_handles[64]`, `-90%` bytes zerados por preempt/yield); `RunLoop` guarda `QueryHostUptimeMillis()` por `cpu.has_blocked`; `alignas(64) struct Cpu`.
     - `apu/xma_context_new.cc` & `xma_decoder.cc`: remove alocação não usada e vazada de **40 MiB** (`320 × 128 KiB` `av_packet_->buf`) + `av_packet_free` no destrutor + remove `work_event_->SetBoostPriority()` morto quando `!use_dedicated_xma_thread`.
   - **Medições reais no Galaxy A55 (`Bite 5 → Bite 6`, resfriado ≤ 50 °C):**
     - **GOW1 `fndump_825EF0E8.txt`:** `vmov16b` (`mov vD.16b, vS.16b`) caiu **`41 → 11` (`-73,2%`)**; `insns` `7.896 → 7.864`.
     - **GOW1 Ato 1 cela 3D (PMU 8s, visual 100% limpo):** `cpu-cycles:u` **`6,58B → 6,20B` (`-5,8%`)**; `instructions:u` **`8,51B → 8,19B` (`-3,8%`)**; `L1-icache-loads:u` **`-4,1%`**; `L1-dcache-loads:u` **`3,70B → 3,31B` (`-10,4%`)**; `simpleperf` event count **`19,28B → 18,21B` (`-5,5%`)**; **`[linker]tlsdesc_resolver_dynamic` (`1,28%`) e `a64_host_code` (`0,71%`) sumiram do Top 25 (`<0,5%`)**; `Guest CPU 3` `35,6% → 33,4%`, `Guest CPU 4` `23,4% → 21,8%` (sys `-41%`), `Guest CPU 0` sys `1,8% → 1,2%` (`-33%`).
     - **NFS Most Wanted 2005:** `30,0 FPS` na abertura/vídeo com GPU `36,2% @ 450 MHz`, `43,1 °C`, `Guest CPU 2` `19,1%`, zero `tlsdesc_resolver_dynamic` no Top 25, imagem 100% limpa.
10. **Mordida 7 — Otimizações globais de `GPU Commands` CPU Replay, `SharedMemory` e `PhysicalHeap`:**
   - **Implementação (global para todos os jogos, testada com ASan/UBSan em `tools/test_bit_range_ext.sh`):**
     - `base/bit_range.h`: helpers puros `BlockRangeMask64` e `AllSetInRange64` para checagens O(1) de faixas parciais/completas de 64 páginas.
     - `gpu/vulkan/vulkan_shared_memory.cc` + `gpu/shared_memory.cc`: inicialização condicional (economiza 1 MiB) e early-out de `zero_copy_submission_tracker_` quando `zero_copy_ || !host_mapped_data_ || !vulkan_shared_memory_zero_copy_upload`; pré-checagem lock-free `AllSetInRange64` em `MarkRangeUsedInSubmission` antes de `global_critical_region_.Acquire()`.
     - `gpu/vulkan/vulkan_command_processor.{h,cc}` + `gpu/pm4_noop_filter.h`: removido o lock global hoisted ao redor do loop de VBs em `IssueDraw`; bulk fast-path `xe::copy_and_swap_32_unaligned` em `WriteShaderConstantsFromMem` quando `!check_vertex && !check_pixel`; `UpdateSystemConstantValues` condiciona `vertex_index_count` e `tessellation_*` ao uso real pelo shader e preserva bits não usados de `textures_resolved`; removido `VGT_DMA_SIZE`/`VGT_MAX_VTX_INDX`/`VGT_MIN_VTX_INDX` da invalidação incondicional de `kConstantBufferSystem`.
     - `gpu/texture_cache.cc`: `load(relaxed)` antes de `texture_became_outdated_.exchange(false, acquire)` em `RequestTextures`.
     - `memory.cc`: lock global único em `EnablePhysicalMemoryAccessCallbacks`, skip O(1) de heaps alias vazios (`unreserved_page_count_ == page_table_.size()`) e skip O(1) de blocos parciais `< 64` páginas em `EnableAccessCallbacksInner` via `BlockRangeMask64`.
     - `game_quirks.cc` (Camada 1 `kHostExactDefaults[]`): ativado `vulkan_memoize_system_constants=true` em Mesa RADV. Os 3 outros cvars experimentais (`vulkan_shader_load_watch_cache`, `vulkan_skip_redundant_float_constant_writes`, `vulkan_pm4_noop_reg_filter_4wide`) foram medidos em A/B real via `simpleperf` no GOW1 e **rejeitados** (`+153M` ciclos de watch-thrashing no ring buffer UE3 e `+24–25M` em comparações redundantes).
   - **Medições reais no Galaxy A55 (`Bite 6 → Bite 7`, GOW1 Ato 1 cela 3D @ 30 FPS cap, resfriado ≤ 50 °C, imagem idêntica):**
     - `simpleperf` event count: **`18,21B → 17,20B` (`-5,6%`)**; `instructions:u` **`8,19B → 7,86B` (`-4,0%`)**; `cpu-cycles:u` **`6,20B → 6,07B` (`-2,1%`)**; `L1-icache-loads:u` **`-3,2%`**; `L1-dcache-load-misses:u` **`23,23M → 22,14M` (`-4,7%`)**.
     - Hotspots `GPU Commands` (`simpleperf`): `IssueDraw` **`322,4M → 276,9M` (`-14,1%`)**, `EnableAccessCallbacksInner` **`118,4M → 98,0M` (`-17,2%`; `-36,2%` no NFS MW)**, `WriteShaderConstantsFromMem` **`114,7M → 96,3M` (`-16,1%`)**; Top-25 `GPU Commands` **`894,3M → 818,6M` (`-8,5%`)**.
     - Clocks & térmicas: Big CPU **`1984 → 1676 MHz` (`-15,5%`)**, Little CPU **`2023 → 1480 MHz` (`-26,8%`)**, GPU `89,0% @ 1300 MHz → 83,5% @ 1254 MHz`, temp **`63,7 → 61,6 °C` (`-2,1 °C`)**, `frame_ms` `34,16 → 33,85 ms`.
     - **Acumulado CPU no GOW1 Ato 1 (`Pré-SpinPark → Mordida 7`):** `cpu-cycles:u` **`9,99B → 6,07B` (`-39,2%`)**, `instructions:u` **`16,95B → 7,86B` (`-53,6%`)**, `L1-dcache-loads:u` **`8,37B → 3,33B` (`-60,2%`)**, `Guest CPU 3` **`75,5% → 32,7%` (`-56,7%`)**, temp **`67,2 → 61,6 °C`**.

---

## 2. Próximas Ideias de JIT PowerPC → ARM64 (Inspiradas no `Ptolemy/epicycle`)

Referência analisada: `dadanobel/ptolemy` (`epicycle/jit.c`, `vmx_neon.h`).

1. **Fusão `cmp + bc` (`CR` condition fusing):**
   - No `a64` backend do Xenia, verificar quantos blocos quentes emitem comparação PowerPC (`cmpw`/`cmplw`/`fcmp`) seguida imediatamente de branch condicional (`bc`/`bcctrl`), eliminando materialização intermediária de flags no `PPCContext` quando o `CR` não sobrevive ao bloco.
2. **Cache de Registradores / Redução de Spill em Superblocos:**
   - Auditar pressão de registradores ARM64 nos hot loops do JIT (`guest_tick` / física / áudio).
3. **Jump Cache de Saltos Indiretos (`bctr` / `blr`):**
   - Medir miss rate de lookup host→guest em saltos indiretos de vtables C++ do Xbox 360 (especialmente jogos UE3 como *Gears of War* onde `Replay CPU` chega a `~16 ms` no courtyard).
4. **Caminhos Rápidos VMX128 → NEON / DotProd (`asimddp`):**
   - Aproveitar `armv8.2-a` + `asimddp` / `fp16` no `a64_backend` onde o AltiVec/VMX128 faz dot-products (`vmsum*`) e reduções vetoriais, sempre com testes diferenciais contra o interpretador.

---

## 3. Próximas Ideias de Kernel, Scheduler e Áudio (Inspiradas no `macXenos` e `hakuX`)

1. **Profiling com `simpleperf` em build debuggable (`hakuX`):**
   - No Android 17, `simpleperf` falha com `Permission denied` em APKs release não-debuggable; compilar build de perfilamento dedicada (`debuggable=true` com `-O3 -g`) para mapear o Top 10 de funções C++ quentes nos A78 (`Replay CPU`, `DeferredCommandBuffer::Execute`, `IssueDraw`).
2. **Auditoria de contenção / oversubscription 6:4 no `GuestScheduler`:**
   - Com 6 Guest CPUs fixados nos 4 Cortex-A78, medir em títulos com >4 threads ativos simultâneos se vale priorizar dinamicamente threads com trabalho real vs spinners (`kAdaptiveSpinHotIntervalUs` / `kAdaptiveSpinBudgetUs`).
3. **Timing de Guest & IRQL Fast Paths (`hakuX`):**
   - Analisar chamadas mais frequentes a `KeQuerySystemTime`, `KeRaiseIrql`/`KfLowerIrql` e locks de kernel em jogos pesados (*Gears of War*, *NFS Most Wanted*).
4. **Investigação profunda do `a64_native_reserved_ops` vs XAudio (`AppChooser_360.dll`):**
   - Embora o quirk `a64_native_reserved_ops=false` + `apu_pump_topup=false` resolva 100% o Portal GOD sem custo de FPS, vale investigar com testes concorrentes no host a diferença exata de timing/contenção sob `lwarx`/`stwcx.` inline entre dois cores Big sob alta carga de callbacks XAudio.
5. **PGO (Profile-Guided Optimization) + ThinLTO (`emulator-core`):**
   - O `emulator-core/build.gradle` já suporta `xendroidPgoMode` e `xendroidPgoProfile`. Coletar perfis de execução real de jogos de 360 no Galaxy A55 e recompilar `libe.so` em Release com PGO para ganhar ~5–12% de CPU/JIT sem alterar semântica.
