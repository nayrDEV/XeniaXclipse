# HANDOFF — XeniaXclipse / Xclipse 530 (pronto para colar em outra IA)

Você está assumindo o **XeniaXclipse**, um fork do Xenia (emulador de Xbox 360)
para Android, focado em Samsung Exynos com GPU **AMD Xclipse 530** (RADV
`radv-xclipse`, RDNA2, poucos CUs, sem os 10 MB de EDRAM do 360). O objetivo
atual é **GPU**: reduzir ms/frame, estabilizar 30 FPS no GOW1 e entender/atacar
resolves, passes e banda. CPU/JIT ficam para depois.

## 0. Regras do usuário

- Responder em **português do Brasil**, direto e transparente.
- **Nunca inventar números**: usar medições reais de `xe.log`, telemetria e
  screenshots.
- Autonomia: pode compilar, instalar via ADB, rodar benchmarks e mexer no código
  sem pedir confirmação a cada passo, mas **não matar o jogo enquanto o usuário
  estiver jogando** e **não testar no aparelho sem avisar** quando precisar que
  ele jogue.
- Quando precisar do usuário para validar visualmente, **tocar o sininho**
  (`tools/xclipse.lua need "..."`) e pedir para ele abrir o jogo e ficar numa
  cena estável.
- Sempre limpar props `debug.xendroid.*` / `debug.radv_*` e restaurar o
  `xenia-canary.config.toml` após benchmarks.
- Documentar mudanças e medições em Markdown.
- O usuário não quer updates que interrompam o trabalho; só interromper quando
  precisar dele para jogar/testar.

## 1. Ambiente

- Repo: `/home/nayorauraxx/Desktop/XeniaXclipse` (package
  `com.xeniaxclipse.emu`). **Atenção:** o repositório git não tem commits ainda;
  todos os arquivos estão untracked. Faça commit antes de mudanças grandes.
- Aparelho: Galaxy A55 5G (`RXCXB05B1FZ`), Exynos 1480 (`s5e8845`), Android 17
  (API 37), GPU **Xclipse 530** (`RADV TITAN`; docs dizem 2 CU, o usuário diz
  1 CU ativo — trate como “poucos CUs”).
- ADB: `/home/nayorauraxx/Android/Sdk/platform-tools/adb -s RXCXB05B1FZ`.
- JDK: `JAVA_HOME=/usr/lib/jvm/java-21-openjdk`.
- Driver ativo de teste: `/sdcard/game/radv-xclipse-27.0.0-devel-1fb017b.zip`
  (RADV v1.9.5, extraído em
  `/data/user/0/com.xeniaxclipse.emu/compose/driver/fb3e499f9f15/vulkan.radeon.so`).
- GOW1: `/sdcard/game/XBOX 360/GoysOfWar1/default.xex`, Title ID `4D5307D5`.
- NFS Most Wanted 2005 (Germany ISO):
  `/sdcard/game/XBOX 360/Need for Speed - Most Wanted (Germany).iso`,
  Title ID `454107D9`.
- Config/log: `/storage/emulated/0/Android/data/com.xeniaxclipse.emu/files/compose/{xenia-canary.config.toml,xe.log}`.
  Config por jogo: `.../compose/config/<TITLEID>.config.toml`.
- Saída de benchmarks: `bench/<timestamp>_<nome>/`.

## 2. Ferramentas criadas (host)

- `tools/xclipse.lua` — console ADB em Lua:
  `status`, `gpu`, `watch`, `tui`, `run`, `stop`, `nav`, `auto`, `pad`,
  `padscript`, `prop`, `need`, `clearprops`, `shot`, `cfg`, `logs`, `ab`,
  `bench`, `analyze`, `segments`, `resolve`, `recover`.
  - `auto --goal cell|corridor` para GOW1 (menu por `.pad` + caminhada live).
  - `ab --prop <debug prop>` faz A/B off→on→off, screenshots e CSV.
  - `segments LOG [--window N]` gera tabela de ms por janela de frames.
  - `analyze LOG [--from-frame N --to-frame N]` mostra passes/resolves/misc,
    N/D, `VkServeMiss`, etc.
- `tools/pad/gow1_menu.pad` — navegação do menu do GOW1 por swaps.
- `tools/pad/gow1_auto.pad` — rota completa (menu + caminhada), replay manual.
- `tools/xclipse-tui.sh` — TUI no terminal; restaura o terminal ao sair.
- `tools/xclipse-window.sh` — abre a TUI em uma janela Alacritty/Konsole.
  A TUI mostra GPU/FPS/temp/config/eventos e toca som via `paplay`
  (`/usr/share/sounds/freedesktop/stereo/complete.oga` etc.).
- `tools/test_render_scale.sh` — testes host do `RenderScale` 3/4.
- `tools/test_xclipse_hal.sh` — testes C++ do HAL (`ALL PASSED`).

Documentos:
- `docs/CODEBASE_MAP.md`
- `docs/GPU_OPTIMIZATION_LOG.md`
- `docs/GOW1_GPU_COST_TABLE.md`
- `docs/NEXT_GPU_GAIN_PLAN.md`
- `docs/RENDER_SCALE_075X.md`
- `docs/XCLIPSE_CONSOLE.md`
- `docs/HANDOFF_PROMPT.md` (este arquivo)

## 3. O que já está implementado

### 3.1 R2SS — MSAA nativo Xclipse

- `VK_EXT_multisampled_render_to_single_sampled` habilitado em
  `vulkan_device.h/.cc` (feature + property).
- `vulkan_msaa_render_to_single_sampled` em
  `vulkan_render_target_cache.cc`: guest 2x/4x rasteriza no sample count real,
  mas o storage é 1x AFBC/DCC; o driver resolve.
- `vulkan_command_processor.cc`: `VkMultisampledRenderToSingleSampledInfoEXT`
  no dynamic rendering.
- `vulkan_pipeline_cache.cc`: pipelines guest usam o sample count guest;
  pipelines internos (transfer/resolve) usam 1x.
- Quirk do NFS (`454107D9`) liga R2SS em RADV.
- Resultado NFS (captura): resolve color `1280x256 4x` caiu
  **2,32 → 0,68 ms/fr**; passe `1280x256` caiu de ~13,9 → 2,7 ms na cena
  capturada; corrida visualmente correta. Ainda há `1600x1600` depth resolves
  (~5,4 ms) e o limite térmico/CPU.

### 3.2 Texture-only depth no GOW1

- `vulkan_direct_host_resolve_texture_only`: resolve de depth escreve só na
  textura promovida, sem copiar para a RAM guest.
- Quirk do GOW1 (`4D5307D5`) liga com `IsMesaRadvDriver`; GOW1 usa
  `readback_resolve=none`.
- A/B controlado na mesma cena (“CHOOSE PATH”): **30 FPS nos dois**, ON
  **1152 MHz / 68 °C** contra OFF **1300 MHz / 74 °C**, imagem idêntica.
  Promovido no quirk.

### 3.3 Diagnósticos de resolve

Em `vulkan_render_target_cache.cc`:
- `VkDirectRefused` com `reason` (linha exata da recusa).
- `VkDirectRectType` (rect de tipo color/depth misturado).
- `VkDirectFormatMismatch` (formato do RT vs formato do resolve).
- `VkDirectOwnedSkip` / `VkDirectOwnedPartial`.
- `VkDirectFormatAlias` (experimental, rejeitado).
- Cvars experimentais (todas default **false**):
  - `vulkan_direct_host_resolve_owned_rects`
  - `vulkan_direct_host_resolve_texture_only`
  - `vulkan_direct_host_resolve_format_alias`
  - `vulkan_direct_host_resolve_prepromote`

### 3.4 Render scale 0,75x (960×540) — EM ANDAMENTO

Objetivo: host render 3/4 (960×540) com guest 1280×720, trocável por jogo/global.
- Fase 0 **feita**: `xenia/gpu/render_scale.h` com `RenderScale` racional
  (`kRenderScale075 = 3/4`), `Apply`/`ToGuest`; teste
  `tools/test_render_scale.sh` passou (1280→960, 720→540, tile 80→60, 16→12).
- Fase 1 **feita (experimental)**: cvar `render_scale_075x` em
  `texture_cache.cc`; `VulkanRenderTargetCache::host_render_scale_`; imagem/framebuffer
  960×540 em `CreateRenderTargetBackingResources`, `GetFramebuffer` e
  `EnsureRenderTargetHeight`. UI em `SettingSpec.kt` com aviso experimental;
  default 720p.
- Fase 2 **feita (experimental)**: fator host→guest (4/3) passado ao
  `SpirvShaderTranslator`; `PsParamGen`/vPos e dithering
  alpha-to-coverage usam coordenadas guest; cache `.rs075`.
- **Fase 3 NÃO implementada**: resolve upscale 960×540 → 1280×720. Sem ela a
  imagem in-game fica errada. O toggle está na UI **com aviso** e default
  `false`; não remover o aviso nem ligar por default até a fase 3.

### 3.5 PAL-50 / 50 Hz do guest

- O painel Android do A55 suporta 120/60/40/30/24/20 Hz; **não tem 50 Hz**.
- 50 Hz aqui é o **vblank do guest Xbox 360 (PAL-50)**:
  `use_50Hz_mode` e `video_standard` (1=NTSC, 2=NTSC-J, 3=PAL) já existiam no
  core e foram expostos em `SettingSpec` na nova categoria
  `Compatibilidade / Console`.
- `framerate_limit` ganhou opções **25 FPS (PAL-50)** e **50 FPS (PAL)**.
  Em jogo de 30 FPS, PAL-50 pode cadenciar em 25 FPS (50/2).

### 3.6 Outros

- Quirk GOW1 mantém `vulkan_msaa_single_sample_storage=true` e
  `vulkan_direct_host_resolve_texture_only=true`.
- Quirk NFS (`454107D9`) liga `vulkan_msaa_render_to_single_sampled=true`.
- `vulkan_direct_host_resolve_format_alias` foi testado e **rejeitado**:
  reduziu N/D de ~4,76 → 1,62 ms, mas a imagem ficou estourada em branco/azul.
- `vulkan_direct_host_resolve_owned_rects` foi testado: pulou um resolve color
  (`VkDirectOwnedSkip` base 720), sem ganho claro e risco de luz/tonemapping.
  Manter off.
- `vulkan_direct_host_resolve_prepromote` foi implementado (imagem 2D color
  pré-criada antes do resolve), mas o A/B não mostrou ganho (27,8 FPS nos três
  blocos no courtyard); provavelmente TextureKey não bateu ou a promoção não
  ocorreu. Manter off.

## 4. Medições reais (GOW1, RADV v1.9.5)

Setup: breakdown/passes ligados; valores inflados por timestamps; use para
ranking. VRS 1x1.

### Cela / transição / courtyard

| Cena | FPS | Frame | GPU exec | Resolves | N/D | Passes | Draws | Replay CPU |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Cela | ~30 cap | — | 9,50 | 16,14 | 5,29 | 19,71 | 2564 | ~1,5–2 ms |
| Transição 5000–5480 | — | — | 9,20 | 11,02 | 3,72 | 18,26 | 1603 | — |
| Courtyard 6000–7502 | 29,9 | 34,4 | 9,50 | 9,94 | 3,06 | 20,05 | 3426 | **16,3 ms** |

Top passes: `1280x720` 9,0–9,7 ms; `1280x512` 2x 6,2–7,7 ms; `400x192`
1,5–1,8; `1280x1440` 1,1; `880x864` 0,3.
Top resolves: `1280x512 2x` 1,4–1,5; `7e3→16F` 1,3–1,6; `8_8_8_8` direct
1,2–1,5; `7e3` N/D 1,0–1,3; `AS10` N/D 0,9–1,1; depth `1280x512 2x` 0,7–0,8;
`1280x208 2x` 0,6; depth `448/864` 0,2–0,7.

Última sessão segmentada (`segments`):
| Frames | GPU exec | Resolves | N/D | Passes | 720p | 512p | Draws |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1000–1999 (cutscene/cela) | 10,30 | 16,09 | 5,00 | 17,89 | 10,11 | 3,87 | 893 |
| 2000–2999 (cela jogável) | 5,10 | 13,28 | 3,67 | 22,46 | 9,17 | 9,70 | 5751 |
| 4000–4999 (courtyard) | 8,10 | 10,36 | 3,84 | 15,83 | 7,58 | 4,77 | 1615 |
| 8000–8099 | 5,80 | 11,83 | 3,71 | 24,46 | 11,14 | 9,42 | 4255 |

O courtyard já está no cap 30, mas o replay de CPU ~16 ms indica que o próximo
limite pode ser CPU. O pátio tem GPU 100% @1300 MHz e 70–75 °C.

### NFS MW 2005

- Press Start: 59 FPS, 20 draws, 18 passes, resolves 7,17 ms; 4x MSAA nativo.
- Corrida antes do R2SS: 25–30 FPS, GPU 100%, 1152–1300 MHz, 70–75 °C;
  passes `1280x720` 15,6 ms, `1280x512` 13,9 ms, 88,9 passes em `1280x256`;
  resolves `1600x1600` depth 5,4 ms, etc.
- Com R2SS: resolve `1280x256` 2,32→0,68 ms; `1280x256` passes ~13,9→2,7 ms;
  corrida visualmente correta a ~24,4 FPS, 79% GPU, 1025 MHz, 71 °C (térmica).

## 5. Dívida visual conhecida (não corrigir agora)

GOW1, cutscene ao sair da cela (“Shit.”/Dom): sombras muito duras/pretas no
rosto/costas. Suspeitos: `render_target_7e3_as_r11g11b10`, `spirv_ps_relaxed_math=9`,
caminho de shadow/depth/MSAA. Está documentado em
`docs/GPU_OPTIMIZATION_LOG.md`; resolver depois do desempenho, com A/B na mesma
cutscene.

## 6. Próximo passo recomendado — fase 3 do 0.75x

Implementar o upscale **no resolve para a memória guest**, não apenas no
presenter. Caminho recomendado: **imagem companheira 720p por RT + blit
hardware** (`vkCmdBlitImage` 960×540 → 1280×720), e o resolve compute existente
lê a imagem 720p como se fosse nativa.
- Vantagem: serve color/depth/MSAA depois; não muda o shader de resolve.
- Custo: imagem/descriptor/barriers por RT; gerenciar memória; testar 1x color
  primeiro, depois depth, MSAA/R2SS.
- Alternativa mais simples: blit direto para a textura promovida
  (resolve-to-texture); cobre só color já promovido e não o backbuffer final.
- **Não** expor/ligar `render_scale_075x` como pronto antes da fase 3; a imagem
  fica errada.
- 960×540 é 0,75x, 56,25% dos pixels, tile 60×12. 1024×576 (64%) tem tile 12,8
  e não é seguro.

## 7. Comandos úteis

```bash
# estado
tools/xclipse.lua status
tools/xclipse.lua gpu --seconds 10
tools/xclipse.lua watch --seconds 30

# build/test
bash tools/test_xclipse_hal.sh
bash tools/test_render_scale.sh
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew :app:testDebugUnitTest :app:assembleRelease

# instalar
adb -s RXCXB05B1FZ install -r app/build/outputs/apk/release/app-release.apk
adb -s RXCXB05B1FZ shell appops set com.xeniaxclipse.emu MANAGE_EXTERNAL_STORAGE allow

# GOW1 autoplay até a cela/courtyard (não mata no fim)
tools/xclipse.lua auto --goal cell --wait 45

# A/B de uma prop na cena atual
tools/xclipse.lua ab --prop resolve_texture_only --seconds 15
tools/xclipse.lua ab --prop render_scale_075x --seconds 15 # NÃO antes da fase 3

# logs/tabelas
tools/xclipse.lua segments bench/LOG/xe.log --window 1000
tools/xclipse.lua analyze bench/LOG/xe.log --from-frame 6000 --to-frame 7502
tools/xclipse.lua resolve bench/LOG/xe.log

# config
tools/xclipse.lua cfg get GPU.render_scale_075x
tools/xclipse.lua cfg set GPU.render_scale_075x=false
tools/xclipse.lua clearprops
tools/xclipse.lua recover

# TUI/sininho
tools/xclipse.lua tui
tools/xclipse-window.sh
tools/xclipse.lua need "preciso que você jogue na cela"
```

## 8. Armadilhas

- **Não** ligar `render_scale_075x` antes da fase 3: RT 960×540 sem resolve
  upscale = imagem errada.
- **Não** ligar `vulkan_direct_host_resolve_format_alias`: corrompeu a imagem
  (branco/azul).
- **Não** ligar `vulkan_direct_host_resolve_owned_rects` em color: pulou
  resolve de luz; sem ganho claro.
- `vulkan_direct_host_resolve_prepromote` não mostrou ganho; manter off.
- GOW1 quirk já tem texture-only; NFS quirk tem R2SS.
- Config global limpa atual: `readback_resolve=uma`, VRS 0,
  `log_gpu_frame_time_breakdown=false`, `render_scale_075x=false`.
- O `ab` altera **props de runtime**, não o TOML. Não confundir com mudança de
  config.
- O jogo estava parado, ~41–44 °C, após o último teste. A TUI pode estar aberta
  em uma janela Alacritty.
- O repo não tem commits; faça commit antes de mudanças grandes.
- Nunca matar o jogo enquanto o usuário estiver jogando; pedir para ele ficar
  numa cena estável e usar screenshots.
