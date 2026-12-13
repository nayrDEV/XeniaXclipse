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
