# Auditoria Completa de Ineficiências do Core Xenia — XeniaXclipse (Exynos / Xclipse 530)

> **Data:** 2026-12-13  
> **Alvo de hardware:** Samsung Galaxy A55 5G (Exynos 1480 `s5e8845` — `4× Cortex-A78 @ 2.75 GHz` + `4× Cortex-A55 @ 2.05 GHz`, ARMv8.2-A com LSE/LRCPC/DotProd, GPU AMD Xclipse 530 RDNA2 em Mesa RADV v1.9.5, Android 17).  
> **Contexto de build verificado:** `emulator-core/build.gradle:99` compila em Release com `-O3 -march=armv8.2-a -mno-outline-atomics` (atomics LSE inline) + ThinLTO (`CMakeLists.txt:36-43`), e `xxhash` habilita `XXH_NEON` automaticamente (`third_party/xxhash/xxhash.h:3983, 5949`).  
> **Escopo:** Varredura completa linha-a-linha em `xenia/{cpu,kernel,gpu,apu,base,memory.cc}` excluindo o que já havia sido concluído nas Fases B–D e Mordidas 1–5.

---

## 1. Mapa Resumo: Hotspots Reais do `simpleperf` → Causa Raiz Verificada

Baseado em capturas reais de `simpleperf record -e cpu-cycles:u` no Galaxy A55 (GOW1 Ato 1 @ 30 FPS e NFS Most Wanted 2005 @ 60 FPS):

| Símbolo no `simpleperf` | Subsistema | Causa Raiz Verificada no Código | Itens |
|---|---|---|---|
| `VulkanCommandProcessor::IssueDraw` / `__memmove_aarch64_simd` / `UpdateBindings` / `UpdateSystemConstantValues` | GPU Commands | `SystemConstants` (704 B) marcado dirty em quase todo draw (`vertex_index_count`, `tessellation_*`, `textures_resolved`); `IssueDraw` segura `global_critical_region_` no loop de VB; `vulkan_memoize_system_constants` e `vulkan_skip_redundant_float_constant_writes` desligados por default | **G1, G3, G7, G9** |
| `XXH3_hashLong_64b_default` | GPU Commands | `vulkan_shader_load_watch_cache=false` (re-hash completo de microcódigo em todo `PM4_IM_LOAD`); `VerifyUnwatchedPages` re-hasheia a mesma página 4 KB no mesmo submission; `TryPreswap16BitIndices` hasheia sob `global_critical_region_` | **G2** |
| `NoteByteRangeUsedByGpu` | SharedMemory | Tracker de 1 MiB inicializado e escrito por página 4 KB mesmo em modo `zero_copy_` ou sparse (onde nunca é lido), e chamado 2× por draw (`RequestRange` + `UseForGuestDraw`) | **G3** |
| `xe_global_mutex::lock()` / `[linker]tlsdesc_resolver_dynamic` | Base / Kernel | Spin loop não-TTAS (ping-pong MESI entre A78/A55); `XE_NOINLINE gettid()` com guarda C++ `thread_local` + TLSDESC em todo lock; `MarkRangeUsedInSubmission` + `IssueDraw` + `ObjectTable::LookupObject` pegando o lock global desnecessariamente; 8–13+ chamadas TLSDESC por fiber switch/preempt | **G3, G5, K1, K2, K4** |
| `PhysicalHeap::EnableAccessCallbacksInner` | Memory | 3× lock global nos 3 heaps alias (`vA/vC/vE`); fast-skip de 64 páginas falha nos 2 heaps não alocados (`notify_on_invalidation==0`) e em ranges `< 64` páginas | **G4** |
| `RenderTargetCache::Update` | GPU Commands | Sem fast-path para draws consecutivos no mesmo render pass; `unordered_map::find`, `EstimateMaxY`, `std::sort`, dois loops `O(N²)`, `std::array<std::vector<Transfer>, 5>` na stack a cada draw | **G6** |
| `PreemptCurrentFiber(void*)` | Kernel / A64 | `ScopedCheckpointYield` zerando 640 B por preempt/yield; `EmitPreemptCheck` derramando 28 Q-regs (896 B); múltiplos lookups TLSDESC e `is_held_by_current_thread()` | **C5, K2, K3** |
| `sub_825EF0E8` / hotspots JIT Guest | CPU / A64 JIT | Inchaço VMX128 (`EmitVmxFpBinOp_V128` 4 insns vs 1, `MAX/MIN_V128` 11 insns vs 1); reset de FPCR em cabeçalhos de loop; `LoopContextPromotionPass` com `defer_stores_across_memory=false` e teto 4 blocos / 4 vecs; `SINGLE_BITS_TO_DOUBLE` NaN fixup | **C1–C4, C6–C9, H1–H3** |
| `decode_frame` / RAM APU | APU / XMA | 40 MiB vazados e nunca usados (`320 × 128 KiB` `av_packet_->buf`); ~10,2 KB/frame de `memset(0)` redundante; `work_event_->SetBoostPriority()` morto quando `!use_dedicated_xma_thread` | **A1–A3** |

---

## 2. Ranking Priorizado Consolidado (Todos os Subsistemas)

Legenda de status:
- **✅ CORRIGIDO (Mordida 6 / 7)** — implementado e validado em hardware no Galaxy A55.
- **📋 BACKLOG v0.2+** — documentado com plano exato para próximas iterações.

| ID | Subsistema | Achado | Impacto | Dif. (0–10) | Risco | Status |
|---|---|---|---|---:|---|---|
| **K1** | Kernel / Base | `XEvent::RecordSetter` + `XObject::RecordCooperativeSignal` + `Clock` (`clock_source_raw=false`, GCD em toda query) | **Muito Alto** | 3 | Baixo | ✅ Mordida 6 (parcial: falta `cooperative_waiter_count_` em `WakeForSignal`) |
| **G3** | GPU / SHM | `NoteByteRangeUsedByGpu` 1 MiB inútil + `MarkRangeUsedInSubmission` lock incondicional + `IssueDraw` VB lock | **Muito Alto** | 3 | Baixo | ✅ Mordida 7 |
| **G1** | GPU / Vulkan | `SystemConstants` (704 B) dirty em quase todo draw (`vertex_index_count`, `tessellation_*`, `textures_resolved`, `VGT_DMA_SIZE`) | **Alto** | 3 | Baixo | ✅ Mordida 7 |
| **G2+G7** | GPU / Vulkan | `vulkan_memoize_system_constants` + bulk `WriteShaderConstantsFromMem` + remoção de `VGT_DMA_SIZE` (3 outros cvars testados em A/B e rejeitados por overhead em UE3); `VerifyUnwatchedPages` / `TryPreswap16BitIndices` | **Alto** | 2–4 | Baixo | ✅ Mordida 7 (memoize+bugs) / 📋 resto |
| **G5** | Base / Mutex | `xe_global_mutex` & `xe_fast_mutex`: spin não-TTAS + nested `gettid()` com guarda `thread_local` | **Médio–Alto** | 2 | Baixo | ✅ Mordida 6 |
| **C1** | A64 Backend | VMX128 FP bloat: `EmitVmxFpBinOp_V128` (4→1 insn), `MAX/MIN_V128` + `VECTOR_MAX/MIN` (11→1 insn) | **Muito Alto** | 2 | Baixo | ✅ Mordida 6 |
| **C3a** | A64 Backend | `NEG_V128`/`ABS_V128` com `EmitWithVmxFpcr` espúrio + `HostToGuestThunk`/`SET_ROUNDING_MODE` sem compare-antes-de-`msr FPCR` | **Alto** | 1–2 | Baixo | ✅ Mordida 6 |
| **C5** | A64 / HIR | `PreemptCheckInjectionPass` em folhas acíclicas + `EmitPreemptCheck`/`SpinWaitParkThunk` usando `GuestToHostThunkNoVec` (896 B → 0 B) | **Alto** | 3 | Baixo | ✅ Mordida 6 |
| **H3** | HIR / A64 | `SimplifyAddWithSHL` anti-otimizando `(x<<k)+x` em `mov+mul` no ARM64 + `MIN_I32/I64` cópias inúteis + bug UB `DCE::Run` `locals()` | **Médio** | 2 | Muito Baixo | ✅ Mordida 6 |
| **K3a** | Kernel | `ScopedCheckpointYield` zerando 640 B/yield + `RunLoop` `QueryHostUptimeMillis` sem `has_blocked` + `alignas(64)` `Cpu` | **Alto** | 2 | Baixo | ✅ Mordida 6 |
| **A1+A3** | APU / XMA | Vazamento de 40 MiB `av_packet_->buf` (320×128 KiB) + `work_event_->SetBoostPriority()` morto | **Médio (RAM)** | 1 | Muito Baixo | ✅ Mordida 6 |
| **G8a** | GPU / Tex | `TextureCache::RequestTextures` `exchange(false, acquire)` atômico incondicional por draw | **Médio** | 1 | Muito Baixo | ✅ Mordida 7 |
| **G4** | Memory | `PhysicalHeap::EnableAccessCallbacksInner`: 1 lock global + skip O(1) de heaps alias vazios e ranges `< 64` págs (`BlockRangeMask64`); falta bitmask de páginas graváveis | **Alto** | 4 | Baixo–Méd | ✅ Mordida 7 (parcial: `-17%` GOW1 / `-36%` NFS) / 📋 bitmask |
| **G6** | GPU / RT | `RenderTargetCache::Update` & `VulkanRenderTargetCache::Update` sem fast-path para draws consecutivos | **Alto** | 5 | Médio | 📋 Backlog v0.2 |
| **K2** | Kernel / Base | Consolidação de `thread_local` dinâmico (`[linker]tlsdesc_resolver_dynamic`) em struct único `pthread_key_t` + passar `PPCContext*` em `PreemptCurrentFiber`/`xeProcessKernelApcs` | **Muito Alto** | 5 | Médio (#187) | 📋 Backlog v0.2 |
| **K3b** | Kernel | `GuestScheduler` lock único (4–7 locks/switch), `host_cpu_pin_depth` atômico, `WatchdogLoop` lock-free check, locks por CPU | **Muito Alto** | 3–7 | Médio | 📋 Backlog v0.2 |
| **K4** | Kernel | `ObjectTable::LookupObject` sob `global_critical_region_`, fast-path não contendido em `WaitWithRemainingMs`, `TryCooperativePoll` em `XSemaphore`/`XMutant` | **Alto** | 3–7 | Médio | 📋 Backlog v0.2 |
| **C3b** | A64 Backend | Hoisting de `FPCRMode` em loops puros VMX/FPU (`A64FpcrTracker::BeginBlock` zera para `Unknown` em todo loop header) | **Alto** | 4 | Baixo–Méd | 📋 Backlog v0.2 |
| **C2** | A64 / PPC | 11 ops AltiVec `vmsum*`/`vsum*` escalarizadas ao invés de ARMv8.2-A `UDOT`/`SDOT` (`HWCAP_ASIMDDP`) | **Médio–Alto** | 5–6 | Baixo–Méd | 📋 Backlog v0.2 |
| **H1** | HIR Passes | `LoopContextPromotionPass`: `defer_stores_across_memory=false`, teto 4 blocos, `vec_cap=4` de 28 registradores VEC | **Alto** | 5 | Médio (SEH) | 📋 Backlog v0.2 |
| **H2** | HIR Passes | `DeadContextStoreEliminationPass` (`kMemory` força `live=all_tracked` em CRs/stack) + `ContextPromotionPass` cross-block | **Alto** | 4–6 | Médio | 📋 Backlog v0.2 |
| **C4** | A64 Backend | `SINGLE_BITS_TO_DOUBLE` / `DOUBLE_TO_SINGLE_BITS`: bypass de fixup sNaN quando todos os usos são aritméticos | **Alto** | 3 | Baixo–Méd | 📋 Backlog v0.2 |
| **C6** | A64 Backend | `LOAD_CLOCK` (`mftb`) sem spill de 28 Q-regs / leitura lock-free `cntvct_el0` + `EmitPreemptCheck` ptr em `A64BackendContext` | **Médio–Alto** | 3–4 | Baixo | 📋 Backlog v0.2 |
| **C7** | A64 Backend | Prolog/epilog de folhas sem frame + `stp` em `PushStackpoint` + reduzir `a64_max_stackpoints` (1 MiB/thread) | **Médio–Alto** | 3–6 | Médio (XSAV) | 📋 Backlog v0.2 |
| **C8** | A64 Backend | PIC de 2 entradas para chamadas indiretas polimórficas + helper compartilhado de decode da indirection table (~72 B/call site) | **Médio** | 4–5 | Baixo–Méd | 📋 Backlog v0.2 |
| **C9** | A64 Backend | VMX/NEON permute/swizzle/shift constante (`rev32` pré-XORado, 1-reg `tbl`, `trn`/`uzp`/`zip`, `STVL`/`STVR` outlined) | **Médio** | 3–5 | Baixo | 📋 Backlog v0.2 |
| **C10** | A64 / HIR | Peepholes escalares restantes (`ZERO_EXTEND_*_I8/I16`, `STORE` zero→`wzr/xzr`, `fmov #imm8`/`fcmp #0.0`, `CNTLZ_I64`, `RESERVED_LOAD`, float `LOAD_OFFSET`) | **Médio** | 2–3 | Muito Baixo | 📋 Backlog v0.2 |
| **G8b+G9** | GPU / Vulkan | Bitmask único em `UpdateDynamicState`; hash table flat por epoch para `texture_set_frame_reuse_`; eliminar lookup duplo de `ImageView`/`Layout` | **Médio** | 3 | Baixo | 📋 Backlog v0.2 |
| **A2** | APU / XMA | `XmaContextNew::Decode`: eliminar ~10,2 KB/frame de `memset(0)` + cache O(1) de `GetPacketInfo` | **Baixo–Méd** | 3 | Baixo | 📋 Backlog v0.2 |
| **H4+H5** | HIR / Compile | `ClobbersVolatileGprs` excessivo (`DELAY_EXECUTION`/`POW2`/`LOG2`); `SelectSequence` array plano; 7 mapas em `A64Emitter::Emit`; bitset dominador em fns acíclicas; `looks_vectory` morto | **Médio** | 2–3 | Muito Baixo | 📋 Backlog v0.2 |
| **K5** | Kernel | `XThread::Reenter` `longjmp` sob `GuestScheduler`, `Delay(0)` com `cntvct_el0`, `xeInsertQueueApcAndWake` wake direcionado, `kHighFrequency` em exports quentes | **Médio** | 2–6 | Baixo–Méd | 📋 Backlog v0.2 |

---

## 3. Detalhamento Técnico — GPU / Vulkan, SharedMemory, Memory, Base e APU

### G1. `SystemConstants` (704 B) Dirty em Quase Todo Draw
- **Arquivos/linhas:** `gpu/spirv_shader_translator.h:282-411`, `gpu/vulkan/vulkan_command_processor.cc:4024-4033, 15395-15399, 15461-15483, 15596-15607, 15770-15797`, `gpu/pm4_noop_filter.h:123-129`.
- **Causa raiz:**
  1. `vertex_index_count` é atualizado e marca `dirty` incondicionalmente em todo draw, mas no `spirv_shader_translator.cc:2991, 3280, 3387` ele só é lido em `kRectangleListAsTriangleStrip`, `kPointListAsTriangleStrip`, `kMemExportCompute` ou `!fullDrawIndexUint32`.
  2. `tessellation_factor_range` e `tessellation_vertex_index_{endian,offset,min_max}` são atualizados e marcam `dirty` mesmo quando `!Shader::IsHostVertexShaderTypeDomain(...)`, e jogos UE3/GOW1 alteram `VGT_MIN_VTX_INDX`/`VGT_MAX_VTX_INDX` quase a cada draw indexado.
  3. `textures_resolved` zera bits de slots não usados no draw atual em vez de preservá-los (`(old & ~used_texture_mask) | new_bits`), causando invalidações espúrias.
  4. `pm4_noop_filter.h:124` e `vulkan_command_processor.cc:4027` marcam `VGT_DMA_SIZE` como `AffectsSystemConstantBuffer`, embora esse registrador nem exista em `SystemConstants`.
- **Efeito cascata:** cada `dirty` força alocação de 704 B no `uniform_buffer_pool_`, `memcpy` (`__memmove_aarch64_simd`) e `CmdVkBindDescriptorSets` em ~90%+ dos draws.
- **Correção:** condicionar atualizações de `vertex_index_count` e `tessellation_*` ao uso real pelo shader do draw, preservar bits fora de `used_texture_mask` em `textures_resolved`, e remover `VGT_DMA_SIZE` de `AffectsSystemConstantBuffer`. **Dif. 3/10, Risco Baixo.**

### G2. Re-hashing Desnecessário `XXH3_64bits` (`PM4_IM_LOAD`, `VerifyUnwatchedPages`, `TryPreswap16BitIndices`)
- **Arquivos/linhas:** `gpu/vulkan/vulkan_pipeline_cache.cc:142, 920-922, 937-987`; `gpu/shared_memory.cc:50, 858, 970-1000, 1277-1282`; `gpu/primitive_processor.cc:87, 1967-2035`.
- **Causa raiz:**
  1. `vulkan_shader_load_watch_cache` é `false` por default → cada `PM4_IM_LOAD` chama `XXH3_64bits` sobre 500–8.000 B de microcódigo (`XXH3_hashLong_64b_default`), embora `ShaderLoadWatchCache` já exista com epochs atômicos.
  2. `VerifyUnwatchedPages` re-hasheia páginas dinâmicas de 4 KB em todo `RequestRange` mesmo repetidas vezes dentro do mesmo submission.
  3. `TryPreswap16BitIndices` executa `XXH3_64bits` segurando `global_critical_region_`, travando CPUs guest.
- **Correção:** habilitar `vulkan_shader_load_watch_cache=true`, pular re-verify redundante na mesma rajada/submission quando seguro, e mover `XXH3_64bits` de `TryPreswap16BitIndices` para fora do lock global. **Dif. 2–4/10, Risco Baixo.**

### G3. `NoteByteRangeUsedByGpu` Inútil (1 MiB) + Lock Incondicional em `MarkRangeUsedInSubmission` & `IssueDraw`
- **Arquivos/linhas:** `gpu/vulkan/vulkan_shared_memory.cc:121, 180-187, 1242-1256, 1310-1319, 1669`; `gpu/shared_memory.cc:300-324, 1285-1311`; `gpu/vulkan/vulkan_command_processor.cc:10027-10040`.
- **Causa raiz:**
  1. `zero_copy_submission_tracker_` (1 MiB) é alocado e atualizado por página 4 KB em todo `NoteByteRangeUsedByGpu`, mas só é lido em `PartitionZeroCopySpans` quando `!zero_copy_ && host_mapped_data_ != nullptr && cvars::vulkan_shared_memory_zero_copy_upload`. Em ARM64 (`shared_memory_zero_copy=true`), esse array de 1 MiB **nunca é lido**, poluindo L2/L3.
  2. `NoteByteRangeUsedByGpu` é chamado 2× por VB/IB (`RequestRange` e `UseForGuestDraw`).
  3. `MarkRangeUsedInSubmission` adquire `global_critical_region_` incondicionalmente sem pré-checagem lock-free de `system_page_flags_used_in_submission_`, anulando o fast-path lock-free de `RequestRange`.
  4. `IssueDraw:10027-10040` adquire `global_critical_region_` em torno do loop de VBs em todo draw (inclusive segurando o lock durante `UploadRanges`).
- **Correção:** early-out e inicialização condicional de `zero_copy_submission_tracker_`, pré-checagem lock-free de `system_page_flags_used_in_submission_` antes do lock, e remoção do lock hoisted em `IssueDraw`. **Dif. 3/10, Risco Baixo.**

### G4. `PhysicalHeap::EnableAccessCallbacksInner` em Heaps Alias Vazios e Ranges `< 64` Páginas
- **Arquivos/linhas:** `memory.cc:1067-1090, 3723-3926`, `memory.h:862-892`.
- **Causa raiz:** `EnablePhysicalMemoryAccessCallbacks` trava o lock global 3 vezes (`vA`, `vC`, `vE`). Nos 2 heaps alias não alocados, `notify_on_invalidation` é sempre `0`, então o fast-skip de 64 páginas (`== UINT64_MAX`) nunca dispara e o loop caminha página a página dando cache miss em `page_table_`. O mesmo ocorre em qualquer range `< 64` páginas (256 KB).
- **Correção:** 1 único lock em `EnablePhysicalMemoryAccessCallbacks` + bitmask `guest_writable_mask` / `guest_accessible_mask` por bloco de 64 páginas (16 KB por heap), pulando blocos inteiros em `O(1)` com `todo = mask & ~notify & range_mask`. **Dif. 4/10, Risco Baixo–Médio.**

### G5. `xe_global_mutex` & `xe_fast_mutex` (✅ Corrigido na Mordida 6)
- **Arquivos/linhas:** `base/mutex.h:90-124`, `base/mutex.cc:95-261`.
- **Causa raiz:** spin loop fazia `compare_exchange_strong` direto a cada iteração (ping-pong MESI A78↔A55) e `XE_NOINLINE gettid()` executava guarda C++ `thread_local` + TLSDESC em todo `lock()`/`try_lock()`/`is_held_by_current_thread()`.
- **Correção aplicada (Mordida 6):** TTAS (`load(relaxed) == 0` antes de `compare_exchange_weak`) + `asm volatile("mrs %0, tpidr_el0")` (`uintptr_t owner_`) inline dentro dos métodos já marcados `XE_NOINLINE` (preservando segurança de migração de fiber `#187`).

### G6. `RenderTargetCache::Update` e `VulkanRenderTargetCache::Update` Sem Fast-Path Consecutivo
- **Arquivos/linhas:** `gpu/render_target_cache.cc:1249-1885, 2499-2510`; `gpu/vulkan/vulkan_render_target_cache.cc:6092-6550`.
- **Causa raiz:** 85–95% dos draws consecutivos usam os mesmos RTs/depth/scissor, mas todo draw refaz `EstimateMaxY`, `std::sort`, `unordered_map::find`, dois loops `O(N²)` (`accumulated_render_targets_`), 2× `EnsureRenderTargetHeight`, e constrói/destrói `std::array<std::vector<Transfer>, 5> probe_transfers` na stack.
- **Correção:** cache `LastUpdateInputState` invalidado em resolve/clear/reset/transfer + epoch check em `VulkanRenderTargetCache::Update`; mover `probe_transfers` para membro reutilizável; fast-check em `last_update_used_render_targets_[i]`. **Dif. 5/10, Risco Médio.**

### G7. Quatro Cvars CPU Draw-Cut Desligadas + 2 Bugs Internos
- **Arquivos/linhas:** `gpu/vulkan/vulkan_command_processor.cc:187, 195`, `.h:56-168`; `gpu/command_processor.cc:286`; `gpu/pm4_noop_filter.h:123-129`; `gpu/vulkan/vulkan_pipeline_cache.cc:142`.
- **Bugs encontrados:**
  1. `CopySwapAndTrackFloatConstants` continua carregando `dst`, fazendo XOR NEON e extraindo lanes mesmo após `!check_vertex && !check_pixel` (deveria cair para `xe::copy_and_swap_32_unaligned` em lote).
  2. `pm4_noop_filter.h:124` inclui `VGT_DMA_SIZE` em `AffectsSystemConstantBuffer`.
- **Correção:** corrigir ambos os bugs e validar/habilitar `vulkan_shader_load_watch_cache`, `vulkan_skip_redundant_float_constant_writes`, `vulkan_memoize_system_constants` e `vulkan_pm4_noop_reg_filter_4wide`. **Dif. 2/10, Risco Baixo.**

### G8 & G9. `TextureCache::RequestTextures`, `UpdateDynamicState` e `UpdateBindings`
- **Arquivos/linhas:** `gpu/texture_cache.cc:454-465`; `gpu/vulkan/vulkan_command_processor.cc:14613-15113, 15884-16840`.
- **Achados:**
  1. `texture_became_outdated_.exchange(false, acquire)` faz RMW atômico em todo draw (trocar por `load(relaxed)` antes de `exchange`).
  2. `UpdateDynamicState` checa 18 `bool`s separados e chama `GetPreferredFacePolygonOffset` mesmo com polygon offset desativado (empacotar em `uint32_t` bitmask).
  3. `texture_set_frame_reuse_.clear()` faz `free`/`malloc` de centenas de nós por frame (trocar por flat open-addressed hash com `frame_epoch`) e faz lookup duplo de `GetActiveBindingOrNullImageView`/`Layout` em miss. **Dif. 1–3/10, Risco Baixo.**

### A1–A3. APU / XMA (Vazamento 40 MiB, `memset` 10,2 KB/frame, `SetBoostPriority` morto)
- **Arquivos/linhas:** `apu/xma_context_new.cc:121-138, 648-760, 1043-1161`; `apu/xma_decoder.cc:71, 211-214, 550-552`; `apu/audio_system.cc:485, 598, 706, 923`.
- **Achados:**
  1. **A1 (✅ Mordida 6):** `320 × av_buffer_alloc(128 * 1024)` = **40 MiB** nunca lidos/escritos e vazados porque `~XmaContextNew()` não chamava `av_packet_free(&av_packet_)`.
  2. **A3 (✅ Mordida 6):** `xma_decoder.cc:550-552` chamava `work_event_->SetBoostPriority()` (mutex + atomic) em todo `Context*Kick` com `use_dedicated_xma_thread=false` (thread morta).
  3. **A2 (📋 Backlog):** `XmaContextNew::Decode` zera 10.233 B/frame (`input_buffer_` + `xma_frame_` + `raw_frame_`) e re-varre o bitstream em `GetPacketInfo` (`O(F²)`). `AudioSystem::Pump` trava `clients_mutex_` 4× a cada 5,33 ms.

---

## 4. Detalhamento Técnico — CPU / JIT A64, Passes HIR e Kernel / Scheduler

### C1. VMX128 FP Bloat (`EmitVmxFpBinOp_V128`, `MAX_V128`, `MIN_V128`) (✅ Mordida 6)
- **Arquivos/linhas:** `cpu/backend/a64/a64_seq_util.h:517-550, 730-771`, `a64_sequences.cc:3765-3779, 3876-3890`, `a64_seq_vector.cc:416-432`.
- **Causa raiz:** mesmo com `kA64FZFlushesInputs=true` e `a64_vmx_nan_fixup=false`, `EmitVmxFpBinOp_V128` emitia 4 insns (3 `mov`s Q-reg desperdiçados) e `MAX_V128`/`MIN_V128`/`VECTOR_MAX`/`VECTOR_MIN` emitiam 11 insns (`FixupVmxMaxMinNan` incondicional).
- **Correção aplicada (Mordida 6):** fast-path zero-copy de 1 instrução (`fadd`/`fsub`/`fmul`/`fdiv`/`fmax`/`fmin`) e helper unificado `EmitVmxFpMaxMin_V128` sem duplicação.

### C2. VMX128 DotProd ARMv8.2-A (`UDOT`/`SDOT`)
- **Arquivos/linhas:** `cpu/ppc/ppc_emit_altivec.cc:1088-1169, 1899-1967`.
- **Causa raiz:** 11 instruções AltiVec (`vmsumubm`, `vmsummbm`, `vmsumshm/s`, `vmsumuhm/s`, `vsum4sbs/shs/ubs`, `vsum2sws`, `vsumsws`) são escalarizadas em 30–70 ops escalares no frontend. Exynos 1480 suporta `FEAT_DotProd` (`HWCAP_ASIMDDP`), reduzindo `vmsumubm` a 1 `udot` e `vsum4ubs/sbs` a 3 insns. **Dif. 5–6/10, Risco Baixo–Médio.**

### C3. FPCR Thrashing (`NEG/ABS`, `HostToGuestThunk`, `SET_ROUNDING_MODE`, Loop Headers)
- **Arquivos/linhas:** `a64_fpcr_tracker.h:84-97`, `a64_sequences.cc:1868-1875, 1914-1921, 5217-5270`, `a64_backend.cc:289-307`.
- **✅ Mordida 6:** removido `EmitWithVmxFpcr` de `NEG_V128`/`ABS_V128` (puro flip de bit de sinal) e adicionado `cmp+b.eq` antes de `msr FPCR` em `HostToGuestThunk` e `SET_ROUNDING_MODE`.
- **📋 Backlog (C3b):** `A64FpcrTracker::BeginBlock` reseta para `Unknown` em todo cabeçalho de loop de funções VMX, causando `msr FPCR` serializante a cada iteração. Pré-analisar loops puros VMX/FPU para manter o modo através de back-edges e garantir o modo no preheader. **Dif. 4/10, Risco Baixo–Médio.**

### C4. `SINGLE_BITS_TO_DOUBLE` / `DOUBLE_TO_SINGLE_BITS` NaN Fixup Bloat
- **Arquivos/linhas:** `cpu/ppc/ppc_emit_memory.cc:31-49, 1130-1176`, `a64_sequences.cc:5506-5715`.
- **Causa raiz:** todo `lfs`/`stfs` emite `fcmp + b.vs` + tail stub de 6–8 insns (~32–40 B) e até ~72 B quando `fpcr_mode != Fpu`. Quando todos os usos de um `SINGLE_BITS_TO_DOUBLE` são operações FP aritméticas (`ADD`/`SUB`/`MUL`/`DIV`/`MUL_ADD`/`COMPARE_*`), elas já tornam sNaN em qNaN — o fixup pode ser omitido com 100% de exatidão. **Dif. 3/10, Risco Baixo–Médio.**

### C5 & C6. `PreemptCheckInjectionPass`, `EmitPreemptCheck` e `CallNativeSafe` 28 Q-Reg Spills
- **Arquivos/linhas:** `cpu/compiler/passes/preempt_check_injection_pass.cc:35-92`, `a64_emitter.cc:503, 2139, 2207-2222, 2383-2425`, `a64_seq_memory.cc:1172-1184`.
- **✅ Mordida 6:** `PreemptCheckInjectionPass` pula funções folha estritamente acíclicas e usa vetores planos por `ordinal`; `SpinWaitParkThunk` na entrada e `EmitPreemptCheck` fora de loops com VECs fixados usam `GuestToHostThunkNoVec` (economizando 896 B/chamada).
- **📋 Backlog (C6):** guardar `&preempt_yield_handler` em `A64BackendContext` (1 `ldr` vs 4 `movz/movk` por stub) e implementar `LOAD_CLOCK` (`mftb`) via helper GPR-only / leitura lock-free `cntvct_el0`. **Dif. 3–4/10, Risco Baixo.**

### C7–C10. Prolog/Epilog, PIC Polimórfico, VMX Permute/Shift e Peepholes Restantes
- **C7 (`a64_emitter.cc:405-425, 2508-2565`, `a64_backend.cc:59`):** `stp x0, xzr` no prolog; `stp w10, w11` em `PushStackpoint`; reduzir `a64_max_stackpoints` (1 MiB/thread); folhas verdadeiras sem frame (verificar interação com XSAV/StackWalker). **Dif. 3–6/10.**
- **C8 (`a64_emitter.cc:1109-1496`, `a64_code_cache.cc:424-496`):** extrair helper compartilhado de decode da indirection table (~72 B economizados por call site) + PIC de 2 entradas para vtables polimórficas + PIC em tail calls. **Dif. 4–5/10.**
- **C9 (`a64_seq_vector.cc:645-749, 858-949, 1039-1296, 1659-1697, 2126-2243`):** pré-XOR de controle constante em `PERMUTE_V128` (remove 2× `rev32`), 1-reg `tbl`, `trn`/`uzp`/`zip` em `SWIZZLE`/`PERMUTE_I32`, shifts imediatos para contagem constante, `STVL/STVR` outlined (112 B/site). **Dif. 3–5/10.**
- **C10 (`a64_sequences.cc`, `a64_seq_memory.cc`, `a64_codegen_peephole.h`):** `ZERO_EXTEND_*_I8/I16` self-move, `STORE*` de constante `0` usando `wzr`/`xzr`, `fmov sD/dD, #imm8` e `fcmp #0.0`, `CNTLZ_I64` direto em `xD`, `RESERVED_LOAD` cold tail, `LOAD_OFFSET`/`STORE_OFFSET` para floats. **Dif. 2–3/10.**

### H1–H5. Passes HIR e Tempo de Compilação JIT
- **H1 (`loop_context_promotion_pass.cc:50, 421-425`, `cross_block_context_analysis.h:674-695, 882-888`):** `defer_stores_across_memory=false` faz flush de todos os registradores promovidos antes de cada load/store dentro do loop; teto fixo de 4 blocos e `vec_cap=4` (de 28 VECs). Seguro pular flush em acessos provados de stack `r1` / não-MMIO e subir teto para 12 blocos / 8 VECs. **Dif. 4–5/10, Risco Médio.**
- **H2 (`cross_block_context_analysis.h:346-350`, `context_promotion_pass.cc:171`):** `kMemory` força `live=all_tracked` em todos os 32 bits CR (impedindo DSE de `strb [x20, #cr0_*]` e fusão `cmp+b.cc`); `ContextPromotionPass` zera estado em blocos fall-through de predecessor único. **Dif. 4–6/10, Risco Médio.**
- **H3 (✅ Mordida 6 + 📋 identidades):** `MUL_I32`/`MUL_I64` agora decompõem `(1<<k)+1`, `(1<<k)-1`, `((1<<k)+1)<<s`, `-1`, `1` em `add+lsl`/`lsl+sub`/`neg` (corrigindo `SimplifyAddWithSHL`), e `DeadCodeEliminationPass::Run` corrigiu o bug de cópia+UB em `locals()`. 📋 Faltam identidades `SUB(x,0)`, `SUB(x,x)`, `AND(x,0)`, `MUL(x,0)` em `SimplificationPass`.
- **H4 (`register_allocation_pass.cc:470-492`):** `ClobbersVolatileGprs` marca `DELAY_EXECUTION`/`POW2`/`LOG2` como destrutivos a `x1–x15` sem necessidade. **Dif. 1–2/10.**
- **H5 (Compile-time):** `SelectSequence` (`unordered_map` por instrução → array plano de ~100 posições), 7 mapas + `new Label` por função em `A64Emitter::Emit`, bitset dominador `O(N²)` em funções acíclicas, loop `looks_vectory` morto em `SimplificationPass`, `upcoming_uses.erase` `O(K)` no RA. **Dif. 2–3/10, Risco Muito Baixo.**

### K1–K5. Kernel, `GuestScheduler` e HLE
- **K1 (`xevent.cc:91-113`, `xobject.cc:421-468`, `guest_scheduler.cc:1863-2025`, `base/clock.cc:28, 84-135`):**
  - **✅ Mordida 6:** `XEvent::RecordSetter` e `XObject::RecordCooperativeSignal` condicionados a `kernel_trace_event_signals=false` (eliminando 2× `QueryGuestUptimeMillis`, `trace_budget.fetch_sub(1)`, 6.000 `XELOGI` de boot e `g_signal_ring_lock`); `clock_source_raw=true` default em ARM64 (`cntvct_el0`); razão `10000000 / guest_tick_frequency_` cacheada sem GCD.
  - **📋 Backlog (K1b):** contador atômico `cooperative_waiter_count_` em `XObject` para short-circuit em `WakeForSignal` antes de travar `GuestScheduler::lock_` e varrer todas as 6 CPUs. **Dif. 3/10, Risco Baixo.**
- **K2 (Dynamic TLS `[linker]tlsdesc_resolver_dynamic` — `xthread.cc:155-190`, `guest_scheduler.cc:98-106, 336-405`, `threading_fiber.cc:64`):** `libe.so` é `dlopen()`-ed (`-fPIC`), então todo `thread_local` chama o dynamic linker (`8–13+` chamadas por fiber switch/preempt). Consolidar `{current_xthread, current_cpu, current_fiber, thread_state, current_thread_id, in_blocking_call}` num único struct via `pthread_getspecific` (`XE_NOINLINE` preservando `#187`) e passar `PPCContext*`/`XThread*` direto em `PreemptCurrentFiber`/`xeProcessKernelApcs`. **Dif. 5/10, Risco Médio.**
- **K3 (`guest_scheduler.{h,cc}`, `xthread.h:775-837`):**
  - **✅ Mordida 6:** `ScopedCheckpointYield` resetando apenas metadados escalares (pula `wait_handles[64]`, `-90%` de bytes zerados), `RunLoop` só consulta `QueryHostUptimeMillis()` quando `has_blocked`, e `alignas(64) struct Cpu`.
  - **📋 Backlog (K3b):** `host_cpu_pin_depth` atômico (corta 2 de 7 locks por bloqueio), fundir `SwitchTo` + `DequeueReady`, check lock-free de `quantum_deadline_tick` no `WatchdogLoop`, e eventual divisão de `lock_` por CPU. **Dif. 3–7/10.**
- **K4 (`object_table.cc:358-397`, `xobject.cc:539-631`, `xsemaphore.cc`, `xmutant.cc`):** fast-path `TryCooperativePoll()` imediato em `WaitWithRemainingMs` para objetos já sinalizados; `TryCooperativePoll()` nativo em `XSemaphore`/`XMutant`; desacoplar `ObjectTable::LookupObject` de `global_critical_region_` via `shared_mutex`/RCU. **Dif. 3–7/10.**
- **K5 (`xthread.cc:918, 1430`, `xboxkrnl_threading.cc:1075-1688`, `shim_utils.h:576`):** avaliar `fiber_reentry_longjmp` em fibers; trocar 2× `steady_clock::now()` em `Delay(0)` por `cntvct_el0`; wake direcionado em `xeInsertQueueApcAndWake` (em vez de `WakeAll()`); marcar exports quentes como `kHighFrequency`. **Dif. 1–6/10.**

---

## 5. Armadilhas Conhecidas na Xclipse 530 (NUNCA Reabilitar)
- `vulkan_in_pass_resolve`, `merge_tiling_bands`, `vulkan_resolve_compute_64x1`, `vulkan_resolve_wave32`, `vulkan_fragment_wave32`, `radv_nggc=1` — já testados em A/B real na Xclipse 530 e comprovadamente regressivos.
- `vulkan_direct_host_resolve_format_alias` em color (corrompe imagem) e `vulkan_direct_host_resolve_owned_rects` em color (pula resolve de iluminação).
- `vulkan_shader_load_watch_cache`, `vulkan_skip_redundant_float_constant_writes` e `vulkan_pm4_noop_reg_filter_4wide` — medidos em A/B via `simpleperf` no GOW1 (`+153M` ciclos de watch-thrashing no ring buffer UE3 e `+24–25M` em comparações redundantes). Manter `false`.
- Não remover `XE_NOINLINE` de funções que acessam TLS/TPIDR_EL0 em caminhos que cruzam `jump_fcontext` (`#187`).
