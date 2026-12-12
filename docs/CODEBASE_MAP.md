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
- **`xenia/gpu/vulkan/vulkan_command_processor.cc`**: em host Xclipse, `SetupContext()` fixa thread `GPU Commands` em Big cores; `SubmitWorkerThreadMain()` fixa `GPU Submit` em Big cores e abre `XclipseAdpfSession` (16.67 ms) reportando duração por chunk.
- **`xenia/gpu/vulkan/vulkan_render_target_cache.cc`**: direct-host resolves com diagnóstico (`VkDirectRefused`, `VkDirectRectType`, `VkDirectFormatMismatch`) e o filtro experimental `vulkan_direct_host_resolve_owned_rects`, que só usa retângulos EDRAM do mesmo tipo (color/depth) do resolve e ignora faixas aliasadas da outra superfície (UE3).
- **`xenia/gpu/vulkan/vulkan_pipeline_cache.cc`**: `CreationThread()` fixa compilação assíncrona de pipelines em Little cores no host Xclipse.
- **`xenia/kernel/guest_scheduler.cc`**: `RunLoop(cpu_index)` fixa `cpu_index <= 1` em Big cores no host Xclipse.
- **`xenia/game_quirks.cc`**: inclui quirks GPU do Xenolith `e944cb8d` (`0x4D530A26` Gears Judgment, `0x534307F6` Batman AA, `0x5553085D` AC Brotherhood), suporte a `IsMesaRadvDriver` (`kMesaRadv`), e perfil GPU verificado para **Gears of War 1 (`0x4D5307D5`)** em RADV/Xclipse (`occlusion_query="fake"`, `readback_resolve="none"`, `spirv_ps_relaxed_math=9`, `vulkan_texture_load_to_image`, `render_target_7e3_as_r11g11b10`, `vulkan_msaa_single_sample_storage`, `vulkan_shading_rate=1`).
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
- `AppContainer.kt`: injeção manual leve (`deviceSummary`, `configRepository`, `driverRepository`, `gameLibraryRepository`).
- `DeviceCapabilities.kt`: coleta `ro.soc.model`, `/sys/kernel/gpu/*`, `/dev/sgpu`, clusters de CPU e RAM -> `DeviceSummary`.
- `StoragePermissions.kt`: verificação e Intent de `MANAGE_EXTERNAL_STORAGE` / permissões legadas.

### 3.2 `config/` (Single Source of Truth)
- `TomlConfigCodec.kt`: `TomlDocument` puro em Kotlin (parse/set/remove preservando comentários).
- `SettingSpec.kt`: `SettingCategory`, `ToggleSpec`, `ChoiceSpec`, `IntSliderSpec`, `SettingRegistry.all` (VRS `1x1..2x2`, Auto-VRS térmico, MSAA `4x->2x`, `vulkan_msaa_single_sample_storage`, `vulkan_direct_host_resolve_owned_rects`, `render_target_7e3_as_r11g11b10`, `vulkan_texture_load_to_image`, `occlusion_query`, A2C->AlphaTest, `spirv_ps_relaxed_math`, GPL, Shader Objects, Push Descriptors, FBO/Readback UMA, `radv_pbb`/`dcc`/`nggc`/`perf_log`, resolução `1x..3x`, FPS cap, AAudio, HUD e `touch_style`).
- `Presets.kt`: `xclipse_balanced`, `xclipse_max_fps`, `high_accuracy`.
- `ConfigRepository.kt`: leitura/escrita atômica no global + overlay por jogo (`config/<TITLEID>.config.toml`), espelhamento automático de `draw_resolution_scale_y`, e leitura de `RadvOverrides`.

### 3.3 `driver/`
- `DriverModels.kt`: `DriverMeta`, `InstalledDriver`, `RemoteDriverRelease`, `BootCanaryRecord`.
- `DriverPackagePipeline.kt`: pipeline único para GitHub e `.zip` local (limite 128 MB, SHA-256 + dedup, zip-slip check, `meta.json`, `minApi`, validação ELF64 AArch64 `ET_DYN`, extração atômica + `chmod 0755`).
- `GitHubDriverCatalog.kt`: consulta `JimVulkan/radv-xclipse` com ETag + cache local e `parseAndFilterReleases` para builds Android Bionic.
- `ShaderCacheStamp.kt`: invalida caches locais de host (`shaders/local`, `pipelines`, `*.vkcache`) na troca de driver ou build preservando saves e `shaders/shareable`.
- `BootCanary.kt`: arma/desarma sentinela pré-primeiro quadro e consome registro de rollback após crash.
- `DriverProbeActivity.kt`: executa probe Vulkan isolado em `:driver_probe`.
- `DriverRepository.kt`: coordena catálogo remoto, detecção local em `/sdcard/game`, import SAF/File, ativação + cache stamp, probe e rollback.

### 3.4 `library/`
- `GameModels.kt`: `GameFormat` (`ISO`, `XEX_FOLDER`, `ZAR`, `GOD`), `GameEntry`.
- `GameScanner.kt`: scanner puro recursivo ignorando `.zip` e `.data`.
- `GameLibraryRepository.kt`: cache JSON de jogos, auto-detecção de `/sdcard/game/XBOX 360` e extração assíncrona de título/ícone via JNI nativo.

### 3.5 `emulation/`
- `XboxInputMap.kt`: tabela única para teclado/gamepad físico e controles virtuais -> índices `0..23` do `AndroidInputDriver` (eixo Y invertido e gatilhos `0..255`).
- `TelemetryMonitor.kt`: polling `500 ms` de `xclipse_telemetry_snapshot()` + log estruturado `XeniaXclipsePerf` (1 Hz).
- `EmulationSessionController.kt`: prepara cache stamp, RADV overrides, BootCanary, argumentos Xenia, `boot()` e controles ao vivo (`set_live_option` ordinals `0..3` e `set_framerate_limit`).

### 3.6 `ui/`
- `theme/XeniaTheme.kt`: Material 3 Dynamic Color + fallback Obsidian/Crimson.
- `components/UiBlocks.kt`: `SectionHeader`, `StatusPill`, `SettingControlRow` (com badge `Reinício`), `SettingsListBody`.
- `MainViewModel.kt` & `MainActivity.kt`: shell de 3 abas (`Jogos`, `Drivers`, `Ajustes`) + deep launch via Intent (`game_path`, `radv_zip`, `preset`).
- `library/LibraryScreen.kt`, `drivers/DriversScreen.kt`, `settings/SettingsScreen.kt`.
- `emulation/EmulationActivity.kt`: `SurfaceView` fullscreen, `TelemetryHudPill` + `Menu` no topo central, `GamepadOverlay` (Xendroid+ Canvas) e `InGameQuickSheet`.
- `emulation/gamepad/`: overlay virtual Xbox 360 portado do Xendroid+ (`GamepadOverlay.kt`, `DefaultLayouts.kt`, `OnScreenControl.kt`, `GamepadEmitter.kt`, `TouchCamera.kt`, `TouchSlide.kt`, estilos `modern` e `classic`).

### 3.7 Testes Unitários (`app/src/test/java/com/xeniaxclipse/emu/`)
- `TomlConfigCodecTest.kt`, `SettingSpecTest.kt`, `GitHubDriverCatalogTest.kt`, `DriverPackagePipelineTest.kt`, `ShaderCacheStampTest.kt`, `GameScannerTest.kt`, `BootCanaryTest.kt`.

---

## 4. Ferramentas de Bancada (`tools/`)

- `tools/test_xclipse_hal.sh`: testes C++ do HAL no host (`xclipse_hal_test: ALL PASSED`).
- `tools/xclipse.lua`: console ADB em Lua — status/GPU/watch, launch, autoplay GOW1, pad/`.pad`, config pull/push, bench com backup/restore, A/B de props ao vivo, screenshots e análise de `xe.log` (`VkResolveTime`, `VkPassTime`, `VkMiscTime`, `VkDirectRefused`, `VkServeMiss`).
- `tools/pad/gow1_menu.pad`: navegação de menu por swaps para o GOW1.
- `tools/pad/gow1_auto.pad`: rota completa (menu + caminhada) para replay manual.
- `docs/XCLIPSE_CONSOLE.md`: uso do console.
- `docs/GPU_OPTIMIZATION_LOG.md`: diário de medições e mudanças de GPU.
- `docs/GOW1_GPU_COST_TABLE.md`: tabela de ms/GPU por cena e dificuldade.
- `docs/NEXT_GPU_GAIN_PLAN.md`: prioridades e próximos ganhos seguros.
- `docs/RENDER_SCALE_075X.md`: projeto do render scale 960×540 (0,75x).
- Saída dos benchmarks: `bench/<timestamp>_<nome>/` (APK, configs, screenshots, `gpu.csv`, `xe.log`, `analysis.txt`, `meta.json`).
