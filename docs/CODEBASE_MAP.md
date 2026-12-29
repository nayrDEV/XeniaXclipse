# XeniaXclipse — Mapa da Codebase

Documento de referência rápida com a topologia de processos, arquivos, classes, structs, funções e pontes JNI existentes em `/home/nayorauraxx/Desktop/XeniaXclipse`.

---

## 1. Arquitetura de Processos & Diretórios em Runtime

- **`com.xeniaxclipse.emu` (Processo Principal — UI leve Material 3)**
  - Hospeda `MainActivity`, catálogo GitHub `JimVulkan/radv-xclipse`, importador unificado de `.zip`, biblioteca de jogos e editor TOML.
  - Verifica e aplica rollback automático do `BootCanary` na inicialização (`XeniaXclipseApp.onCreate`).
- **`com.xeniaxclipse.emu:driver_probe` (`DriverProbeActivity`)**
  - Processo isolado apenas para abrir uma `.so` Vulkan via `adrenotools_open_libvulkan` / `dlopen`, testar `vkCreateInstance -> vkEnumeratePhysicalDevices -> vkCreateDevice` e devolver `"OK|<gpu>|<vkVer>"` ou `"ERR|<msg>"`, matando o processo em seguida (`onDestroy`).
- **`com.xeniaxclipse.emu:emu` (`EmulationActivity`)**
  - Processo isolado por sessão de jogo (`Process.killProcess` no `onDestroy`) para garantir estado limpo de `xe::Memory`, `VulkanInstance` e troca de driver Vulkan sem vazar estado global.
- **Diretórios no Android:**
  - Storage Root externo: `<externalFilesDir>/compose` (`Application.get_app_data_dir()`).
  - Config global: `<storage_root>/xenia-canary.config.toml`.
  - Config por jogo: `<storage_root>/config/<TITLEID>.config.toml`.
  - Cache de shaders/ícones/catálogo: `<storage_root>/cache/`.
  - Drivers extraídos (`ext4` executável): `<internalDataDir>/compose/driver/<sha12>/`.

---

## 2. Módulo `:emulator-core` (C++20 / NDK ARM64 + Pontes JNI)

### 2.1 `emulator-core/src/main/cpp/xclipse_hal/`
- **`xclipse_profile.h` / `xclipse_profile.cc`**
  - `enum class XclipseModel`: `kNone, k530, k540, k550, k920, k940, k950, k960, kUnknown`.
  - `kXclipseProfiles[]`: tabela `constexpr` (SSOT) com chip name, codename (`TITAN`, `ARIEL`, `TRITON`, `VANGOGHLITE`, `MAGELLAN CARL`, `GALILEO`, `JUNO`), prefixo `ro.soc.model` (`s5e8845`..`s5e9965`), compute units e flags padrão (`default_pbb`, `default_dcc`, `needs_full_db_flush`, `needs_nopf`, `has_broken_rt`, `needs_llc_policy`).
  - `DetectXclipseModelFromSoc(soc_model)`, `DetectXclipseModelFromGpuName(gpu_name)`, `DetectCurrentXclipseModel()`, `IsXclipseHost()`.
  - `SetRuntimeRadvOverrides(pbb, dcc, nggc, perf_log)` / `GetRuntimeRadvOverrides()`.
  - `BuildRadvEnvEntries(model, overrides)` / `ApplyXclipseDriverEnvironment(...)`: define `MESA_GRALLOC_LINEAR=1`, `RADV_XCLIPSE_PBB`, `RADV_XCLIPSE_DCC`, `RADV_XCLIPSE_DBFLUSH`, e condicionais `RADV_XCLIPSE_NOPF`, `RADV_XCLIPSE_LLC`, `RADV_PERFTEST=nggc`, `RADV_XCLIPSE_PERF=1`.
- **`xclipse_cpu_affinity.h` / `xclipse_cpu_affinity.cc`**
  - `PartitionCpuClusters(max_freqs_khz)` / `GetCpuClusterLayout()`: separa núcleos Little vs Big/Prime lendo `cpuinfo_max_freq`.
  - `ShouldPinGuestCpuToBigCores(cpu_index, layout, little_cpu_mask = 0)`: política pura/testável que fixa todos os 6 `Guest CPU 0..5` em Big/Prime quando o SoC possui `>= 4` núcleos Big/Prime (Exynos 1480/2200/2400/2500), ou `cpu_index <= 1` em SoCs com menos Big cores; bits marcados em `little_cpu_mask` (cvar `xclipse_little_guest_cpu_mask`, ex.: `48 = 0x30` para CPUs 4 & 5 no Mini Ninjas) roteiam workers auxiliares girando em spin para núcleos Little ociosos sem alterar timing do jogo.
  - `PinCurrentThreadToBigCores()` / `PinCurrentThreadToLittleCores()`.
  - `class XclipseAdpfSession`: wrapper RAII dinâmico sobre `APerformanceHint_*` (`libandroid.so`).
- **`xclipse_telemetry.h` / `xclipse_telemetry.cc`**
  - `ReadXclipseGpuSnapshot()`: lê `/sys/kernel/gpu/{gpu_busy,gpu_clock,gpu_max_clock,gpu_tmu}` -> `XclipseGpuSnapshot { busy_pct, clock_khz, max_clock_khz, temp_millic }`.
- **`xclipse_hal_test.cc`** & **`tools/test_xclipse_hal.sh`**
  - Testes unitários C++20 em host compilados com `-Wall -Wextra -Werror`.

### 2.2 Adaptações no Core Xenia & Pontes JNI
- **`emulator-core/build.gradle`**: default `-O3` em builds não-HWASan e `-DXENDROID_ARM64_MARCH=armv8.2-a`.
- **`emulator-core/src/main/cpp/CMakeLists.txt`**, **`gpu/vulkan/CMakeLists.txt`**, **`ui/vulkan/CMakeLists.txt`**, **`kernel/CMakeLists.txt`**: vinculam `xclipse_hal`.
- **`xenia/ui/vulkan/vulkan_instance.cc`**: quando `DetectCurrentXclipseModel() != kNone`, ignora flags do Turnip/Adreno (`AdrenoGeneration()`, `TU_DEBUG`, `FD_DEV_FEATURES`, `IR3_*`) e aplica `ApplyXclipseDriverEnvironment(...)` antes de carregar o driver customizado.
- **`xenia/ui/vulkan/vulkan_presenter.cc`**: ignora `VK_EXT_present_timing` quando `driverID == VK_DRIVER_ID_MESA_RADV` no Android para evitar falha+recriação duplicada de swapchain.
- **`xenia/gpu/shared_memory.cc`** + **`xenia/gpu/shared_memory_coalesce.h`**:
  - `shm_hoist_unused_in_submission` (default `true`, exato) marca páginas lidas no submission atual em `MakeRangeValid` e restringe a invalidação mid-pass às páginas realmente tocadas, reduzindo quebras de render pass por `shared_memory` em até `-64,6%`.
  - `shm_coalesce_stop_at_texture_watch` (default `true`, exato; helper puro `CoalesceInvalidationSubblock()` testado em `tools/test_shm_coalesce.sh`) para o coalescing de 64 KB antes de `texture_watched_pages_` (assim como já parava em páginas `gpu_written`), eliminando invalidações colaterais de texturas vizinhas a buffers dinâmicos (no The Sims 3 vizinhança: `VkPassEndBarriers: textures` `67,2 → 0,0/fr`, passes `640×720` `66,9 → 2,1/fr`).
- **`xenia/gpu/spirv_shader_translator*.cc`**: suporte a `spirv_ps_relaxed_precision` (FP16 `RelaxedPrecision` dataflow-guarded só para ALUs de cor/iluminação em PS, preservando FP32 em UVs/vPos/depth/comparações; testado por `tools/test_ps_precision.sh`) e fator racional `render_scale_075x` (`xenia/gpu/render_scale.h`, `tools/test_render_scale.sh`).
- **`xenia/gpu/vulkan/vulkan_command_processor.cc`** + **`thermal_vrs_controller.h`**: em host Xclipse, `SetupContext()` fixa thread `GPU Commands` em Big cores; `SubmitWorkerThreadMain()` fixa `GPU Submit` em Big cores e abre `XclipseAdpfSession` (16.67 ms) reportando duração por chunk. Suporte a `vulkan_shading_rate_1x_3d` (`Is1xDrawEligibleFor3dVrs` habilita VRS em draws 3D 1× depth-tested mantendo UI/2D/post-FX `kRectangleList` em `1×1`). Props live: `debug.xendroid.shm_stop_tex_coalesce`, `debug.xendroid.submit_pbe`, `debug.xendroid.resolve_copy_image`, `debug.xendroid.resolve_dcc_textures`, `debug.xendroid.shading_rate_1x_3d`.
- **`xenia/gpu/render_target_cache.{h,cc}`**, **`xenia/gpu/vulkan/vulkan_render_target_cache.{h,cc}`** + **`in_pass_resolve_logic.h`**: direct-host resolves com diagnóstico (`VkDirectRefused`, `VkDirectRectType`, `VkDirectFormatMismatch`, `VkCopyImageResolve`), `vulkan_direct_host_resolve_format_alias` (bit-exato com `SOURCE_PACK_FORMAT_OVERRIDE`), `vulkan_direct_host_resolve_depth_owned_rects`, `vulkan_direct_host_resolve_texture_only` / `color_texture_only`, **`vulkan_direct_host_resolve_copy_image`** (cópia hardware `vkCmdCopyImage` com suporte a `copy_dest_swap=1` via `SwapRedBlueHostSwizzle` em `VkComponentMapping`), **`vulkan_direct_host_resolve_dcc_textures`** (promoção `resolve_dest_copy_only` sem `STORAGE_BIT` para `>= 512 px` mantendo RDNA2 DCC + `SHADER_READ_ONLY_OPTIMAL`), fast-path de hit em `last_update_used_render_targets_` e `probe_transfers_` reutilizável, Phase 3 upscale 0.75x via blit hardware, e aviso em RADV sobre R2SS em IMR.
- **`xenia/gpu/vulkan/vulkan_texture_cache.{h,cc}`** + **`xenia/gpu/shaders/texture_load_{8,128}bpb_image.cs.slang`**: `load_to_image` cobre `k_8` (8bpb via `VK_FORMAT_R8_UINT`), `RGBA32F` (128bpb via `VK_FORMAT_R32G32B32A32_UINT`), BC1/BC4 (`k_DXT1`, `k_DXT5A` via `VK_FORMAT_R32G32_UINT`) e BC2/BC3/BC5 (`k_DXT2_3`, `k_DXT4_5`, `k_DXN` via `VK_FORMAT_R32G32B32A32_UINT` + `VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT`), base e mips (`load_levels_to_image`), além de `contents_swapped_rb_` (`RefreshBindingsForSwappedRBChange` + `SwapRedBlueHostSwizzle` em `GetView`) e `resolve_dest_copy_only_` para preservação de DCC em `vkCmdCopyImage`.
- **`xenia/gpu/vulkan/vulkan_pipeline_cache.cc`**: `CreationThread()` fixa compilação assíncrona de pipelines em Little cores no host Xclipse; suporte a `vulkan_fragment_wave32` (mantido off após A/B na Xclipse 530).
- **`xenia/kernel/guest_scheduler.cc`** & **`xenia/kernel/xthread.cc`**: `RunLoop(cpu_index)` e `XThread::Start()` usam `ShouldPinGuestCpuToBigCores(cpu, layout, xclipse_little_guest_cpu_mask)` (todos os 6 Guest CPUs em Big/Prime no Exynos 1480, exceto bits marcados em `xclipse_little_guest_cpu_mask`, roteados para Little `c0-3`) e `ApplyBackgroundIoPriority()` fixa workers `Guest I/O` em Little cores.
- **`xenia/cpu/compiler/passes/volatile_gpr_clobber.h`**, **`register_allocation_pass.cc`**, **`loop_context_promotion_pass.cc`**, **`ppc/ppc_translator.cc`**, **`backend/a64/a64_seq_memory.cc`**:
  - `a64_precise_load_clobber` (default `true`; prop `debug.xendroid.a64_precise_load_clobber`) + snapshot pre-compile `hir::LOAD_STORE_POSSIBLE_MMIO` (`StampPossibleMmioFlags()`) eliminam a marcação conservadora de todo `LOAD`/`STORE` 32-bit como clobber de voláteis (`x5–x13`) e liberam o teto `3 → 5` GPRs do `LoopContextPromotionPass` sob `OPCODE_CHECK_PREEMPT` no início do bloco (testado em `tools/test_a64_volatile_clobber.sh`, `-83,5%` a `-96,6%` spills/remats de GPR no Sims 3 e GOW1). Telemetria opcional de compilação via `a64_log_ra_stats` / `debug.xendroid.a64_ra_stats`.
- **`xenia/cpu/backend/a64/a64_emitter.cc`** & **`a64_code_cache.cc`** & **`app/src/main/AndroidManifest.xml`**:
  - `TryEmitInlineHleSync` usa LSE atomics (`casal`/`ldaddal`) sob `kA64EmitLSE`; `a64_perf_map` default `false` (override `debug.xendroid.a64_perf_map=1`) com flush em lote a cada 128 funções; `<profileable android:enabled="true" android:shell="true" />` habilita `simpleperf` PMU + símbolos em builds Release.
- **`xenia/cpu/ppc/ppc_context_barrier_policy.h`**, **`ppc_hir_builder.cc`**, **`delay_countdown_collapse_pass.cc`**, **`a64_backend.cc`**:
  - `a64_omit_branch_context_barrier` (default `true`; prop `debug.xendroid.a64_omit_branch_barrier`) omite o `OPCODE_CONTEXT_BARRIER` antes de `bcx`/`bx`/`bclrx`/`bcctrx` em Release (mantendo em `mfmsr`/`mtmsr`/`mtmsrd`/`sc` e em debug/`KEEP_CONTEXT_STORES`), destravando CR load-forwarding (`-40–45%` `ldrb`), `DeadContextStoreEliminationPass`, `DelayCountdownCollapsePass` (com fix para stores counter-derived sobrepostos em `r11`) e `LoopContextPromotionPass` (`0 → 3.500+` loops promovidos no GOW1 e NFS MW; testado em `tools/test_a64_branch_barrier.sh`). Props live extras: `debug.xendroid.a64_loop_promo`, `debug.xendroid.a64_delay_collapse`.
- **`xenia/cpu/backend/a64/a64_emitter.cc`**, **`a64_seq_memory.cc`**, **`spin_backoff_park_logic.h`**, **`a64_sequences.h`**, **`xenia/cpu/compiler/passes/memory_poll_park_pass.cc`**, **`memory_poll_park_logic.h`**, **`xenia/kernel/xthread.cc`**, **`xenia/game_quirks.cc`**:
  - `SpinPark` entry-hook para funções D3D GPU-wait sem `db16cyc`/`OPCODE_SPIN_BACKOFF` (`A64Emitter::Emit` chama `SpinWaitParkThunk` quando `IsSpinParkGuestFunction` casa e não há `OPCODE_SPIN_BACKOFF`, agora ativo também sob `guest_scheduler=false` via `NanoSleep`). Quirks XXH3-assinados promovidos para GOW1 (`4D5307D5`: `8222F460:997C9AAB10870430`, `-34,6%` ciclos totais) e NFS Most Wanted (`454107D9`: `825A5D18:0DC1A595665D1133`, `-70,5%` ciclos totais).
  - `MemoryPollParkPass` + `memory_poll_park_logic.h` (`tools/test_memory_poll_park.sh`): verifica loop-invariance real do endereço carregado (rejeita ponteiros/índices mutados via `STORE_CONTEXT`/`LOAD_CONTEXT` dentro do loop, evitando falsos positivos de 140 s no boot UE3 e estacionando apenas polls reais de endereço fixo como `82C25D1C` e `82F2A544`).
  - `SpinBackoffParkState` (`spin_backoff_park_logic.h`, `tools/test_spin_backoff_park.sh`): máquina de estados adaptativa de `SpinBackoffParkThunk` sob `guest_scheduler=false` com `site_id` (endereço da função guest em `x1`), janela de gap pós-retorno de `20 µs` (`kGapNs`) e escalonamento `0 → 30 µs → 100 µs` com `RecordWake()`. Elimina `NanoSleep` falso em draws espaçados (`>20 µs`) enquanto estaciona busy-spins contínuos.
  - `XThread::Start()` (`xthread.cc`): sob `guest_scheduler=false`, fixa threads guest dos CPUs `0..3` nos big cores (`c4-7` Cortex-A78 @ 2,75 GHz) usando `active_cpu()`.
- **`xenia/cpu/backend/a64/a64_backend.{h,cc}`**, **`a64_emitter.cc`**, **`a64_sequences.cc`**, **`xenia/cpu/compiler/passes/cross_block_context_analysis.h`**, **`loop_context_promotion_pass.cc`**:
  - `a64_unified_fpcr_ftz` (prop `debug.xendroid.a64_unified_fpcr_ftz`): unifica `fpcr_fpu = DEFAULT_VMX_FPCR` (FTZ+DN), transformando `ChangeFpcrMode()` em no-op (0 insns) e removendo checagens de modo em `lfs`/`stfs`/`frsp`/`vdot`.
  - `EmitIndirectionJumpHelper()` + 4 ponteiros de helper cacheados em `A64BackendContext`: compacta stubs inline de `bl` (`92 B → 28 B`), tail `b` (`84 B → 16 B`), `CallIndirect` PIC fallback (`96 B → 16 B`), PIC miss (`28 B → 16 B`), `EnsureSynchronizedGuestAndHostStack` (`20 B → 12 B`) e pareia `PushStackpoint` (`stp`), reduzindo `L1-icache-load-misses` em `-16,5%` relativo no Borderlands (`9,55% → 7,97%`).
  - `a64_loop_promote_max_blocks` (`[1..16]`) e `a64_loop_promote_max_regs` (`[1..10]`, pool VEC expandido `4 → 8` registradores `v24..v31`; props live `debug.xendroid.a64_loop_max_blocks` / `a64_loop_max_regs`).
- **`xenia/gpu/vulkan/in_pass_resolve_logic.h`**, **`vulkan_texture_cache.{h,cc}`**, **`vulkan_render_target_cache.cc`**, **`vulkan_command_processor.cc`**, **`command_processor.{h,cc}`**, **`pm4_command_processor_implement.h`**:
  - `vulkan_direct_host_resolve_depth_copy_image` (prop `debug.xendroid.resolve_depth_copy_image`, testado em `tools/test_resolve_copy_and_vrs.sh`): promove texturas `k_24_8` 1× como `D32_SFLOAT_S8_UINT` copy-only (`TRANSFER_DST | SAMPLED_IMAGE`, amostragem point) e resolve `kD24S8 ↔ k_24_8` via **`vkCmdCopyImage`** preservando HTILE em RDNA2/Xclipse (`kD24FS8` permanece estritamente no compute resolve por causa da escala `0,5×`/`2,0f`).
  - `CanUseDirectResolveBlit7e3ToRgba16F`: `vkCmdBlitImage` 1:1 com swizzle R↔B em hardware para `B10G11R11 → RGBA16F` quando `exp_bias == 0`.
  - `CommandProcessor::DumpGpuStallDiagnostics`: watchdog `>= 5s` em `Stall` e `PM4_WAIT_REG_MEM` (ativo apenas sob Modo Log `log_gpu_frame_time_breakdown`).
- **`xenia/patcher/CMakeLists.txt`** & **`xenia/patcher/patch_db.cc`**:
  - Embute os 503 arquivos `.patch.toml` de `patches/xenia-canary/patches/` (`~93 KiB` comprimidos) no `EmbeddedBundle` quando `build/data_repos/game-patches/patches` não existe.
  - `kDefaultEnabledBundledPatches[]` + `ApplyDefaultEnabledBundledPatches()`: ativa patches de compatibilidade validados em hardware por padrão (atualmente `0x4D5307D5` `"Black Shading Fix"` para Gears of War 1 US/EU, TU5 e Japan), mantendo override total por arquivos locais em `compose/patches/`.
- **`xenia/quirk_hierarchy_logic.h`** & **`xenia/engine_detect.h`** & **`xenia/game_quirks.{h,cc}`** & **`xenia/config.{h,cc}`** & **`xenia/emulator.cc`**:
  - Hierarquia formal de 4 camadas imposta pela máquina de estados pura `QuirkLayerPrecedence` (`quirk_hierarchy_logic.h`, testada em `tools/test_quirk_hierarchy.sh` em qualquer ordem de chamada — **`4 > 3 > 2 > 1`**), mais `config::LoadGameConfigForTitleId()` garantindo aplicação de Layer 3/4 mesmo quando o Title ID só é conhecido após montar containers GOD/ISO:
    1. **Global / Hardware (`kHostExactDefaults[]`)**: 10 otimizações matematicamente exatas aplicadas globalmente a **todos** os jogos em Mesa RADV (`vulkan_spirv_structured_forward_cf`, `vulkan_skip_aniso_without_mipmaps`, `texture_partial_reload`, `transfer_cleared_sources_as_clears`, `vulkan_skip_unused_stencil_resolve`, `vulkan_resolve_clear_in_guest_pass`, `vulkan_texture_load_to_image`, `vulkan_direct_host_resolve_format_alias`, `vulkan_direct_host_resolve_depth_owned_rects`, `vulkan_memoize_system_constants`).
    2. **Perfil da Engine (`kEngineProfiles[]` + `engine_detect.h`)**: detecção automática padrão no boot após `FinishLoadingUserModule` (`DetectAndApplyEngineProfile` em `emulator.cc` — checa imports/static libs XEX, marcadores VFS `GAME:\` como `GAME:\nativeXenon`, `GAME:\XBox2_Def.str`, `GAME:\runtime\common`, `GAME:\Scenes\HitmanBloodMoney`, e `.rdata`/`.data` ASCII + UTF-16BE, testada por `tools/test_engine_detect.sh`). Cada engine tem **código próprio único (`GameEngineCode`)** e suporte a quirks deferred por host `IsMesaRadvDriver` em `ApplyDeferredHostQuirks()`: **`ENG-SRC`** (Source Engine), **`ENG-UE3`** (Unreal Engine 3 — inclui `a64_unified_fpcr_ftz`, `a64_fast_vmx_estimates`, `LoopPromo 12b/10r`, `inline_leaf_max=64`, `vkCmdCopyImage` color + `kD24S8` depth HTILE + DCC Frame-0 + VRS 2×1 MSAA + FP16 selective PS), **`ENG-MTF`** (MT Framework — texture-only depth/color + `vkCmdCopyImage` R↔B + DCC Frame-0 + `spirv_ps_relaxed_math=0`), **`ENG-GLC`** (IO Interactive Glacier Engine 1 & 2 — Mini Ninjas, Hitman: Blood Money/Absolution/HD Pack, Kane & Lynch 1/2; `a64_native_reserved_ops=false`, `apu_pump_topup=false`, `apu_adaptive_queue=false`, `shm_unwatch_decay_frames=8`, `vulkan_msaa_single_sample_storage=true`, depth `texture_only`/`copy_image`, VRS `2×1` + FP16 PS), **`ENG-XNA`** (XNA Framework), **`ENG-UNI`** (Unity), **`ENG-CRY`** (CryEngine) e **`ENG-RAGE`** (RAGE).
    3. **Exceções por Title ID (`kQuirks[]`)**: sempre sobrescreve as camadas 1 e 2 (`QuirkLayer::kLayer3Title` + `HasActiveTitleQuirkForCvar`). Quirks verificados no Galaxy A55: **GOW1 (`4D5307D5`)**, **Borderlands GOTY (`545407E7`, `SpinPark 82C14338`, VRS `2×2` 1× 3D)**, **Mini Ninjas (`534307E4`, `SpinPark 82429858`, `xclipse_little_guest_cpu_mask=48`, `framerate_limit=30`)**, **NFS Most Wanted (`454107D9`)**, **Portal: Still Alive (`58410960`)**, **The Sims 3 (`454108E2`)** e **Resident Evil: Revelations (`43430833`, VRS `2×1` em passes 1× 3D)**.
    4. **Preferências do Usuário (`config/<TITLEID>.config.toml` + `RecordUserGameConfigOverride`)**: sempre sobrescreve todas as camadas (`QuirkLayer::kLayer4UserGameConfig`).
- **`emulator_xendroid.cpp`** & **`xendroid/compose/Emulator.java`**:
  - `probe_vulkan_driver(String driverPath, String nativeLibDir): String` -> `LoadCustomVulkanDriverHandle` + `ExerciseLoadedVulkanDriver` (`Java_xendroid_compose_driver_DriverProbeActivity_nativeProbeVulkanDriver` delega em 1 linha).
  - `xclipse_telemetry_snapshot(): long[]` -> `{busy_pct, clock_khz, max_clock_khz, temp_millic, fps*10, frame_us, shader_compiles_in_flight, host_presents}`.
  - `set_xclipse_radv_overrides(int pbb, int dcc, int nggc, int perfLog)`.
- **`xendroid/compose/Application.java`** & **`xendroid/emulator/Emulator.java`**:
  - `Application.get_app_data_dir()` público; `should_delay_load()` seguro para `null`; `support_custom_driver()` checa `/dev/sgpu`, `/dev/dri/renderD128`, `/dev/kgsl-3d0`, `/dev/mali0`.

---

## 3. Módulo `:app` (`com.xeniaxclipse.emu`)

### 3.1 `core/`
- `XeniaXclipseApp.kt`: estende `xendroid.compose.Application()`, cria `AppContainer` e executa `BootCanary` rollback no processo principal.
- `AppContainer.kt`: injeção manual leve (`deviceSummary`, `configRepository`, `driverRepository`, `gameLibraryRepository`, `backupVaultManager`).
- `DeviceCapabilities.kt`: coleta `ro.soc.model`, `/sys/kernel/gpu/*`, `/dev/sgpu`, clusters de CPU e RAM -> `DeviceSummary`.
- `StoragePermissions.kt`: verificação e Intent de `MANAGE_EXTERNAL_STORAGE` / permissões legadas.

### 3.2 `config/` (Single Source of Truth)
- `TomlConfigCodec.kt`: `TomlDocument` puro em Kotlin (parse/set/remove preservando comentários).
- `SettingSpec.kt`: `SettingCategory`, `ToggleSpec`, `ChoiceSpec`, `IntSliderSpec`, `SettingRegistry.all` (VRS `1x1..2x2`, Auto-VRS térmico, MSAA `4x->2x`, `vulkan_msaa_single_sample_storage`, `vulkan_msaa_render_to_single_sampled` [Experimental / TBDR], `vulkan_direct_host_resolve_owned_rects`, `render_target_7e3_as_r11g11b10`, `vulkan_texture_load_to_image`, `render_scale_075x`, `occlusion_query`, A2C->AlphaTest, `spirv_ps_relaxed_math`, GPL, Shader Objects, Push Descriptors, FBO/Readback UMA, `radv_pbb`/`dcc`/`nggc`/`perf_log`, resolução `1x..3x`, FPS cap 25/30/50/60, PAL-50 `use_50Hz_mode`/`video_standard`, AAudio, HUD e `touch_style`).
- `Presets.kt`: `xclipse_balanced` (seguro para todas as engines — UE3, Source, EA; limpa flags agressivas), `xclipse_max_fps` (agressivo / UE3), `high_accuracy`.
- `ConfigRepository.kt`: leitura/escrita atômica no global + overlay por jogo (`config/<TITLEID>.config.toml`) com cache em memória (`CachedDoc` invalidado por `(exists, lastModified, length)`), snapshot imutável `SettingsSnapshot(revision, values, overriddenIds)` para recomposição imediata no Compose Strong Skipping sem precisar girar a tela, `syncFromDiskIfChanged()` (sincroniza edições feitas pelo processo `:emu` ao voltar para a UI principal), espelhamento automático de `draw_resolution_scale_y`, e leitura de `RadvOverrides`.

### 3.3 `driver/`
- `DriverModels.kt`: `DriverMeta`, `InstalledDriver`, `RemoteDriverRelease`, `BootCanaryRecord`.
- `DriverPackagePipeline.kt`: pipeline único para GitHub e `.zip` local (limite 128 MB, SHA-256 + dedup, zip-slip check, `meta.json`, `minApi`, validação ELF64 AArch64 `ET_DYN`, extração atômica + `chmod 0755`).
- `GitHubDriverCatalog.kt`: consulta `JimVulkan/radv-xclipse` com ETag + cache local e `parseAndFilterReleases` para builds Android Bionic.
- `ShaderCacheStamp.kt`: invalida caches locais de host (`shaders/local`, `pipelines`, `*.vkcache`) na troca de driver ou build preservando saves e `shaders/shareable`.
- `BootCanary.kt`: arma/desarma sentinela pré-primeiro quadro e filtra rollback por `shouldRollbackForExitReason()` (só reverte em `CRASH`, `CRASH_NATIVE` ou `INITIALIZATION_FAILURE` — nunca em fechamento manual/force-stop).
- `DriverProbeActivity.kt`: executa probe Vulkan isolado em `:driver_probe`.
- `DriverRepository.kt`: coordena catálogo remoto, detecção local em `/sdcard/game`, import SAF/File, ativação + cache stamp, probe e rollback condicional via `ActivityManager.getHistoricalProcessExitReasons` (API 30+).

### 3.4 `library/`
- `GameModels.kt`: `GameFormat` (`ISO`, `XEX_FOLDER`, `ZAR`, `GOD`), `GameEntry`.
- `GameScanner.kt`: scanner puro recursivo ignorando `.zip` e `.data`.
- `GameLibraryRepository.kt`: cache JSON de jogos, auto-detecção de `/sdcard/game/XBOX 360` e extração assíncrona de título/ícone via JNI nativo.

### 3.5 `emulation/`
- `XboxInputMap.kt`: tabela única para teclado/gamepad físico e controles virtuais -> índices `0..23` do `AndroidInputDriver` (eixo Y invertido e gatilhos `0..255`).
- `TelemetryMonitor.kt`: polling `500 ms` de `xclipse_telemetry_snapshot()` + log estruturado `XeniaXclipsePerf` (1 Hz) + callback `onHeartbeat` para gravação em Modo Log.
- `DiagnosticLogRecorder.kt`: gravador 1 Hz do **Modo Log** (`compose/diagnostic_logs/session_*.txt`), lendo `/proc/self/task/*/stat` + `comm` (CPU % real por thread `Guest CPU 0..5`, `GPU Commands`, `GPU Submit`, `Audio`) e `/sys/devices/system/cpu/cpu*/cpufreq/scaling_cur_freq` (clocks por cluster), com flush periódico anti-crash e resumo automático ao sair.
- `DiagnosticLogExporter.kt`: empacotador `.zip` (`00_README_REPORT.txt` com highlights de engine/quirks/GPU, `01_telemetry_cpu_gpu.txt`, `02_xe.log` limitado head+tail, `03_xenia-canary.config.toml`, `04_game_configs/`, `05_logcat_app.txt`), compartilhado via `FileProvider` (`res/xml/file_paths.xml`).
- `EmulationSessionController.kt`: prepara cache stamp, RADV overrides (`perfLog=1` automático em Modo Log), BootCanary, argumentos Xenia (em Modo Log ativa via CLI sem sujar o TOML: `--log_append=false`, `--log_gpu_frame_time_breakdown=true`, `--log_gpu_frame_time_breakdown_passes=true`, `--vulkan_resolve_dest_diag=true`, `--vulkan_replay_stats=true`, `--a64_log_ra_stats=true`), `boot()`, polling 100 ms de diálogos nativos do Xbox 360 (`keyboard_request`, `msgbox_request`, `disc_request`, `submit*`, `cancel_all`) e controles ao vivo (`set_live_option` ordinals `0..3` e `set_framerate_limit`).

### 3.6 `update/` & `backup/`
- `update/GitHubAppUpdater.kt`: consulta releases de `nayrDEV/XeniaXclipse` com `ETag` + cache local, compara versões semânticas (`vX.Y.Z-xclipse`), seleciona o melhor APK arm64 e baixa atomicamente com validação de header ZIP (`PK\x03\x04`) para instalação in-app (`REQUEST_INSTALL_PACKAGES` + `FileProvider`).
- `backup/BackupVaultManager.kt`: cofre redundante em 3 camadas (`<storageRoot>`, snapshots rotativos internos `<storageRoot>/backups/auto/` e espelho externo `/sdcard/Documents/XeniaXclipse/Backups/` que sobrevive à desinstalação), empacotando `content/` (saves + profiles Xbox 360), `xenia-canary.config.toml`, `config/*.config.toml`, `patches/` e `library_index.json` com manifesto `00_manifest.json` + checksum SHA-256 por arquivo, auto-snapshot em upgrade/pré-update/pré-restauração, oferta automática de restauração em instalações limpas e proteção contra Zip Slip.

### 3.7 `ui/`
- `theme/XeniaTheme.kt`: Material 3 Dynamic Color + fallback Obsidian/Crimson.
- `components/UiBlocks.kt`: `SectionHeader`, `StatusPill`, `SettingControlRow` (com badge `Reinício`, linha inteira `Modifier.toggleable(role = Role.Switch)` para toggles e `IntSliderRow` com estado local sincronizado), `SettingsListBody(snapshot: SettingsSnapshot)` imune ao skip silencioso do Compose.
- `MainViewModel.kt` & `MainActivity.kt`: shell de 3 abas (`Jogos`, `Drivers`, `Ajustes`) com `rememberSaveable` para aba/busca/alvo per-game, `syncExternalConfigChanges()` + `syncBackupVault()` no `ON_RESUME`, banners proativos de nova atualização no GitHub e recuperação automática de backup externo, e deep launch via Intent (`game_path`, `radv_zip`, `preset`).
- `library/LibraryScreen.kt`, `drivers/DriversScreen.kt`, `settings/SettingsScreen.kt`: todas as superfícies de ajustes consomem `SettingsSnapshot`; `SettingsScreen` inclui cards dedicados de **Backup, Saves & Profiles (Redundante)** (Exportar/Importar `.zip`, Snapshot Agora, Restaurar Externo), **Atualizações do App (GitHub)** e **Modo Log**; `ModalBottomSheet` usa `rememberModalBottomSheetState(skipPartiallyExpanded = true)` + `navigationBarsPadding()` para abrir expandido também em landscape.
- `emulation/EmulationActivity.kt`: `SurfaceView` fullscreen (`adjustResize`), `TelemetryHudPill` + `Menu` no topo central, `GamepadOverlay` (Xendroid+ Canvas), `InGameQuickSheet` (com `SettingsSnapshot` e `skipPartiallyExpanded = true`) e exibição dos `SystemDialogs` (esconde overlay touch e pausa captura de gamepad enquanto o teclado/modal do 360 estiver aberto).
- `emulation/SystemDialogs.kt`: diálogos Material 3 para `XamShowKeyboardUI` (`XboxKeyboardDialog` com auto-foco, IME e `XboxTextInputRules.clampUtf16` preservando surrogate pairs), `XboxMessageBoxDialog` e `XboxDiscSwapDialog`.
- `emulation/gamepad/`: overlay virtual Xbox 360 portado do Xendroid+ (`GamepadOverlay.kt`, `DefaultLayouts.kt`, `OnScreenControl.kt`, `GamepadEmitter.kt`, `TouchCamera.kt`, `TouchSlide.kt`, estilos `modern` e `classic`).

### 3.8 Testes Unitários (`app/src/test/java/com/xeniaxclipse/emu/`)
- `TomlConfigCodecTest.kt`, `SettingSpecTest.kt`, `ConfigRepositorySnapshotTest.kt`, `GitHubDriverCatalogTest.kt`, `GitHubAppUpdaterTest.kt`, `BackupVaultManagerTest.kt`, `DriverPackagePipelineTest.kt`, `ShaderCacheStampTest.kt`, `GameScannerTest.kt`, `BootCanaryTest.kt`, `ProfileProvisionerTest.kt`, `XboxTextInputRulesTest.kt`, `DiagnosticLogTest.kt`.

---

## 4. Ferramentas de Bancada (`tools/`)

- `tools/test_xclipse_hal.sh`, `tools/test_render_scale.sh`, `tools/test_ps_precision.sh`, `tools/test_engine_detect.sh`, `tools/test_quirk_hierarchy.sh`, `tools/test_shm_coalesce.sh`, `tools/test_a64_volatile_clobber.sh`, `tools/test_a64_branch_barrier.sh`, `tools/test_a64_codegen_peephole.sh`, `tools/test_bit_range_ext.sh`, `tools/test_memory_poll_park.sh`, `tools/test_spin_backoff_park.sh`, `tools/test_resolve_copy_and_vrs.sh`: 13 suítes de testes C++20 em host com ASan/UBSan (`ALL PASSED`).
- `tools/padctl.py`: controlador ADB rápido em Python (`launch`, `send`, `shot`, `sample`, `status`, `stop`, lendo `/sys/kernel/gpu/gpu_tmu`).
- `tools/xclipse.lua`: console ADB em Lua — status/GPU/watch, launch, autoplay GOW1, pad/`.pad`, config pull/push, bench com backup/restore, A/B de props ao vivo, screenshots e análise de `xe.log` (`VkResolveTime`, `VkPassTime`, `VkMiscTime`, `VkDirectRefused`, `VkServeMiss`).
- `tools/pad/gow1_menu.pad`: navegação de menu por swaps para o GOW1.
- `tools/pad/gow1_auto.pad`: rota completa (menu + caminhada) para replay manual.
- `docs/XCLIPSE_CONSOLE.md`: uso do console.
- `docs/GPU_OPTIMIZATION_LOG.md`: diário de medições e mudanças de GPU.
- `docs/GOW1_GPU_COST_TABLE.md`: tabela de ms/GPU por cena e dificuldade.
- `docs/NEXT_GPU_GAIN_PLAN.md`: prioridades e próximos ganhos seguros.
- `docs/RENDER_SCALE_075X.md`: projeto do render scale 960×540 (0,75x).
- Saída dos benchmarks: `bench/<timestamp>_<nome>/` (APK, configs, screenshots, `gpu.csv`, `xe.log`, `analysis.txt`, `meta.json`).
