# Relatório de Benchmark — XeniaXclipse `v0.1.0-xclipse`

Todas as medições abaixo foram coletadas em hardware real no **Samsung Galaxy A55 5G** (`Exynos 1480 / s5e8845`, `4× Cortex-A78 @ 2.75 GHz + 4× Cortex-A55 @ 2.05 GHz`, **GPU AMD Xclipse 530**, Android 17). Nenhum número foi estimado ou interpolado.

---

## 1. Comparativo Head-to-Head (`Gears of War 1`, Ato 1 — saída da cela)

- **Cena idêntica:** mesma pose inicial de câmera após a abertura da cela (`Gears of War 1`, `4D5307D5`).
- **Resolução interna:** **720p nativo** (`draw_resolution_scale = 1`, `render_scale_075x = false`) nos três emuladores.
- **Coleta:** janela de **20 s** medida via `dumpsys SurfaceFlinger --latency` (timestamps de apresentação em nanossegundos), `/sys/kernel/gpu/{gpu_busy,gpu_clock,gpu_tmu}`, `/proc/<pid>/task/*/stat` e `dumpsys meminfo`.
- **Drivers Mesa RADV TITAN:**
  - XeniaXclipse `v0.1.0`: `Mesa 27.0.0-devel-lto (git-1fb017bd6f)`
  - Xendroid+ `v0.5.1` e Xenolith `v0.1-beta`: `Mesa 27.0.0-devel-lto (git-02e4e41743)`
- **Diferença transparente de configuração:** Xendroid+ e Xenolith usaram suas configs instaladas (`readback_resolve = "uma"`, padrão). O XeniaXclipse usou sua hierarquia automática de 4 camadas (`kHostExactDefaults` + patch embutido `Black Shading Fix` + quirks de GOW1: `readback_resolve = "none"`, `vulkan_msaa_single_sample_storage = true`, `vulkan_direct_host_resolve_texture_only = true`, `vulkan_direct_host_resolve_color_texture_only = true`, `spirv_ps_relaxed_precision = 2`, `spirv_ps_relaxed_math = 9`).

| Métrica | Xendroid+ `v0.5.1` | Xenolith `v0.1-beta` | XeniaXclipse `v0.1.0` | Δ vs Xendroid+ | Δ vs Xenolith |
|---|---:|---:|---:|---:|---:|
| **FPS médio (SF)** | `20.67` | `17.68` | **`29.54`** | **+42,9%** | **+67,1%** |
| **1% Low FPS** | `18.04` | `14.97` | **`23.74`** | **+31,6%** | **+58,6%** |
| **Frame time médio** | `48.37 ms` | `56.57 ms` | **`33.86 ms`** | **−30,0%** | **−40,1%** |
| **Frame time p95 / p99** | `50.47 / 50.75 ms` | `58.86 / 66.70 ms` | **`41.70 / 41.87 ms`** | −17,4% / −17,5% | −29,2% / −37,2% |
| **GPU Busy / Clock médio** | `100.0% @ 1152 MHz` | `100.0% @ 1025 MHz` | **`82.1% @ 1300 MHz`** | −17,9 pp | −17,9 pp |
| **Temperatura GPU (méd / máx)** | `68.1 / 69.0 °C` | `66.2 / 68.0 °C` | `67.3 / 71.0 °C` | −0,8 °C méd | +1,1 °C méd |
| **CPU Total (`%` de 1 core)** | `215.6%` | `307.0%` | **`165.6%`** | **−23,2%** | **−46,1%** |
| **Top Thread Guest CPU** | `Guest CPU 3`: `112.5%` | `Guest CPU 0/3`: `112.8% / 112.6%` | **`Guest CPU 3`: `40.5%`** | **−64,0%** | **−64,0%** |
| **GPU Commands CPU** | `25.1%` | `24.5%` | `32.8%` | +7,7 pp (mais FPS) | +8,3 pp (mais FPS) |
| **Memória PSS / RSS** | `1838.3 / 2113.7 MB` | `1952.9 / 2192.0 MB` | `1963.5 / 2219.2 MB` | +6,8% PSS | +0,5% PSS |
| **Frames medidos (SF)** | `524` (`21.01 s`) | `442` (`20.09 s`) | `696` (`20.70 s`) | — | — |

### Capturas exatas

![Comparativo GOW1](assets/beta_0_1_h2h/gow1_h2h_comparison.png)

- Individuais em resolução cheia:
  - [`gow1_xendroid_plus_first_pose.png`](assets/beta_0_1_h2h/gow1_xendroid_plus_first_pose.png)
  - [`gow1_xenolith_first_pose.png`](assets/beta_0_1_h2h/gow1_xenolith_first_pose.png)
  - [`gow1_xeniaxclipse_first_pose.png`](assets/beta_0_1_h2h/gow1_xeniaxclipse_first_pose.png)

---

## 2. Evolução Interna do XeniaXclipse (Antes vs Depois)

### 2.1 GPU / Resolves / Estabilidade (720p nativo)

| Jogo | Métrica | Antes | Depois (`v0.1.0`) | Ganho / Causa |
|---|---|---:|---:|---|
| **Gears of War 1** (`4D5307D5`) | Ato 1 (cela) FPS | `~22 FPS` | **`29.54 FPS`** (cap 30) | Resolves diretos (`format_alias`, `depth_owned_rects`, `texture_only`), FP16 PS, Black Shading Fix |
| **Gears of War 1** (`4D5307D5`) | Cutscene Dom (`cut_10_t50s`) | `23.6 FPS` (polígonos pretos) | **`30.0 FPS`** (limpo) | Patch oficial `Black Shading Fix` embutido e ativo por padrão |
| **NFS Most Wanted** (`454107D9`) | Garagem 3D | `6–8 FPS` (R2SS IMR) | **`48.6–51.3 FPS`** | Substituição de R2SS emulado em IMR por `vulkan_msaa_single_sample_storage` |
| **NFS Most Wanted** (`454107D9`) | Quick Race (pista) | `25–30 FPS` (`125.6` splits SHM/fr) | **`31.10–32.95 FPS`** (picos `35.5`) | `shm_hoist_unused_in_submission` (`-64,6%` quebras de pass), afinidade Big/Little |
| **Portal: Still Alive** (`58410960`) | Boot GOD → Menu 3D | `1/6` | **`5/5` (`100%`)** | Quirk Source Engine (`a64_native_reserved_ops=false`, `apu_pump_topup=false`, `apu_adaptive_queue=false`) + folga pós-callback |
| **Portal: Still Alive** (`58410960`) | Câmara 00 | — | **`29.9 FPS` HUD** (`73% @ 648 MHz`, `52 °C`) | `24.96 FPS` médio no log de 18 s incluindo transição de loading |
| **The Sims 3** (`454108E2`) | Barreiras textura (vizinhança) | `67.2 / frame` | **`0.0 / frame` (`-100%`)** | BC1–BC5 `load_to_image` + `shm_coalesce_stop_at_texture_watch` (`640×720`: `66.9 → 2.1 passes/fr`) |

### 2.2 CPU / JIT ARM64 / Memória (Mordidas 1–7, `simpleperf` 8 s)

| Jogo / Etapa | Métrica | Antes | Depois | Δ |
|---|---|---:|---:|---:|
| **GOW1** (Mordida 1) | Spills + remats GPR (12k fns) | `1.214` | `41` | **−96,6%** |
| **The Sims 3** (Mordida 1) | Spills + remats GPR (14k fns) | `3.549` | `587` | **−83,5%** |
| **GOW1** (Mordida 3) | Loops promovidos (`LoopContextPromo`) | `0` | `3.500+` | **desbloqueado** |
| **GOW1** (Mordida 3) | Taxa de miss `L1-icache` | `3,43%` | `2,82%` | **−17,8%** |
| **GOW1** (Mordida 4 — `SpinPark`) | `cpu-cycles:u` / `instructions:u` | `9,99B / 16,95B` | `6,53B / 8,45B` | **−34,6% / −50,1%** |
| **NFS MW** (Mordida 4 — `SpinPark`) | `cpu-cycles:u` / `instructions:u` | `6,71B / 15,04B` | `1,98B / 1,31B` | **−70,5% / −91,3%** |
| **GOW1** (Mordida 5 — Peepholes) | `sub_825EF0E8` (`mov wN, wN`) | `316` | `0` | **−100%** |
| **GOW1** (Mordida 6 — VMX/Mutex/XMA) | `cpu-cycles:u` / `L1d loads` | `6,58B / 3,70B` | `6,20B / 3,31B` | **−5,8% / −10,4%** |
| **GOW1** (Mordida 7 — GPU Cmds/SHM) | `simpleperf` Top-25 `GPU Commands` | `894,3M` | `818,6M` | **−8,5%** |
| **GOW1 Acumulado (Pré-SpinPark → M7)** | `cpu-cycles:u` / `instructions:u` / `L1d loads` | `9,99B / 16,95B / 8,37B` | **`6,07B / 7,86B / 3,33B`** | **−39,2% / −53,6% / −60,2%** |

---

## 3. Verificação do Build `v0.1.0-xclipse`

- **Commit:** `6d9e0115a` (UI/lifecycle sem ANR, auto-hide de controles touch com gamepad físico, presets globais atualizados, `GuestScheduler::Pause` limitado a ~1,5 s com rejeição segura de XSAV parcial, repolls temporizados incondicionais).
- **APK Release:** `XeniaXclipse-v0.1.0-arm64.apk` (`88.379.435 bytes`, `SHA-256: 98dba5071fc4821dff0fb2357ef1e188672f0d0ee3a0ec6fd1dbd7c39d2dcff4`).
- **Testes:** 9 suítes C++20 em host (`ASan/UBSan`, `tools/test_*.sh`) + testes unitários Kotlin (`:app:testDebugUnitTest`).
