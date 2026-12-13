# HANDOFF — XeniaXclipse / AMD Xclipse 530 (Para DeepSeek v4.1 Flash no OpenCode)

Você está assumindo o **XeniaXclipse** (`/home/nayorauraxx/Desktop/XeniaXclipse`, package `com.xeniaxclipse.emu`), um fork Vulkan do Xenia Canary para Android focado em **Samsung Exynos com GPU AMD Xclipse 530 (RDNA2, RADV `radv-xclipse`, poucos CUs, sem 10 MB de EDRAM)**.

> **IMPORTANTE:** Use o modelo **`deepseek/deepseek-flash`** (API paga do usuário — **NÃO** use modelos `-free`).

---

## 0. Regras do Usuário
- Responder em **português do Brasil**, direto, transparente e conciso.
- **Nunca inventar números:** usar apenas medições reais de `xe.log`, telemetria (`/sys/kernel/gpu/*`, `XeniaXclipsePerf:I`) e screenshots.
- **Sempre** que analisar logs de GPU de um jogo, imprimir a **tabela de custo em ms/frame + nota de dificuldade (0–10)** de cada pass/resolve/misc.
- **Autonomia total** para compilar, instalar via ADB, testar configs/C++ e rodar benchmarks, **mas**:
  - Não matar o jogo se o usuário estiver jogando no aparelho sem avisar.
  - Dar intervalos de resfriamento (GPU ≤ 52 °C via `/sys/kernel/gpu/gpu_tmu`) entre benchmarks pesados.
  - Sempre limpar `debug.xendroid.*` props, remover configs temporárias de teste e desligar `log_gpu_frame_time_breakdown` / `log_gpu_frame_time_breakdown_passes` ao terminar.
- Código profissional, limpo, modular, sem repetição de código.
- Documentar mudanças e medições em `docs/GPU_OPTIMIZATION_LOG.md` e `docs/CODEBASE_MAP.md`.

---

## 1. Ambiente & Dispositivo
- **Repo:** `/home/nayorauraxx/Desktop/XeniaXclipse` (branch `master`).
- **Aparelho:** Samsung Galaxy A55 5G (`RXCXB05B1FZ`), Exynos 1480 (`s5e8845`), Android 17 (API 37), GPU AMD Xclipse 530 (`RADV TITAN`).
- **ADB:** `/home/nayorauraxx/Android/Sdk/platform-tools/adb -s RXCXB05B1FZ`
- **JDK:** `JAVA_HOME=/usr/lib/jvm/java-21-openjdk`
- **Build Release + testes:**
  ```bash
  bash tools/test_xclipse_hal.sh
  bash tools/test_render_scale.sh
  bash tools/test_ps_precision.sh
  bash tools/test_engine_detect.sh
  JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew :app:testDebugUnitTest :app:assembleRelease
  /home/nayorauraxx/Android/Sdk/platform-tools/adb -s RXCXB05B1FZ install -r app/build/outputs/apk/release/app-release.apk
  ```
- **Driver RADV ativo:** `/sdcard/game/radv-xclipse-27.0.0-devel-1fb017b.zip` (Mesa RADV 27.0.0-devel / v1.9.5, `vulkan.radeon.so`).
- **Storage/Logs no aparelho:** `/storage/emulated/0/Android/data/com.xeniaxclipse.emu/files/compose/{xenia-canary.config.toml,xe.log}` e per-game em `.../compose/config/<TITLEID>.config.toml`.
- **Ferramentas prontas:**
  - `tools/padctl.py` — controlador ADB rápido (`launch`, `send`, `shot`, `sample`, `status`, `stop`, com leitura real de `/sys/kernel/gpu/gpu_tmu`). Exemplo: `python3 tools/padctl.py send ST w3.0 A w2.0 shot:bench/out.png`.
  - `tools/xclipse.lua` — console ADB completo (`status`, `gpu`, `watch`, `run`, `stop`, `cfg`, `clearprops`, `analyze`, `segments`, `resolve`, `ab`, `need`).

---

## 2. Estado Atual do Projeto (Commits Recentes no `master`)
- `7f737b847`: Phase B/C/D concluídas, APU post-callback breathing gap, BootCanary/Presets, benchmarks 720p limpos:
  - **Gears of War 1 (`4D5307D5`):** 30,0 FPS travados em 720p.
  - **Portal: Still Alive GOD (`58410960`):** 29,9 FPS em 720p, startup/render fixados (perfil Source Engine).
  - **NFS Most Wanted 2005 (`454107D9`):** 31,10 FPS em 720p.
- `712440938`: **GOW1 Black Shading Fix resolvido e embutido** — os 503 `.patch.toml` de `patches/xenia-canary/patches/` agora são embutidos no binário (`patcher/CMakeLists.txt` + `patch_db.cc`) e `"Black Shading Fix"` (`GUseTilingCode=FALSE, GTilingMode=4`) ativa automaticamente no `4D5307D5`. Sombras 100% limpas na cutscene de abertura e gameplay caiu de `90,3% @ 1300 MHz (70–74 °C)` para `85,2% @ 1152 MHz (62–66 °C)` a `30,0 FPS`.
- `de3a4ce65`: **Hierarquia de 4 camadas + detecção automática de Engine** implementada:
  - `Layer 4 (Preferências do Usuário)` > `Layer 3 (Title ID kQuirks)` > `Layer 2 (Engine Profile kEngineProfiles)` > `Layer 1 (Host Exact Defaults kHostExactDefaults)`.
  - Arquivos: `xenia/engine_detect.h`, `xenia/game_quirks.{h,cc}`, `xenia/emulator.cc`, `gpu/command_processor.{h,cc}`, `gpu/vulkan/vulkan_render_target_cache.cc`.
  - Engines suportadas: Source, UE3, XNA, Unity, MT Framework, CryEngine, RAGE.
- **Armadilhas conhecidas na Xclipse 530 (NUNCA ligar):**
  - `vulkan_in_pass_resolve`, `merge_tiling_bands`, `vulkan_resolve_compute_64x1`, `vulkan_resolve_wave32`, `radv_nggc=1`, `vulkan_msaa_render_to_single_sampled` (R2SS regrediu IMR/CPU no NFS MW).

---

## 3. Missão Atual — The Sims 3 (`454108E2`)
- **Caminho no aparelho:** `/sdcard/game/XBOX 360/The_Sims_TM_3/default.xex` (`default.xex` chama `Sims3.xex`, engine EA EAGL/Sims3).
- **Save pronto no aparelho:** `content/E030000058F25B47/454108E2/00000001/SXclipse` (permite carregar direto na gameplay pelo menu principal!).
- **Logs e capturas já coletados em `bench/sims3_diag/`:**
  - `xe_ingame3.log` (menu 2D + quintal + casa + vizinhança zoom-out)
  - `03_menu.png`, `05_ingame.png`, `06_ingame2.png`, `07_live.png`, `08_live.png`
  - `live_sweep/` (`00_baseline.png` .. `14_back_to_baseline.png`, `xe_live_sweep.log`, `xe_subdraws.log`)

### 3.1 Descobertas Reais de GPU (sem nenhum quirk para `454108E2` ainda)
1. **Menu 2D (`f:5000..20000`, `03_menu.png`):**
   - **60,0 FPS**, GPU 65–75% no **piso de 450 MHz** (47–51 °C).
   - Apenas **1 pass `1280×720` (14 draws) = `3,92 ms`** + **1 resolve `1280×720 8888 1x` = `1,58 ms`** → `5,50 ms @ 450 MHz` (`~1,9 ms @ 1300 MHz`). **Não é gargalo real.**
2. **Casa parada (`f:36800..37290`):**
   - `527 draws`, `34 passes`, `splits=1,4`, `textures barriers=1,0/fr`:
   - Passes `13,85 ms` (`640×720`: 3,5p `5,24 ms`; `1280×720`: 10,1p `3,56 ms`; `640×368`: 9,0p `1,73 ms`) + Resolves `8,76 ms` (0 N/D) + Texload `~0,68 ms` = **`~23,3 ms/fr`**.
3. **Quintal / frente da casa (`f:29000..31500`, `05_ingame.png`):**
   - **30,0 FPS**, **GPU 100% @ 1300 MHz**, **74–76 °C**, `837 draws`, `44 passes`, `splits=2–3`, CPU `replay=0,6 ms`:
   - Passes `17,87 ms` (`640×720 2x`: 12,6p `7,84 ms`; `1280×720`: 12,7p `5,56 ms`; `640×368`: 10,1p `1,95 ms`; xfers `1,35 ms`) + Resolves `9,13 ms` (24 resolves, **0,00 ms N/D**, UMA readbacks `24/fr`, `unread=22`, `kb=8 KB`) + Texload `~0,83 ms` = **`~27,8 ms/fr`**.
4. **Vizinhança / Zoom-out (`f:34000..37500`, `07_live.png` = `22,4 FPS • GPU 46% @ 1300 MHz`, `08_live.png` = `16,3 FPS • 66,7 ms • GPU 73% @ 1025 MHz`):**
   - `1849–2590 draws`, **`79–112 passes`** (`47 pass pairs dropped`), **`splits = 5,9–15,8/fr`** (`7–17 submissions/fr` com `gap = 2,5–3,9 ms`), **`VkPassEndBarriers: textures = 37,5–66,6/fr`** (`reopened on same framebuffer = 51,5–83,8/fr`!).
   - Passes `22,50 ms` (`640×720`: **66,9 passes** `11,14 ms`; `1280×720`: `4,74 ms`; `640×368`: `2,47 ms`; `1040×1024`: `1,58 ms`; xfers `1,58 ms`) + Resolves `11,23 ms` (`1280×720 8888 1x`: `4,17 ms`; `640×360 8888 1x`: `2,18 ms`; `1024×1024 D24S8`: `1,40 ms`; `640×720 D24S8 2x`: `1,21 ms`; `640×720 8888 2x`: `2,01 ms`) + Texload/Setup `~1,60 ms` = **`~35,3 ms/fr` GPU + `~15–25 ms` de gaps/splits**.
   - **Causa raiz das 67 reaberturas de pass:** `DXT4_5` (`kLoadShaderIndex128bpb`, BC3) não possui caminho `load_to_image` em `vulkan_texture_cache.cc` (`IsLoadToImageCandidate` retorna falso), então cada reload de textura (35–66/fr na vizinhança com 2,4–3,5k páginas invalidadas) faz `AcquireScratchGpuBuffer` → `SubmitBarriers(true)` (fecha o pass `640×720`) → dispatch → barreira → `vkCmdCopyBufferToImage`. Além disso `submit_on_primary_buffer_end=true` + `vulkan_mid_frame_submission_draws=1300` picotam o frame em 7–17 submissões.

### 3.2 Resultados já Provados no Sweep Ao Vivo (`bench/sims3_diag/live_sweep/xe_live_sweep.log`)
- **`vulkan_direct_host_resolve_texture_only = true`** (depth): `1024×1024 kD24S8` caiu **`1,22 → 0,83 ms/fr`** (`-32%`), visual 100% idêntico, seguro com `readback_resolve="uma"`.
- **`vulkan_direct_host_resolve_color_texture_only = true`** (color): `1280×720 8888` caiu **`3,98 → 2,82 ms/fr`** e `640×360 8888` caiu **`2,10 → 1,46 ms/fr`** (`resolve_ms` total caiu **`10,1–10,9 ms → 7,5–8,0 ms`**, **`-2,5 a -3,0 ms/fr`**!). Atenção: validar retratos/thumbnails recém-gerados no CAS/save porque `resolve_color_texture_only` pula cópia para RAM guest em texturas promovidas!
- **`vulkan_shading_rate = 1`** (2×1 VRS): visual idêntico no sweep ao vivo (`13_texonly_vrs_readback_none.png`).
- **Atenção:** `vulkan_mid_frame_submission_draws = 0` sozinho com `submit_on_primary_buffer_end = true` piorou (`splits` subiu), então testar **`submit_on_primary_buffer_end = false`** no config de startup!

### 3.3 Bug Visual Reportado pelo Usuário ("render ta quebrada")
- O usuário reportou render quebrada durante a gameplay (em `05_ingame.png` nota-se paredes/sombras azuis escuras estranhas na casa de fundo; verificar também interior das casas, CAS, móveis/paredes ao rotacionar câmera).
- Lembre-se: `454108E2` recebe **9 `kHostExactDefaults`** automaticamente no RADV (`vulkan_spirv_structured_forward_cf`, `vulkan_skip_aniso_without_mipmaps`, `texture_partial_reload`, `transfer_cleared_sources_as_clears`, `vulkan_skip_unused_stencil_resolve`, `vulkan_resolve_clear_in_guest_pass`, `vulkan_texture_load_to_image`, `vulkan_direct_host_resolve_format_alias`, `vulkan_direct_host_resolve_depth_owned_rects`).
- **Suspeitos prioritários para isolar em A/B via `454108E2.config.toml`:**
  1. `texture_partial_reload = false` (DXT5 normal maps / padrões Create-a-Style corrompidos em reloads parciais).
  2. `readback_resolve = "fast"` vs `"uma"` (retratos/atlas/read-watch).
  3. `transfer_cleared_sources_as_clears = false` e `vulkan_direct_host_resolve_format_alias = false` e `vulkan_resolve_clear_in_guest_pass = false`.
  4. `vulkan_async_skip_draws = false` (se um draw único de composição de parede/Create-a-Style foi dropado enquanto compilava pipeline!).
  5. `occlusion_query = "strict"` vs `"fast"`.

---

## 4. Próximos Passos Exatos (Em Ordem)
1. **Testar o perfil candidato de `454108E2` via `/storage/emulated/0/Android/data/com.xeniaxclipse.emu/files/compose/config/454108E2.config.toml`** (ainda não rodado com o jogo frio — o celular está em **~43 °C** pronto agora!):
   ```toml
   [GPU]
   submit_on_primary_buffer_end = false
   alu_round_toward_zero = false
   spirv_vs_relaxed_math = 1
   spirv_ps_relaxed_math = 9
   spirv_ps_relaxed_precision = 2
   spirv_texture_implicit_lod = true
   vulkan_shading_rate = 1

   [Vulkan]
   vulkan_msaa_single_sample_storage = true
   vulkan_direct_host_resolve_texture_only = true
   vulkan_direct_host_resolve_color_texture_only = true
   ```
   - Validar visualmente (dia/noite, paredes das casas, interior, retratos de Sim, árvores/folhagem) e medir `passes`, `resolves`, `splits`, `FPS`, `GPU%`, `clock`, `temp` no quintal e na vizinhança zoom-out!
   - Se `vulkan_direct_host_resolve_color_texture_only` quebrar retratos novos ou se `spirv_ps_relaxed_math=9` / `msaa_single_sample_storage` causar artefato, fazer A/B 1-a-1 para isolar e manter só os 100% limpos.
2. **Isolar e corrigir a renderização quebrada** (pedir ao usuário confirmar exatamente o que viu quebrado se não ficar óbvio nos screenshots de dia/interior/CAS, e testar os 5 suspeitos da seção 3.3).
3. **Atacar o gargalo estrutural #1 da vizinhança em C++ (`vulkan_texture_cache.cc`):**
   - Implementar caminho **`load_to_image` para `kLoadShaderIndex128bpb` (BC2/BC3/BC5 — `DXT4_5`)** usando `VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT` + view `VK_FORMAT_R32G32B32A32_UINT` (`width/4 × height/4`) e/ou **batching de texture loads** para parar de fechar/reabrir o pass `640×720` 67× por frame!
   - Isso beneficia **TODOS os jogos** (não só Sims 3) que carregam texturas BC3/BC5!
4. **Promover os quirks validados do `0x454108E2`** para `kQuirks[]` em `emulator-core/src/main/cpp/xenia/src/xenia/game_quirks.cc` (Layer 3, `IsMesaRadvDriver`), compilar Release APK, instalar, remover `454108E2.config.toml` temporário, rodar benchmark limpo (sem `breakdown`), atualizar `docs/GPU_OPTIMIZATION_LOG.md` e commitar.
