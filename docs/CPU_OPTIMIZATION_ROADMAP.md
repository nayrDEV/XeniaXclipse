# Roadmap de Otimizações Futuras de CPU / JIT / Scheduler

> **Prioridade atual:** Foco 100% na **GPU (Xenos -> Vulkan -> RADV/Xclipse)** primeiro.  
> Este documento registra todas as ideias e hipóteses de **CPU / JIT `a64` / Scheduler / Áudio** para explorarmos **depois** da fase de GPU.

---

## 1. Baseline Medido no Exynos 1480 (Galaxy A55)

- **Topologia:** `4x Cortex-A55 @ 2.05 GHz` (Little) + `4x Cortex-A78 @ 2.75 GHz` (Big).
- **Extensões ISA suportadas em todos os 8 núcleos:** `atomics` (LSE), `lrcpc`, `crc32`, `aes`, `pmull`, `sha1`, `sha2`, `asimddp` (DotProd).
- **Observação em runtime (`RADV_XCLIPSE_PERF=1` no Portal):**  
  - Nos estágios iniciais testados no Galaxy A55, os logs mostraram `LIMITER=APP CPU`, com `submits=150-213/2s` e `ioctl < 2%` do tempo total.
  - Já implementamos o baseline mínimo de afinidade (`GuestScheduler::RunLoop` para `cpu_index <= 1` e `GPU Submit` nos núcleos A78 + `VulkanPipelineCache::CreationThread` nos núcleos A55 + `XclipseAdpfSession` no `GPU Submit`), e build com `-march=armv8.2-a` e `-O3`.

---

## 2. Ideias de JIT PowerPC -> ARM64 (Inspiradas no `Ptolemy/epicycle`)

Referência analisada: `dadanobel/ptolemy` (`epicycle/jit.c`, `vmx_neon.h`).

1. **Fusão `cmp + bc` (`CR` condition fusing):**
   - No `a64` backend do Xenia, verificar quantos blocos quentes emitem comparação PowerPC (`cmpw`/`cmplw`/`fcmp`) seguida imediatamente de branch condicional (`bc`/`bcctrl`), e eliminar materialização intermediária de flags no `PPCContext` quando o `CR` não sobrevive ao bloco.
2. **Cache de Registradores / Redução de Spill em Superblocos:**
   - Auditar pressão de registradores ARM64 nos hot loops do JIT (`guest_tick` / física / áudio).
3. **Jump Cache de Saltos Indiretos (`bctr` / `blr`):**
   - Medir miss rate de lookup host->guest em saltos indiretos de vtables C++ do Xbox 360 (especialmente jogos UE3 como *Gears of War*).
4. **Caminhos Rápidos VMX128 -> NEON / DotProd (`asimddp`):**
   - Aproveitar `armv8.2-a` + `asimddp` / `fp16` no `a64_backend` onde o AltiVec/VMX128 faz dot-products (`vmsum*`) e reduções vetoriais, sempre com testes diferenciais contra o interpretador (lição do `tests/epicycle/ops.c` e `vmsum.S`).

---

## 3. Ideias de Kernel, Scheduler e Áudio (Inspiradas no `macXenos` e `hakuX`)

1. **Profiling com `simpleperf` no Dispositivo (`hakuX`):**
   - Compilar com `-g` + `--symfs` apontando para `libe.so` sem strip e rodar:
     `simpleperf record --app com.xeniaxclipse.emu -e cpu-clock -f 4000 --duration 10`
   - Identificar o Top 10 de funções C++ que mais consomem ciclos nos núcleos A78 antes de tentar micro-otimizações cegas.
2. **Tuning do `GuestScheduler` no 4 Big + 4 Little (`Exynos`):**
   - Avaliar impacto de `kAdaptiveSpinHotIntervalUs` / `kAdaptiveSpinBudgetUs` e contenção de locks entre threads `cpu_index = 2..5` quando não cabem simultaneamente nos 4 núcleos A78.
   - Avaliar expansão da sessão ADPF do `GuestScheduler` para incluir também a thread principal de áudio quando houver underruns.
3. **Timing de Guest & IRQL Fast Paths (`hakuX`):**
   - Analisar chamadas mais frequentes a `KeQuerySystemTime`, `KeRaiseIrql`/`KfLowerIrql` e locks de kernel em jogos pesados (*Gears of War*, *Naruto Storm 3*, *NFS Most Wanted*).
4. **Pacing de Callbacks de Áudio (`macXenos`):**
   - Caso algum jogo apresente gaps de áudio sob carga alta de CPU (mesmo com `use_dedicated_xma_thread = false`), avaliar pacing mínimo em callbacks burst no APU e ajuste de `apu_aaudio_buffer_bursts`.
5. **PGO (Profile-Guided Optimization) + ThinLTO (`emulator-core`):**
   - O `emulator-core/build.gradle` já suporta `xendroidPgoMode` e `xendroidPgoProfile`. Coletar perfis de execução real de jogos de 360 no Galaxy A55 e recompilar `libe.so` em Release com PGO para ganhar 5–12% no emulador/JIT sem alterar lógica.
