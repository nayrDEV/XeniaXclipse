<div align="center">

<img src="docs/assets/logo.svg" width="128" height="128" alt="XeniaXclipse Logo" />

# XeniaXclipse

**Emulador de Xbox 360 para Android focado em Samsung Exynos + GPU AMD Xclipse (Mesa RADV)**

[![Release](https://img.shields.io/github/v/release/nayrDEV/XeniaXclipse?include_prereleases&style=flat-square&color=D9304F&label=release)](https://github.com/nayrDEV/XeniaXclipse/releases/tag/v0.3.0-xclipse)
[![Platform](https://img.shields.io/badge/Android-10%2B%20(arm64--v8a)-3DDC84?style=flat-square&logo=android&logoColor=white)](https://github.com/nayrDEV/XeniaXclipse/releases)
[![Target SoC](https://img.shields.io/badge/Suporte%20Principal-Exynos%201480%20%2F%20Xclipse%20530-FF5277?style=flat-square&logo=samsung&logoColor=white)](#suporte-de-hardware)
[![Vulkan](https://img.shields.io/badge/Graphics-Vulkan%20%2B%20RADV%20Xclipse-AC162C?style=flat-square&logo=vulkan&logoColor=white)](#principais-recursos)
[![License](https://img.shields.io/badge/License-AGPL--3.0--or--later-blue?style=flat-square)](LICENSE)

[Comparativo FPS](#comparativo-xendroid-vs-xenolith-vs-xeniaxclipse) •
[Suporte de Hardware](#suporte-de-hardware) •
[Jogos Testados](#jogos-testados-720p-nativo) •
[Recursos](#principais-recursos) •
[Instalação](#instalação) •
[Compilação](#compilação)

</div>

---

O **XeniaXclipse** é um fork enxuto do **Xenia Canary / Xendroid+** feito especificamente para smartphones **Samsung Exynos com GPU AMD Xclipse (RDNA)** rodando **Mesa RADV (`radv-xclipse`)**. Em vez de flags de Adreno/Turnip ou ajustes manuais infinitos, o app aplica automaticamente otimizações exatas de GPU, afinidade Big/Little de CPU, perfis por engine e correções por jogo, com UI leve em Material 3 e gerenciador de drivers integrado.

> **Status `v0.3.0-xclipse` (Beta):** foco e validação real em **Exynos 1480 / Xclipse 530 (Galaxy A55 5G)**. Outros chips Xclipse já possuem perfil HAL em código, mas ainda não foram testados em aparelho real.

---

## Comparativo: Xendroid+ vs Xenolith vs XeniaXclipse

Mesma cena exata (**Gears of War 1 — Ato 1, saída da cela**), **720p nativo**, mesmo **Galaxy A55 5G** (Exynos 1480 / Xclipse 530 / Android 17), janela de **20 s** medida externamente via `SurfaceFlinger --latency`, `/sys/kernel/gpu/*`, `/proc` e `dumpsys meminfo`:

![Comparativo Gears of War 1: Xendroid+ vs Xenolith vs XeniaXclipse](docs/assets/beta_0_1_h2h/gow1_h2h_comparison.png)

| Emulador | FPS Médio | 1% Low | Frame Time (méd / p95 / p99) | GPU | Temp. (méd / máx) | CPU Total | PSS / RSS | Print Original |
|---|---:|---:|---:|---:|---:|---:|---:|:---:|
| **Xendroid+ v0.5.1** | `20.67` | `18.04` | `48.37 / 50.47 / 50.75 ms` | `100.0% @ 1152 MHz` | `68.1 / 69.0 °C` | `215.6%` | `1838 / 2114 MB` | [ver](docs/assets/beta_0_1_h2h/gow1_xendroid_plus_first_pose.png) |
| **Xenolith v0.1-beta** | `17.68` | `14.97` | `56.57 / 58.86 / 66.70 ms` | `100.0% @ 1025 MHz` | `66.2 / 68.0 °C` | `307.0%` | `1953 / 2192 MB` | [ver](docs/assets/beta_0_1_h2h/gow1_xenolith_first_pose.png) |
| **XeniaXclipse v0.1.0** | **`29.54`** | **`23.74`** | **`33.86 / 41.70 / 41.87 ms`** | **`82.1% @ 1300 MHz`** | `67.3 / 71.0 °C` | **`165.6%`** | `1964 / 2219 MB` | [ver](docs/assets/beta_0_1_h2h/gow1_xeniaxclipse_first_pose.png) |

**Ganho objetivo medido no Gears of War 1 (Ato 1):**
- vs **Xendroid+ v0.5.1:** **+42,9%** FPS médio (`+31,6%` no 1% low), **−30,0%** tempo de frame, **−23,2%** uso total de CPU.
- vs **Xenolith v0.1-beta:** **+67,1%** FPS médio (`+58,6%` no 1% low), **−40,1%** tempo de frame, **−46,1%** uso total de CPU.

<details>
<summary><b>Metodologia transparente (diferenças de configuração)</b></summary>

- Todos os 3 emuladores rodaram no mesmo aparelho em **720p nativo** (`draw_resolution_scale = 1`, sem render scale reduzido) usando Mesa RADV TITAN (`git-1fb017bd6f` no XeniaXclipse; `git-02e4e41743` no Xendroid+ e Xenolith).
- **Xendroid+ v0.5.1** e **Xenolith v0.1-beta** usaram suas configs instaladas (`readback_resolve = "uma"`, padrão).
- **XeniaXclipse v0.1.0** rodou com sua hierarquia automática de 4 camadas ativa: 10 otimizações exatas globais (`kHostExactDefaults`), patch embutido `Black Shading Fix` e o perfil de GOW1 (`readback_resolve = "none"`, `vulkan_msaa_single_sample_storage = true`, `vulkan_direct_host_resolve_texture_only = true`, `vulkan_direct_host_resolve_color_texture_only = true`, `spirv_ps_relaxed_precision = 2`, `spirv_ps_relaxed_math = 9`).
- Os dados brutos completos e a evolução passo a passo estão em [`docs/RELEASE_0_1_BENCHMARK_REPORT.md`](docs/RELEASE_0_1_BENCHMARK_REPORT.md).

</details>

### Comparativo Mini Ninjas (`534307E4`, `[ENG-GLC]` Glacier Engine — 720p nativo)

Mesma cena exata (**Casa do Hiro** + gameplay andando na **Vila Ninja Externa**), **720p nativo**, mesmo **Galaxy A55 5G** e **mesmo driver Mesa RADV TITAN (`02e4e41`)**:

![Comparativo Mini Ninjas: Xendroid+ v0.5.3 vs XeniaXclipse v0.3.0](docs/assets/showcase/minininjas_h2h_comparison.png)

| Emulador / Cena | FPS Médio | Frame Time | GPU (Uso @ Clock) | Temp. GPU (méd / máx) | CPU / Memória | Print Original |
|---|---:|---:|---:|---:|---:|:---:|
| **Xendroid+ v0.5.3** (Casa do Hiro, 20 s SF) | `28.75` (`1% low 19.63`) | `34.78 ms` (`p99 49.96`) | `100.0% @ 1300 MHz` | `73.1 / 75.0 °C` | `261.9%` (`GPU Cmds 74.1%`, `PSS 1620 MB`) | [ver](docs/assets/showcase/minininjas_xendroid_plus_house.png) |
| **XeniaXclipse v0.3.0** (Casa do Hiro andando, OOBE) | **`29.50–29.71`** (cap 30) | **`33.85 ms`** | **`73.7% @ 817 MHz`** (`77% @ 960` parado) | **`50.5 / 53.0 °C`** | **`147.8%`** (`Big` folgado, `-181 MB` PSS) | [ver](docs/assets/showcase/minininjas_xeniaxclipse_house.png) |
| **XeniaXclipse v0.3.0** (Vila Ninja Externa andando) | **`29.48–29.70`** (cap 30) | **`33.32 ms`** (`20.41 ms/fr` GPU) | **`80.2% @ 763 MHz`** (`648 MHz` na cena) | **`47.3 / 52.0 °C`** | `GPU Cmds 20–32%`, `CPU 0 16–27%` | [ver](docs/assets/showcase/minininjas_xeniaxclipse_village.png) |

**Ganho objetivo medido no Mini Ninjas (mesmo RADV `02e4e41`, 720p nativo):**
- **−22,6 °C a −25,8 °C na GPU** (`73,1 °C / pico 75,0 °C` no Xendroid+ → **`47,3–50,5 °C`** no XeniaXclipse, sem throttling térmico).
- **−53% a −63% menos ciclos de GPU** (`100% @ 1300 MHz` → **`73–80% @ 648–817 MHz`**) com **`29,5–30,0 FPS`** cravados andando dentro da casa (até `4.683` draws/fr) e pela Vila Ninja externa.
- **Zero crashes de áudio XAudio2** (`4/5 → 0/5` após `[ENG-GLC]` `apu_pump_topup=false` + `apu_adaptive_queue=false`) e **zero softlock na varanda** (`framerate_limit=30`). *(Xenolith não estava instalado no aparelho durante esta rodada `v0.3.0`.)*

---

## Suporte de Hardware

| SoC / Chipset | GPU (RADV codename) | CUs (perfil HAL) | Status na `v0.3.0` | Observações |
|---|---|---:|:---:|---|
| **Exynos 1480** (`s5e8845`) | **Xclipse 530** (`TITAN`) | 2 | **Suporte Principal (Testado)** | Validado no **Galaxy A55 5G** (Android 17, RADV v1.9.5). Alvo de todas as medições desta release. |
| Exynos 1580 (`s5e8855`) | Xclipse 540 (`ARIEL`) | 4 | Não testado (perfil HAL pronto) | `RADV_XCLIPSE_PBB=1`, `NOPF=1` configurados automaticamente. |
| Exynos 1680 (`s5e8865`) | Xclipse 550 (`TRITON`) | 4 | Não testado (perfil HAL pronto) | Não validado em hardware real; pode exigir ajustes de preset. |
| Exynos 2200 (`s5e9925` / `s5e9935`) | Xclipse 920 (`VANGOGHLITE`) | 6 | Não testado (perfil HAL pronto) | Não validado em hardware real. |
| Exynos 2400 (`s5e9945`) | Xclipse 940 (`MAGELLAN CARL`) | 12 | Não testado (perfil HAL pronto) | Não validado em hardware real. |
| Exynos 2500 (`s5e9955`) | Xclipse 950 (`GALILEO`) | 16 | Não testado (perfil HAL pronto) | Não validado em hardware real. |
| Exynos 2600 (`s5e9965`) | Xclipse 960 (`JUNO`) | 16 | Não testado (perfil HAL pronto) | `PBB=0`, `LLC=1` pré-configurados. Não validado em hardware real. |
| Outras GPUs (Adreno / Mali) | — | — | Fora do escopo | Sem foco nesta versão; prefira Xendroid+ / Xenolith. |

---

## Jogos Testados (720p nativo)

Medições reais no **Galaxy A55 5G (Exynos 1480 / Xclipse 530 / Mesa RADV)** — detalhes completos e critérios em [`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md):

| Jogo | Title ID | Engine | Perf. | Suporte | FPS Real | GPU / Temp | Evolução no XeniaXclipse |
|---|---|---|---:|---:|---:|---:|---|
| **Resident Evil: Revelations** | `43430833` | MT Framework (`[ENG-MTF]`) | **9.5/10** | **4.8/5** | **30.0 travados** (título, deck parado e andando) | `83–87% @ 960–1152 MHz` • `54 °C` | Título `24.9 → 30.0 FPS`; resolves `-41%` (`vkCmdCopyImage` R↔B + DCC); GPU `68 °C → 54 °C` (`-14 °C`) |
| **Gears of War 1** | `4D5307D5` | Unreal Engine 3 (`[ENG-UE3]`) | **9.0/10** | **4.5/5** | **29.54 avg** Ato 1 / **30.65** menu (cap 30) | `82–90% @ 1300 MHz` • `62–67 °C` | `~22` → `29.54 FPS`; ciclos CPU `-39,2%`; sombras pretas corrigidas automaticamente |
| **Mini Ninjas** | `534307E4` | Glacier Engine (`[ENG-GLC]`) | **9.5/10** | **4.5/5** | **29.5–30.0** Casa & Vila externa andando (cap 30) | `60–89% @ 648–864 MHz` • `45–52 °C` | Casa andando `17–23 → 29.5–30.0 FPS` + vila externa `29.5–29.7 FPS`; fix spinlock XAudio2 (`4/5 → 0/5`), cap 30 (fix varanda) e perfil `[ENG-GLC]` pronto p/ Hitman |
| **Portal: Still Alive** (GOD) | `58410960` | Source Engine (`[ENG-SRC]`) | **9.0/10** | **4.5/5** | **29.9 HUD** (`24.96 avg` c/ loading) | `73% @ 648 MHz` • `52 °C` | Boot GOD→Menu 3D: `1/6` → `5/5` (`100%`) estável |
| **Borderlands GOTY** | `545407E7` | Unreal Engine 3 (`[ENG-UE3]`) | **8.5/10** | **4.5/5** | **28.33 avg** Fyrestone (picos **28.60**) | `85.7% @ 1300 MHz` • `61–65 °C` | `20–24 FPS` c/ deadlocks → `28.33 FPS` (`0` freezes); A64 FPCR FTZ + I-cache `-16,5%` + `kD24S8` HTILE + VRS `2×2` (`-10 °C`) |
| **NFS: Most Wanted (2005)** | `454107D9` | EA Render | **7.5/10** | **4.5/5** | **32.95 avg** (picos `35.5` na pista) | `100% @ 1300 MHz` • `66–71 °C` | `6–8 FPS` (garagem c/ R2SS IMR) → `31.1–32.95 FPS` na corrida (`51.3` garagem) |
| **The Sims 3** | `454108E2` | EAGL | **6.5/10** | **4.0/5** | **60** mapa / **30** casa / **18.6** vizinhança | `75% @ 648 MHz` • `56 °C` | Barreiras de textura na vizinhança: `67.2 → 0.0 / frame` (`-100%`) |

### Correção Automática de Sombras (Gears of War 1)

O APK já embute **503 patches** e ativa automaticamente o patch oficial **Black Shading Fix** para `4D5307D5` (US/EU, TU5 e JP), eliminando os polígonos pretos na cutscene inicial e subindo o FPS:

![Black Shading Fix antes e depois](docs/assets/showcase/gow1_black_shading_comparison.png)

### Screenshots in-game (XeniaXclipse v0.1.0, 720p nativo)

| NFS: Most Wanted (`35.5 FPS • 27.1 ms`) | Portal: Still Alive (`29.9 FPS • 52 °C`) | The Sims 3 (`18.6 FPS • vizinhança`) |
|:---:|:---:|:---:|
| ![NFS MW](docs/assets/showcase/nfsmw_race.png) | ![Portal](docs/assets/showcase/portal_chamber00.png) | ![The Sims 3](docs/assets/showcase/sims3_neighborhood.png) |

---

## Principais Recursos

- **Auto-Update integrado ao GitHub (`nayrDEV/XeniaXclipse`):** verifica automaticamente novas releases (com `ETag` + cache offline), exibe banner no topo quando há versão nova, **cria backup redundante automático antes de atualizar** e baixa/instala o APK arm64 direto pelo app.
- **Backup Redundante em 3 Camadas para Saves, Profiles & Configs (`SHA-256`):** protege automaticamente `content/` (saves + profiles Xbox 360), configs global/por jogo, patches customizados e biblioteca entre versões — com snapshots rotativos internos + **espelho externo em `/sdcard/Documents/XeniaXclipse/Backups/`** que sobrevive até à desinstalação completa do app, **oferta automática de restauração em 1 toque** em instalações limpas, e botões de **Exportar Tudo (`.zip`)** e **Importar / Restaurar (`.zip`)** com validação SHA-256, proteção contra Zip Slip e rollback pré-restauração.
- **Driver RADV automatizado:** catálogo integrado ligado ao GitHub **`JimVulkan/radv-xclipse`**, importação de `.zip` local com validação ELF64/SHA-256, probe Vulkan em processo isolado (`:driver_probe`), limpeza automática de cache de shader na troca de driver e **BootCanary** com rollback apenas em crash real.
- **Hierarquia automática de 4 camadas com detecção padrão de engine (`4 > 3 > 2 > 1`):** imposta formalmente por `QuirkLayerPrecedence` em qualquer ordem de carregamento (`Global RADV [10 defaults exatos]` → `Perfil da Engine` autodetectado por padrão via `.xex`/VFS/PE com códigos `[ENG-SRC]`, `[ENG-UE3]`, `[ENG-MTF]`, `[ENG-GLC]`, `[ENG-XNA]`, `[ENG-UNI]`, `[ENG-CRY]`, `[ENG-RAGE]` → `Quirks por Title ID` sobrescrevendo a engine quando há exceção → `Config do Usuário` sempre vencendo tudo).
- **Otimizações de GPU para Xclipse (RDNA2):** resolves diretos `format_alias` bit-exato, `depth_owned_rects`, resolves `texture_only` (color/depth), **`vkCmdCopyImage` direto para resolves 1× color com swizzle R↔B (`VkComponentMapping`) e depth `kD24S8 ↔ k_24_8` preservando DCC/HTILE em RDNA2**, **VRS `2×1`/`2×2` seletivo para passes 1× 3D** (mantendo UI/HUD/cel-outlines em `1×1`), FP16 seletivo com guarda de dataflow em pixel shaders (`spirv_ps_relaxed_precision`), upload `load_to_image` direto para `BC1–BC5`, `k_8` (8bpb) e `RGBA32F` (128bpb), fast-path no `RenderTargetCache`, `shm_coalesce_stop_at_texture_watch` e `shm_hoist_unused_in_submission` (`-64,6%` quebras de pass no NFS MW).
- **Otimizações de CPU/JIT ARM64:** afinidade Big/Little (`Guest CPU 0..5` nos Cortex-A78 + `xclipse_little_guest_cpu_mask` para isolar workers auxiliares girando em spin nos Cortex-A55 ociosos; `I/O` e compilação de pipelines nos Cortex-A55), `a64_unified_fpcr_ftz` (elimina `msr FPCR` serializantes), `EmitIndirectionJumpHelper()` compactando stubs de chamada (`-16,5%` misses de L1 I-cache no Borderlands), promoção de loops expandida (`12` blocos / `10` regs / `8` VECs), rastreio preciso de clobber de GPRs voláteis (`-83%` a `-97%` spills), atomics LSE (`casal`/`ldaddal`), remoção de `CONTEXT_BARRIER` redundante antes de branches (`0 → 3.500+` loops promovidos), `SpinPark` em busy-waits D3D, peepholes A64, fast paths VMX128 FP, mutex TTAS+`tpidr_el0`, relógio `cntvct_el0`, correção de vazamento de 40 MiB no XMA e `vulkan_memoize_system_constants`.
- **Modo Log (Diagnóstico em 1 toque):** toggle em **Ajustes → Diagnóstico** que ativa profiling detalhado via CLI (sem sujar o `.toml`), grava telemetria 1 Hz de GPU + uso de CPU por thread (`/proc/self/task/*/stat`) + clocks Big/Little, exibe pill `● LOG` no HUD e exporta um pacote `.zip` pronto para compartilhar (`00_README_REPORT.txt`, telemetria, `xe.log`, configs e logcat).
- **UI leve em Material 3:** 3 abas (`Jogos`, `Drivers`, `Ajustes`) com `SettingsSnapshot` imutável e cache em memória (atualização instantânea de toggles/chips/sliders sem precisar girar a tela + sincronização automática de edições do processo `:emu`), presets prontos (`Padrão Xclipse`, `Agressivo / Max FPS`, `Econômico 0.75x / 30 FPS`, `Alta Precisão`), menu rápido in-game sem ANR, diálogos nativos do Xbox 360 (teclado virtual, MessageBox, troca de disco), controles virtuais estilo Xendroid+ com **auto-hide quando um gamepad físico é conectado** e suporte a `PAL-50`.
- **503 patches embutidos** no APK (override por arquivos locais em `compose/patches/`).

---

## Instalação

1. Baixe o APK em [**Releases → `v0.3.0-xclipse`**](https://github.com/nayrDEV/XeniaXclipse/releases/tag/v0.3.0-xclipse) (`XeniaXclipse-v0.3.0-arm64.apk`).
2. Instale no aparelho (**Android 10+**, `arm64-v8a`) e conceda acesso ao armazenamento quando solicitado.
3. Se você já usou o app antes, seus saves/profiles/configs são preservados automaticamente (inclusive após desinstalação via `/sdcard/Documents/XeniaXclipse/Backups/`).
4. Na aba **Drivers**, baixe uma build Android do `JimVulkan/radv-xclipse` ou importe um `.zip` local.
5. Na aba **Jogos**, aponte para a pasta com seus backups legais de Xbox 360 (`.iso`, `.xex`, `.zar` ou `GOD`).
6. Deixe o preset em **Padrão Xclipse (Balanceado)** — quirks por engine/jogo e patches verificados são aplicados automaticamente.

> **Aviso legal:** o XeniaXclipse **não inclui** jogos, BIOS, firmware ou chaves do Xbox 360. Use apenas backups obtidos legalmente.

---

## Compilação

Requisitos: **JDK 21**, **Android SDK (API 35)** e **Android NDK r27+** com CMake.

```bash
# Testes C++20 em host (ASan/UBSan)
for t in tools/test_*.sh; do bash "$t"; done

# Testes unitários Kotlin + build Release ARM64
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew :app:testDebugUnitTest :app:assembleRelease
```

O APK gerado sai em `app/build/outputs/apk/release/app-release.apk`.

---

## Limitações Conhecidas (`v0.3.0`)

- **Apenas Exynos 1480 / Xclipse 530 foi testado em hardware real.** Os demais perfis Xclipse existem no HAL (`xclipse_profile.h`), mas não estão validados.
- **The Sims 3 (vizinhança zoom-out)** ainda fica em ~`18.6 FPS` por gargalo de CPU guest (GPU sobra em `75% @ 648 MHz`).
- **Térmica do A55:** sessões longas acima de `70 °C` fazem o governador reduzir o clock da GPU/CPU. Use o preset **Econômico (Bateria / 30 FPS)** para sessões prolongadas.
- **`render_scale_075x` (960×540)** é opcional/experimental (mais rápido e frio, porém mais serrilhado).
- **Build assinada com chave de debug** nesta beta `v0.3.0`.

## Documentação Técnica

- [`docs/COMPATIBILITY.md`](docs/COMPATIBILITY.md) — lista de compatibilidade (`0–10` performance, `0–5` suporte) e perfis de engine
- [`docs/RELEASE_0_1_BENCHMARK_REPORT.md`](docs/RELEASE_0_1_BENCHMARK_REPORT.md) — relatório completo H2H + evolução antes/depois
- [`docs/CODEBASE_MAP.md`](docs/CODEBASE_MAP.md) — arquitetura, módulos e pontes JNI
- [`docs/GPU_OPTIMIZATION_LOG.md`](docs/GPU_OPTIMIZATION_LOG.md) — diário cronológico de medições GPU
- [`docs/CPU_OPTIMIZATION_ROADMAP.md`](docs/CPU_OPTIMIZATION_ROADMAP.md) — Mordidas 1–7 de CPU/JIT e próximos passos
- [`docs/XENIA_INEFFICIENCY_AUDIT.md`](docs/XENIA_INEFFICIENCY_AUDIT.md) — auditoria completa e backlog v0.2+

---

## Créditos e Licença

O código próprio do **XeniaXclipse** e os componentes herdados do **Xendroid+** estão licenciados sob [**AGPL-3.0-or-later**](LICENSE). Componentes de terceiros preservam suas licenças originais em [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md).

Agradecimentos aos projetos que tornaram esta base possível:
- [**Xenia**](https://github.com/xenia-project/xenia) / [**Xenia Canary**](https://github.com/xenia-canary/xenia-canary)
- **Xendroid+** (`phforner0`) & **Xenolith**
- [**JimVulkan / radv-xclipse**](https://github.com/JimVulkan/radv-xclipse) (drivers Mesa RADV para Xclipse)
- `xenia-edge`, `xendroid-mali`, `XDroid360`, `aX360e`, `ptolemy`, `macXenos` e `hakuX` (referências e avisos completos em `THIRD-PARTY-NOTICES.md`)
