# HANDOFF V2 — XeniaXclipse (cole inteiro no OpenCode / DeepSeek V4.1 Flash)

Você assume o **XeniaXclipse**: fork do Xenia (Xbox 360) para Android, focado em Samsung Exynos com GPU AMD Xclipse (RADV). Repo: `/home/nayorauraxx/Desktop/XeniaXclipse`, branch `master`, package `com.xeniaxclipse.emu`. HEAD: `4689372ca` (Mordida 7). Árvore limpa (exceto este doc).

## 0. Regras do usuário (invioláveis)
- Responder em **português do Brasil**, direto, transparente. Nunca inventar números: só medições reais (xe.log, simpleperf, `/sys/kernel/gpu/*`, SurfaceFlinger, screenshots).
- Autonomia para compilar, instalar via ADB, testar. Não matar o jogo se o usuário estiver jogando; avisar antes de testar no aparelho.
- Esfriar a GPU para **≤ 50 °C** (`/sys/kernel/gpu/gpu_tmu`) entre benchmarks pesados.
- Código profissional, modular, **sem repetição**, testes ASan/UBSan para helpers puros.
- Documentar mudanças e medições em `docs/` (GPU_OPTIMIZATION_LOG, CPU_OPTIMIZATION_ROADMAP, XENIA_INEFFICIENCY_AUDIT, CODEBASE_MAP).
- Sempre que analisar GPU: tabela de ms/frame + dificuldade 0–10 por pass/resolve/misc.
- **NUNCA** dar `git push` nem publicar release v0.1 no GitHub (o usuário pediu: "não lance nada ainda").
- Nunca modificar saves/configs de `xendroid.compose.fork` nem `dev.dfd.xenolith` (concorrentes instalados só para comparação). Nunca desinstalar nenhum emulador.
- Limpar ao fim: `lua tools/xclipse.lua clearprops`, `log_gpu_frame_time_breakdown=false`, remover configs por jogo temporárias (MAS manter o `4D5307D5.config.toml` do GOW1 que o usuário pediu, ver §3).
- Commits sem `bench/` nem APK.

## 1. Ambiente
- Aparelho: Galaxy A55 `RXCXB05B1FZ`, Exynos 1480 (4×A78 @2.75 + 4×A55 @2.05, ARMv8.2 LSE/DotProd), GPU Xclipse 530 (RADV TITAN, Mesa 27.0.0-devel-lto git-1fb017bd6f, poucas CUs), Android 17.
- `ADB=/home/nayorauraxx/Android/Sdk/platform-tools/adb -s RXCXB05B1FZ` · `JAVA_HOME=/usr/lib/jvm/java-21-openjdk`
- Driver: `/sdcard/game/radv-xclipse-27.0.0-devel-1fb017b.zip`
- Jogos em `/sdcard/game/XBOX 360/`: GOW1 `GoysOfWar1/default.xex` (`4D5307D5`), NFS MW 2005 `Need for Speed - Most Wanted (Germany).iso` (`454107D9`), Portal Still Alive `Portal - Still Alive PTBR - TokyoGames/...` (`58410960`, GOD), The Sims 3 `The_Sims_TM_3/default.xex` (`454108E2`).
- Config/log: `/storage/emulated/0/Android/data/com.xeniaxclipse.emu/files/compose/{xenia-canary.config.toml,xe.log,config/<TITLEID>.config.toml}`.
- Build/instalar: `JAVA_HOME=... ./gradlew :app:testDebugUnitTest :app:assembleRelease` + `adb install -r app/build/outputs/apk/release/app-release.apk`. Build C++ leva ~2,5 min.
- Testes host (todos **ALL PASSED**): `for t in tools/test_*.sh; do bash $t; done` (hal, render_scale, ps_precision, engine_detect, shm_coalesce, a64_volatile_clobber, a64_branch_barrier, a64_codegen_peephole, bit_range_ext).
- Ferramentas: `tools/xclipse.lua` (status/gpu/run/stop/padscript/analyze/segments/clearprops/cfg), `tools/padctl.py`, `tools/pad/gow1_continue.pad` (GOW1 até Ato 1; usa `wait draws>=500` → `mark INGAME_READY`).
- `simpleperf` funciona porque o Manifest tem `<profileable shell=true>`; perfis com `debug.xendroid.a64_perf_map 1` + `simpleperf stat/record --app com.xeniaxclipse.emu -p <pid:emu>`.

## 2. Arquitetura de config (4 camadas, em `game_quirks.cc`/`engine_detect.h`)
1. Global/hardware `kHostExactDefaults[]` (RADV): 10 cvars exatas, incluindo agora `vulkan_memoize_system_constants=true`.
2. Perfil de engine (`kEngineProfiles[]`, detecção automática por .xex: Source, UE3, XNA, Unity, MT Framework, CryEngine, RAGE).
3. Exceções por Title ID `kQuirks[]` (GOW1, NFS MW, Portal, Sims 3).
4. Preferências do usuário `config/<TITLEID>.config.toml` (sobrescreve tudo).
Contrato testado: `DEFINE_bool(vulkan_pm4_noop_reg_filter_4wide, false)` deve continuar `false` no código (teste `gpu_pm4_ib_cache_test.cc:1023`); `CopySwapAndTrackFloatConstants` deve marcar `any_changed=true` (`gpu_draw_cuts_test.cc:140`).

## 3. Estado atual / pedidos recentes do usuário
- O APK **7b** está instalado (reinstalado 09:22 de 14/12). Contém Mordida 7 **sem** 3 cvars rejeitadas.
- O usuário reclamou que o GOW1 "não pega mais 30 cravado". Medições: Mordida 6 / 7 / 7b dão 29,49 / 29,32 / 29,49 FPS médios na cela do Ato 1 (frame ~33,8 ms; nunca deu 30,00 exato nesse método). Hipóteses não confirmadas: calor (GPU chegou a 70–73 °C durante o H2H), variação de cena, ou `vulkan_memoize_system_constants` global.
- **Pendente (pedido do usuário):** foi aplicado `config/4D5307D5.config.toml` no aparelho com o preset **"Xclipse Max FPS" em 720p só no GOW1** (readback_resolve=none, occlusion_query=fake, VRS 2x1 + auto-VRS térmico, msaa_4x_as_2x, alpha_to_coverage_as_alpha_test, spirv_ps_relaxed_math=9, render_target_7e3_as_r11g11b10, vulkan_msaa_single_sample_storage, fp16 pós, async_skip_draws). **Ainda NÃO foi medido nem validado visualmente.** Riscos: `spirv_ps_relaxed_math=9` deu azul no Sims 3; `7e3_as_r11g11b10` era suspeito das sombras pretas do GOW1 (já resolvidas pelo patch "Black Shading Fix", habilitado por padrão para `4D5307D5`). Se houver artefato, remover essas duas e manter o resto.
- **A/B a fazer:** esfriar ≤50 °C; mesma cena (Ato 1 cela, `tools/pad/gow1_continue.pad`); comparar (a) sem config por jogo, (b) com o Max FPS acima, (c) `vulkan_memoize_system_constants=false` vs `true`. Medir FPS (SurfaceFlinger/HUD), GPU%/clock/temp, simpleperf e olhar screenshots (cutscene da cela: sombras de Dom/Marcus).

## 4. O que já foi feito (commits em master)
GPU: R2SS (VK_EXT_multisampled_render_to_single_sampled) e texture-only depth/color resolves, format_alias bit-exato, depth_owned_rects, FP16 PS (`spirv_ps_relaxed_precision=2`), BC1/BC2/BC3/BC4/BC5 `load_to_image`, coalescing SHM que para em texture watches, Black Shading Fix embutido, 503 patches embutidos, render scale 0.75x (fase 3 completa, opcional).
CPU/JIT (A64) Mordidas 1–7, todas globais:
1. Rastreio preciso de clobber de GPRs voláteis (−83% a −97% spills).
2. LSE atomics no HLE sync; `a64_perf_map=false`; profileable.
3. Remove `CONTEXT_BARRIER` antes de branches PPC (0 → 3.500+ loops promovidos) + fix `DelayCountdownCollapse`.
4. `SpinPark` entry-hook + quirks XXH3 (GOW1: −34,6% ciclos; NFS MW: −70,5%).
5. Peepholes de codegen (`mov wN,wN` 316 → 0) + fix `preferred_reg.set`.
6. VMX128 FP 1-insn fast paths, FPCR compare-antes-de-msr, mutex TTAS+TPIDR, clock `cntvct_el0`, 40 MiB XMA leak, `PreemptCheck` sem spill de 28 Q-regs.
7. Lock global fora do loop de VBs do `IssueDraw`, memoize de system constants, skip O(1) de blocos de 64 páginas em `EnableAccessCallbacksInner` (`base/bit_range.h`), tracker SHM de 1 MiB condicional, `TextureCache` load relaxado. **Rejeitadas por A/B real:** `vulkan_shader_load_watch_cache` (+153M ciclos no GOW1), `vulkan_skip_redundant_float_constant_writes`, `vulkan_pm4_noop_reg_filter_4wide` (+24–25M).
Acumulado GOW1 Ato 1 (pré-SpinPark → Mordida 7): cycles 9,99B → 6,07B (−39%), insns 16,95B → 7,86B (−54%), Guest CPU 3 75,5% → 32,7%.

## 5. Benchmark head-to-head (EM ANDAMENTO — objetivo: relatório para o release 0.1, sem publicar)
Meta: `docs/RELEASE_0_1_BENCHMARK_REPORT.md` em pt-BR com (a) Xendroid+ v0.5.1 vs Xenolith v0.1-beta vs XeniaXclipse v0.1, (b) evolução antes/depois do XeniaXclipse.
- Lançamento dos concorrentes via ADB (funciona): `am start -n <pkg>/xendroid.compose.EmulatorHostActivity -a android.intent.action.VIEW -d 'file:///sdcard/game/XBOX%20360/GoysOfWar1/default.xex'` com `<pkg>` = `xendroid.compose.fork` ou `dev.dfd.xenolith`. Navegação por `input keyevent KEYCODE_BUTTON_START/A/DPAD_DOWN` funciona neles (main menu via 3× START).
- Ambos concorrentes usam o mesmo driver RADV (git-02e4e41743) e `readback_resolve='uma'`, 720p; Xendroid+ não tem save do GOW1 (o script cria um temporário em `.../content/E0300000FD29AB97/4D5307D5`, apagar depois); Xenolith já tem save do GOW1 e do Sims 3.
- Scripts: `scratch/sample_universal.py` (SurfaceFlinger `--latency` com nome limpo da layer `SurfaceView[...](BLAST)#N` sem prefixo `RequestedLayerState{` — hash hex inicial **deve** ser mantido; descobre o PID certo pelas threads `GPU Commands`/`Guest CPU`), `scratch/run_h2h_gow1.sh`, `scratch/run_h2h_nfsmw_portal.sh` (ainda NÃO rodado). Estão em `/home/nayorauraxx/.gemini/antigravity/brain/1e4a3aca-1caf-4680-bf4f-6e1974b12720/scratch/` — copiar para `tools/` se quiser versionar.
- **Resultados parciais reais (GOW1, SurfaceFlinger, 20 s):**
  - Xendroid+ (menu 3D / cutscene Ato 1 / cela): 25,51 / 25,79 / 25,98 FPS; 1% low 13,3–13,9; GPU 100% @1300; 63–67 °C; PSS ~1,5 GB. Guest CPU 3 = 111,7% (1 core saturado).
  - Xenolith (menu 3D / cutscene / cela): 23,37 / 23,65 / 29,58 FPS (a última com GPU 30% @450 MHz e já mais fria, 51 °C — **comparação injusta**: veio de cena/temperatura diferentes; repetir). Dois cores guest saturados (~111%).
  - XeniaXclipse: **medição INVÁLIDA** (0 frames): o teclado `keyevent` abriu o "Menu Rápido Xclipse" (overlay) e o app ficou no título; `sample_universal` leu layer errada/0 frames. Precisa usar o pad do próprio app (`lua tools/xclipse.lua padscript tools/pad/gow1_continue.pad` + `run`, como no `bench_bite7.sh`) em vez de `input keyevent`, e medir com o mesmo `sample_universal.py`.
  - Atenção: os 3 emuladores precisam estar **na mesma cena** e **mesma temperatura** (≤50 °C ao iniciar; esperar). A rodada do XeniaXclipse começou só após esperar GPU esfriar de 72 °C, mas os concorrentes não ficaram com a mesma folga térmica.
- NFS MW (cena: garagem 3D Hauptmenü + Quick Race "Schnelles Spiel") e Portal GOD (menu 3D / câmara 00) ainda não foram comparados. Portal: histórico de boot instável nos concorrentes; XeniaXclipse tem quirk 100% estável (5/5) a 29,9 FPS.
- Medições históricas do XeniaXclipse para a seção "evolução": GOW1 menu 3D 25–28 FPS (inicial) → 30 FPS cap; Ato 1 cela ~22 → ~29,5; NFS MW pista 25–30 → 31,1; Portal Câmara 00 29,9; Sims 3 vizinhança zoom-out ~17–19 FPS (CPU-bound, Guest CPU 0 96% — **reconfirmar com as Mordidas 1–7**, save `XclipseBenchLive`).

## 6. Próximos passos (ordem)
1. Com o celular conectado e frio: validar o config Max FPS do GOW1 (§3) + A/B do memoize; decidir o que fica; commit.
2. Refazer o H2H do GOW1 com metodologia justa (mesma cena: Act 1 cela parada; ≤50 °C; XeniaXclipse via pad scripts). Depois NFS MW e Portal (`run_h2h_nfsmw_portal.sh`, ajustar timings após olhar screenshots de cada etapa).
3. Reavaliar Sims 3 vizinhança (ganho de CPU das Mordidas).
4. Escrever `docs/RELEASE_0_1_BENCHMARK_REPORT.md` (metodologia, tabela H2H, evolução antes/depois, destaques técnicos para o release note). Sem inventar números.
5. Backlog (`docs/XENIA_INEFFICIENCY_AUDIT.md`): G6 fast-path do `RenderTargetCache::Update`, K2 consolidar `thread_local`/TLSDESC, K3b locks do `GuestScheduler`, C2 UDOT/SDOT, H1/H2 passes HIR, C3b hoist de FPCR em loops, A2 memsets do XMA.
6. Fechamento: testes host + `:app:testDebugUnitTest :app:assembleRelease`, APK instalado, jogo parado, props limpas, breakdown off, `git status` limpo, **sem push**.

## 7. Armadilhas (NUNCA ligar na Xclipse 530)
`vulkan_in_pass_resolve`, `merge_tiling_bands`, `vulkan_resolve_compute_64x1`, `vulkan_resolve_wave32`, `vulkan_fragment_wave32`, `radv_nggc=1`, `vulkan_direct_host_resolve_format_alias` em color fora do caminho bit-exato, `owned_rects` em color, `vulkan_shader_load_watch_cache`, `vulkan_pm4_noop_reg_filter_4wide`, `vulkan_skip_redundant_float_constant_writes`, `submit_on_primary_buffer_end=false` (Sims 3), `spirv_ps_relaxed_math=9` no Sims 3 (azul). Não remover `XE_NOINLINE` em funções com TLS/TPIDR que cruzam `jump_fcontext` (#187). R2SS é emulado por software em RDNA2 IMR (preferir `vulkan_msaa_single_sample_storage`).
- Usar `input keyevent` no XeniaXclipse abre o overlay/Menu Rápido; usar os pad scripts internos.
- `adb shell` perde o device quando o usuário desconecta o cabo; reconectar antes de qualquer teste.
