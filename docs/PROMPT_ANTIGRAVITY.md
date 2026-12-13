# Prompt para Antigravity — fechar The Sims 3 (`454108E2`) no XeniaXclipse

Você está no repositório **`/home/nayorauraxx/Desktop/XeniaXclipse`** (branch `master`, package `com.xeniaxclipse.emu`). Assuma a continuidade do trabalho de GPU do **The Sims 3** (Xbox 360, title ID `454108E2`, engine EAGL/Sims3) no **Galaxy A55** (`RXCXB05B1FZ`, Exynos 1480, GPU AMD Xclipse 530 / RADV). O objetivo final é: **render 100% correto e 30 FPS estáveis na casa, no quintal e na vizinhança zoom-out**, sem regressões nos outros jogos.

Leia antes de agir (não pule):
- `docs/HANDOFF_DEEPSEEK.md` — regras, ambiente, armadilhas da Xclipse 530.
- `docs/GPU_OPTIMIZATION_LOG.md` — seção **2026-12-13 — The Sims 3** (o que já foi feito e medido).
- `docs/CODEBASE_MAP.md` — arquitetura e arquivos relevantes.
- `bench/sims3_diag/` — screenshots/logs antigos; `bench/sims3_diag/live_sweep/xe_live_sweep.log` tem o baseline live real.
- `bench/sims3_diag/save_backup/E030000058F25B47` — backup do save atual. **Não sobrescreva o save `SXclipse`.**

## Regras invioláveis

- Responda em **português do Brasil**, direto e transparente.
- **Nunca invente números.** Use apenas medições reais de `xe.log`, `/sys/kernel/gpu/*`, telemetria `XeniaXclipsePerf` e screenshots.
- Sempre que analisar GPU, imprima **tabela de custo em ms/frame + nota de dificuldade (0–10)** de cada pass/resolve/misc.
- Autonomia total para compilar, instalar via ADB, testar configs/C++ e rodar benchmarks, **mas**:
  - Não mate o jogo se o usuário estiver jogando no aparelho sem avisar.
  - Dê intervalos de resfriamento: **GPU ≤ 52 °C** (`/sys/kernel/gpu/gpu_tmu`) entre benchmarks pesados.
  - Ao terminar, limpe `debug.xendroid.*`, remova `config/<TITLEID>.config.toml` temporário e desligue `log_gpu_frame_time_breakdown` / `log_gpu_frame_time_breakdown_passes`.
- Código profissional, limpo, modular, sem repetição.
- Documente mudanças e medições em `docs/GPU_OPTIMIZATION_LOG.md` e `docs/CODEBASE_MAP.md`.
- Se travar em alguma decisão de gameplay/save que exija o usuário, **pergunte** com o contexto exato em vez de inventar.

## Estado atual (já feito no commit `feeb4792e` — não refaça)

- **BC2/BC3/BC5 `load_to_image` implementado em C++**:
  - `emulator-core/src/main/cpp/xenia/src/xenia/gpu/shaders/texture_load_128bpb_image.cs.slang`
  - `vulkan_texture_cache.cc`: alias `VK_FORMAT_R32G32B32A32_UINT` + `VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT` (1 texel por bloco 4×4), base e mips, fallback seguro para buffer.
  - Resultado objetivo: **`texcopy k_DXT4_5` não aparece mais** no `xe.log`; o `texload` vai direto para a imagem.
- **3 quirks validados promovidos** para `454108E2` em `kQuirks[]` (`IsMesaRadvDriver`):
  - `vulkan_direct_host_resolve_texture_only=true`
  - `vulkan_direct_host_resolve_color_texture_only=true`
  - `vulkan_shading_rate=1`
- **Medições reais do build novo**: title 60,0 FPS; menu 30,0 FPS (cap); mapa 60,0 FPS @450 MHz; CAS 30,0 FPS (cap). Custo do mapa: 1 pass 1280×720 2,87 ms + 1 resolve 1,57 ms + texload 0,45 ms = 6,0 ms/fr.
- **Corrupção de pernas em DXT no CAS** (blocos vermelho/preto) não reapareceu com o caminho BC3 novo.
- **Linha verde vertical** observada nos screenshots antigos é o **fio do cursor plumbob** (ponteiro do jogo), não geometria do Sim/parede.
- **Thumbnails pretas** de casas/save são comportamento do build base (também ocorrem sem os quirks), não regressão desta mudança.
- **Blocker atual**: o save `SXclipse` carrega em **Edit Town** com a família no household bin, **não em live mode**. Com `$18.000` de fundos, a casa mais barata disponível custa `$30.880` (11 Lighthouse unfurnished); as outras: Modern Zen `$49.507`, Gothic `$129.609`, 10 Haskins `$93.701`, 1 Cliffside `$87.181`. Os lotes vazios (contorno tracejado) não abriram card de compra com A na UI testada. O save **não foi sobrescrito**; há backup no caminho acima.

## O que falta — em ordem

### 1. Conseguir um save que abra direto em live mode

Prioridade: peça ao usuário um save live pronto. Se ele autorizar, use uma **cópia** do save atual e coloque a família num lote (não altere o original).

Caminho alternativo (novo jogo, sem mexer no save original):
1. Menu principal → **Play** → **New Game** → nome `Bench` → **Confirm X**.
2. No mapa: **A** em `Create Sims`.
3. No CAS: **B** fecha o tutorial. A família pode vir com 1 Sim; para aceitar, a UI exige 2 Sims:
   - Crie o segundo Sim no slot vazio (`A` → `Create a Sim`).
   - Preencha **Required Information**: selecione o trait com **A** e **feche com B** (o hint “Confirm A” pode não responder); **DOWN** até Lifetime Wish, **A** para escolher; **A** em **Finished**.
   - Volte e selecione **Accept Household** (do retrato, **DN** até o slot vazio, **DN** até o botão, **A**). Se aparecer “begin with only one Sim?”, escolha **No** para adicionar o segundo Sim; repita o Accept.
   - No prompt “create a copy for My Studio?”, escolha **No thanks**.
4. No **Move-in**: o cursor é o **anel azul**; o stick esquerdo move:
   - `LX=1000` direita, `LX=-1000` esquerda.
   - `LY=1000` **para cima**, `LY=-1000` **para baixo** (Y invertido nesse modo).
   - Mire num **lote vazio tracejado / placa branca** e aperte **A**. Se abrir só casa com preço > fundos, tente outro lote vazio. Se nenhum lote vazio for selecionável, pare e peça orientação ao usuário (não invente).
5. Se conseguir o live mode, **salve em um slot novo** (`BenchLive` ou similar) e use esse save para os benchmarks. Apague o save temporário no fim.

### 2. Benchmark limpo — casa, quintal e vizinhança

- Remova `config/454108E2.config.toml` (deixe o global limpo).
- Use 720p nativo, `readback_resolve="uma"`, `occlusion_query="fast"`, `vulkan_shading_rate` conforme o quirk (1), `render_scale_075x=false`.
- Para **FPS/temperatura**: breakdown **desligado**; para **custo**: breakdown **ligado**.
- Rode `tools/padctl.py sample 30 --out bench/sims3_diag/final_live_<cena>` em cada cena, com settle antes.
- Cenas obrigatórias:
  1. Casa parada (mesma câmera do baseline `f:36800..37290`).
  2. Quintal/frente da casa (`f:29000..31500`).
  3. Vizinhança zoom-out (`f:34000..37500`), com a câmera afastada.
- Meça e reporte: **FPS, GPU%, clock, temp, draws, passes, resolves, texload, splits, submissions, pass-end barriers, reopen on same framebuffer, gaps**.
- Compare com o baseline real:
  - Casa: passes 13,85 + resolves 8,76 + texload 0,68 = **23,3 ms/fr**.
  - Quintal: 17,87 + 9,13 + 0,83 = **27,8 ms/fr**.
  - Vizinhança: 22,50 + 11,23 + 1,60 = **35,3 ms/fr + 15–25 ms gaps**; `VkPassEndBarriers: textures=37,5–66,6/fr`; `reopened on same framebuffer=51,5–83,8/fr`.
- Critério do BC3: `VkPassEndBarriers: textures` deve cair para **perto de 0** na vizinhança (o `texcopy k_DXT4_5` já não existe) e os reopens devem cair junto.
- Resfrie a **≤52 °C** entre as cenas; registre a temperatura real.

### 3. Isolar o que ainda estiver “quebrado” visualmente

Com o save live, capture: dia/noite, interior, CAS, retratos/thumbnails, vizinhança. Verifique:
- Paredes/sombras azuis escuras na casa de fundo.
- Pernas/roupas com blocos DXT no CAS.
- Thumbnails de save/casas (pretas).
- Qualquer listra/geometria esticada.

Se houver artefato, faça **A/B 1-a-1** via `config/454108E2.config.toml`, reiniciando a cada mudança:
1. `texture_partial_reload=false`
2. `readback_resolve="fast"` vs `"uma"`
3. `transfer_cleared_sources_as_clears=false`
4. `vulkan_direct_host_resolve_format_alias=false`
5. `vulkan_resolve_clear_in_guest_pass=false`
6. `vulkan_async_skip_draws=false`
7. `occlusion_query="strict"`

Mantenha só o que for 100% limpo; remova o config temporário no fim. Se uma das três quirks promovidas (`direct_host_resolve_texture_only`, `color_texture_only`, VRS) quebrar retratos/thumbnails, **rebaixe** a quirk e documente.

### 4. Se 30 FPS não forem atingidos

- Confira no log se ainda há pass reopens por **DXT1 (64bpb)** ou por outros formatos. Se sim, avalie implementar o caminho block-texel para BC1 (64bpb) espelhando o 128bpb, ou batching de texturas.
- Teste `submit_on_primary_buffer_end=false` em A/B **isolado** (o handoff antigo dizia para testar; não foi medido no Sims 3).
- Só promova novas quirks após medição real e validação visual. **Nunca** ligue `vulkan_in_pass_resolve`, `merge_tiling_bands`, `vulkan_resolve_compute_64x1`, `vulkan_resolve_wave32` ou `radv_nggc=1` na Xclipse 530.

### 5. Fechamento

- Atualize `docs/GPU_OPTIMIZATION_LOG.md` e `docs/CODEBASE_MAP.md` com:
  - Tabela de custo por cena (ms/fr + dificuldade 0–10).
  - FPS/GPU/clock/temp reais.
  - Evidência de `texcopy k_DXT4_5` ausente e queda de `VkPassEndBarriers`.
  - Quirks promovidas/rebaixadas e o que ficou pendente.
- Rode os testes:
  - `bash tools/test_xclipse_hal.sh`
  - `bash tools/test_render_scale.sh`
  - `bash tools/test_ps_precision.sh`
  - `bash tools/test_engine_detect.sh`
- Build/install:
  - `JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew :app:testDebugUnitTest :app:assembleRelease`
  - `/home/nayorauraxx/Android/Sdk/platform-tools/adb -s RXCXB05B1FZ install -r app/build/outputs/apk/release/app-release.apk`
- Benchmark final **sem breakdown**, com config global limpa e sem config por jogo.
- Limpeza final: jogo parado, `debug.xendroid.*` limpos, breakdown off, config temporário removido, saves temporários apagados.
- Commit em `master` com mensagem clara (`gpu: ...`) e sem incluir `bench/`/APK.

## Comandos e caminhos úteis

- ADB: `/home/nayorauraxx/Android/Sdk/platform-tools/adb -s RXCXB05B1FZ`
- JDK: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk`
- Jogo: `/sdcard/game/XBOX 360/The_Sims_TM_3/default.xex`
- Driver: `/sdcard/game/radv-xclipse-27.0.0-devel-1fb017b.zip`
- Storage/logs: `/storage/emulated/0/Android/data/com.xeniaxclipse.emu/files/compose/{xenia-canary.config.toml,xe.log}`
- Config por jogo: `.../compose/config/454108E2.config.toml`
- Save: `.../compose/content/E030000058F25B47/454108E2/00000001/SXclipse`
- Ferramentas:
  - `python3 tools/padctl.py launch "/sdcard/game/XBOX 360/The_Sims_TM_3/default.xex" --breakdown`
  - `python3 tools/padctl.py sample 30 --out bench/sims3_diag/final_live_house`
  - `python3 tools/padctl.py send ...` / `shot:...`
  - `lua tools/xclipse.lua analyze <xe.log> --from-frame <a> --to-frame <b>`
- Screenshots/benchmarks: `bench/sims3_diag/`

## Critérios de aceite

1. Save live aberto (casa) sem sobrescrever o `SXclipse`.
2. **30 FPS estáveis** (média ≥29,5; sem stutter >50 ms fora do cap do jogo) na casa, quintal e vizinhança.
3. `texcopy k_DXT4_5` ausente e `VkPassEndBarriers: textures` da vizinhança perto de 0.
4. Screenshots limpos de dia/noite/interior/CAS/thumbnails; nenhuma regressão visual conhecida.
5. Testes host + unit tests passando; APK Release instalado.
6. Docs atualizados com números reais e tabela de dificuldade; commit no `master`; ambiente limpo (props, configs, breakdown, jogo parado).

Se o usuário não tiver um save live e não autorizar alterar fundos/colocar a família, **pare após o passo 1** e entregue o diagnóstico + o que falta, sem inventar benchmark live.
