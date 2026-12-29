# Diário de Otimização de GPU — Xclipse 530 / GOW1

Registro cronológico de medições reais, hipóteses e mudanças. Números são do
Galaxy A55 (`RXCXB05B1FZ`, Exynos 1480, Xclipse 530, RADV v1.9.5) e não são
estimativas.

---

## 2026-12-12 — Fase A.1: menu, cela, corredor e resolves

### Ferramenta

- Criado `tools/xclipse.lua` (console ADB): status/GPU/watch, launch, autoplay,
  pad/`.pad`, config pull/push, bench com backup/restore, análise de `xe.log`.
- Criado `tools/pad/gow1_menu.pad` (menu por swaps) e `tools/pad/gow1_auto.pad`
  (rota completa, mantido para replay manual).
- `docs/XCLIPSE_CONSOLE.md` documenta o uso.

### Medições

| Cena | FPS | GPU | Clock | Temp |
|---|---:|---:|---:|---:|
| `PRESS START` | 30,0 | 61% | 450 MHz | 55 °C |
| Menu principal 3D | 25–28 | 100% | 1300 MHz | 74–77 °C |
| Cela (gameplay inicial) | ~22 | 100% | 1152 MHz | 70–73 °C |
| Corredor com light shafts | 18–20 | 100% | 1025–1152 MHz | 68–70 °C |
| Pátio/sala após a cela | 27,9–28,7 | 100% | 1152 MHz | 69–73 °C |

- O menu **não é UI 2D**: é uma cena UE3 3D com HDR/bloom e resolves. Por isso
  satura a GPU e aquece o aparelho antes mesmo do jogo.
- O `gpu_busy=100%` do sysfs coincide com o HUD; não é leitura presa. O clock cai
  por throttle térmico (1300 → 1152 → 1025 MHz), derrubando o FPS.
- A medição da cela/corredor exige esperar a cutscene e andar; navegação por A
  com waits curtos ficou presa em `SELECT DIFFICULTY` e mediu o menu. Corrigido
  com waits maiores + detecção de `XDROID-PAD checkpoint-reset`.

### Diagnóstico dos resolves (breakdown + `resolve_dest_diag`)

Resolve não-direto (VRS 1x1, cena inicial): ~5,8–6,8 ms/fr no total.

- `VkDirectRefused ... reason L4043`: o resolve é color mas os tiles EDRAM são
  de um **depth RT** (`kD24S8`), ou vice-versa. A engine reusa as mesmas tiles
  para depth/color.
- `VkDirectRefused ... reason L4120`: o resolve pede
  `k_2_10_10_10_AS_10_10_10_10` (storage `k_2_10_10_10`) mas o RT está como
  `k_2_10_10_10_FLOAT` (7e3). Formato de EDRAM e formato de armazenamento do RT
  divergem.
- `VkResolveNoStore`: destinos ainda não promovidos a `resolve_dest_storage`
  no momento do resolve (`no promoted texture in the format`), forçando texload
  posterior.

### Mudança: ownership no direct-host (experimental)

`vulkan_direct_host_resolve_owned_rects` (default `false`; prop ao vivo
`debug.xendroid.resolve_owned_rects`):

- No `TryDirectHostResolveCopy`, só entram retângulos cujo `key.is_depth` bate
  com o tipo do resolve.
- Se nenhum tile pertence ao tipo do resolve, a faixa é marcada como resolvida
  sem copiar a superfície errada (evita dump/cópia de depth como color).
- Se alguns tiles pertencem, o dispatch cobre só esses tiles
  (`VkDirectOwnedPartial`), sem exigir cobertura total.
- Gate: `SettingSpec` em `Vulkan`, toggle “Resolve direto só com tiles da mesma
  superfície”.

**Status:** código compilado; validação visual/A-B no aparelho pendente na hora
da escrita. Se a cena perder efeitos (DOF/bloom), manter `false` e reavaliar.

### Próximos passos

1. Rodar `auto --goal corridor` e `ab --prop resolve_owned_rects` com o APK novo.
2. Conferir screenshots antes/depois (sombras, HUD, iluminação) e o total
   non-direct em `xe.log`.
3. Se seguro, promover para o quirk do GOW1 em `game_quirks.cc` com
   `IsMesaRadvDriver`.
4. Atacar o mismatch de formato (`AS_10_10_10_10` ↔ 7e3) com variante de shader
   baseada no formato real do RT, também atrás de cvar + A/B visual.
5. Medir VRS 0/1/3 fixo desde o boot na mesma cena, sem trocar no meio.

---

## 2026-12-12 — Texture-only depth promovido no GOW1

A/B controlado na mesma cena (pátio/“CHOOSE PATH”, VRS 0, R2SS):

- OFF: 30 FPS, GPU 100% @1300 MHz, 74 °C.
- ON: 30 FPS, GPU 100% @1152 MHz, 68 °C, imagem idêntica (screenshot
  comparado).
- O clock/temperatura menores mostram menos trabalho de GPU; o cap de 30
  esconde o ganho de FPS nessa cena.

Promovido para `game_quirks.cc`:
`{0x4D5307D5, "vulkan_direct_host_resolve_texture_only", true, ...,
IsMesaRadvDriver}`. O GOW1 usa `readback_resolve=none`, então não há leitura
de depth pela CPU que exija a cópia para RAM.

Também adicionado `tools/xclipse.lua segments XE.LOG` para gerar a tabela de
ms por janela de frames automaticamente.

## Dívida visual conhecida — GOW1 — **RESOLVIDA em 2026-12-13**

Cena: cutscene inicial na cela (Dom de costas/braço esquerdo/nuca em *"Is that right."* e *"What about the other prisoners?"*).
Sintoma: polígonos triangulares e faixas em preto sólido nas costas, nuca e braço esquerdo do Dom.

### Isolamento científico (4 runs controladas na mesma cutscene)

1. **Baseline com quirks Xclipse** (`bench/20261213_090056_gow1_shadow_baseline/`): `30,0 FPS`, GPU `89–98% @ 1300 MHz` — **artefato presente** em `cut_09_t45s.png` e `cut_10_t50s.png`.
2. **Defaults puros do Xenia** (todos os 20 quirks GOW1/RADV desligados via `4D5307D5.config.toml`, `bench/20261213_090442_gow1_shadow_pure_defaults/`): `22,0–23,8 FPS`, GPU `100% @ 1300 MHz` — **artefato 100% idêntico**, comprovando que **nenhum quirk do XeniaXclipse** causou o bug.
3. **`depth_float24_convert_in_pixel_shader=true` + `depth_float24_round=true` + `VRS=0`** (`bench/20261213_090945_gow1_shadow_test_f24/`): `18,6–20,3 FPS` — **artefato 100% idêntico**.
4. **Patch oficial `Black Shading Fix`** (`GUseTilingCode = FALSE`, `GTilingMode = 4`, `bench/20261213_091324_gow1_shadow_test_patch/` + gameplay Act 1 `bench/20261213_092443_gow1_black_shading_fix_hall_clean/`):
   - **Visual:** polígonos pretos na nuca, costas e braço esquerdo do Dom **100% eliminados**; armadura do Marcus, sombras no chão e iluminação em gameplay 100% limpos.
   - **Desempenho (bônus!):** ao desligar o predicated tiling 2× MSAA na própria UE3, o consumo de GPU na cutscene caiu de `89–98% @ 1300 MHz` → **`80–87% @ 1152–1300 MHz`**, e no gameplay Act 1 (corredor/cela) manteve **`30,0 FPS` cravados** baixando de `90,3% @ 1300 MHz (70–74 °C)` para **`85,2% @ 1152 MHz (62–66 °C)`** (`-8 °C`).

### Correção permanente integrada no APK

- `emulator-core/src/main/cpp/xenia/src/xenia/patcher/CMakeLists.txt`: corrigido o fallback do bundle de patches para incluir os **503 arquivos `.patch.toml`** de `patches/xenia-canary/patches/` (`93 KiB` comprimidos; antes o bundle embutido saía vazio porque `build/data_repos/game-patches/patches` não existia no repo).
- `emulator-core/src/main/cpp/xenia/src/xenia/patcher/patch_db.cc`: tabela declarativa `kDefaultEnabledBundledPatches[]` + `ApplyDefaultEnabledBundledPatches()` habilitando `"Black Shading Fix"` por padrão para `0x4D5307D5` (US/EU, TU5 e Japan), preservando prioridade de qualquer override local em `compose/patches/`.

## 2026-12-12 — A/B de resolves N/D no GOW1 (format alias x ownership)

- **`vulkan_direct_host_resolve_format_alias`**: habilitado ao vivo reduziu os
  N/D de ~4,76 → 1,62 ms/fr, mas a imagem ficou **estourada em branco/azul**
  (`ab_resolve_format_alias_.../on.png`). O shader direct não reproduz a
  semântica do copy staged para AS10 ↔ 7e3; o ganho era real, mas o resultado
  é inválido. **Rejeitado**, default `false`; só volta com um shader dedicado
  que faça a conversão bit-exata do caminho staged.
- **`vulkan_direct_host_resolve_owned_rects`**: ON não mostrou ganho claro de
  FPS (30,0 → 29,4 → 29,9 no A/B) e gerou `VkDirectOwnedSkip` em um resolve
  **color** (`base 720 rows 45`) e `Partial` em depth (162/168 tiles). A
  screenshot ON pareceu normal, mas pular color é arriscado para iluminação/
  tonemapping; o “clareou e voltou” visto em gameplay foi o teste de format
  alias, não este. **Manter `false`** até um A/B específico de luz.
- Conclusão: os N/D de color precisam de um shader de conversão dedicado, não
  do fast/full direct atual. O filtro de ownership só deve ser reconsiderado
  para depth, com validação de sombra.

## 2026-12-12 — NFS Most Wanted (`454107D9`, ISO Germany)

Teste rápido de menu/Quick Race, VRS 0, RADV v1.9.5, breakdown + passes ligados
(portanto os tempos abaixo incluem o custo dos timestamps; servem para comparar
cenas, não como FPS absoluto).

### Press Start (imagem parada)

- 59 FPS, **20 draws, 18 passes**, GPU 62–84% a 864 MHz.
- `gpu_exec=3,30 ms`, `resolve_ms=7,18 ms`, resolves somados `7,17 ms/fr`.
- Top resolves: `1280x256 k_8_8_8_8 4x` **2,20 ms**;
  `1280x720 k_8_8_8_8 1x` **1,66 ms** (2 resolves);
  `1280x208 4x` 0,83 ms; depth `1280x256 4x` 0,48 + 0,35 ms; depth
  `1280x208 4x` 0,38 ms.
- Conclusão: o “Press Start” não é barato. A cena é 3D e o custo é
  **resolve de 4x MSAA + clears de tela cheia**, não desenho de geometria.

### Quick Race

- 25–30 FPS, GPU 100% a 1152–1300 MHz, 70–75 °C; throttle para 1152 MHz.
- `gpu_exec=12,10 ms`, `resolve_ms=10,06 ms`, `draws=2587`,
  `render_passes=229`.
- Passes (com timestamps): `1280x720` 15,61 ms (13,6 passes, 1166 draws);
  `1280x256` **13,91 ms (88,9 passes, 3110 draws)**; `640x720` 5,30 ms;
  `280x256` 5,19 ms; `1600x1600` 2,77 ms (sombras).
- Resolves: depth `1600x1600` 3,03 ms + 2,47 ms (clear); color
  `1280x256 4x` 2,32 ms; depth `1280x256 4x` 1,45 ms + 0,84 ms non-direct;
  color `1280x720` 1,35 ms; `256x256 4x` 1,20 ms; etc.
- `VK_EXT_multisampled_render_to_single_sampled` está na lista de extensões
  suportadas pelo driver. O NFS **já usa RTs 4x MSAA nativos** no RADV
  (`IsNonTurnipMobileTiler` exclui RADV, então `vulkan_msaa_4x_as_2x2` não é
  aplicado). O gargalo não é “4x MSAA emulado”, e sim os **resolves compute
  próprios + 88 passes em 1280x256**.

### Caminho recomendado para o “MSAA nativo”

1. Implementar o caminho `VK_EXT_multisampled_render_to_single_sampled`:
   armazenamento 1x, rasterização no sample count guest (2x/4x) e resolve
   automático pelo hardware. Isso elimina o storage 4x e os resolves compute
   de cor, mantendo AA.
2. Para títulos que não precisam de AA real, comparar com
   `vulkan_msaa_single_sample_storage=true` (mais barato, sem MSAA efetivo).
3. `msaa_4x_as_2x=true` é o meio-termo nativo (2x) para 4x em títulos pesados.
4. O gargalo de **88,9 passes em 1280x256** precisa de investigação separada
   (shadow/reflection passes) antes de prometer 30 FPS na corrida.

Estado: config global restaurado de `bench/nfs_config_backup.toml`, jogo
fechado, props limpas. Aparelho em resfriamento (GPU ~61 °C no fechamento).

---

## 2026-12-13 — Fechamento 720p Nativo + CPU Big/Little + Portal GOD + Placar Final Limpo

Todas as medições abaixo foram feitas com o **mesmo `xenia-canary.config.toml` global limpo** (720p nativo, `render_scale_075x=false`, `readback_resolve="uma"`, `occlusion_query="fast"`, `vulkan_shading_rate=0`, `breakdown=false`, sem `.config.toml` por jogo, RADV v1.9.5), validando os perfis automáticos em `game_quirks.cc`:

### Principais entregas promovidas

1. **Banda EDRAM + FP16 (`d248d55d6`, `dcf2488f3`):**
   - `vulkan_direct_host_resolve_format_alias` (bit-exato via `SOURCE_PACK_FORMAT_OVERRIDE`): `-2,67 ms/fr`.
   - `vulkan_direct_host_resolve_depth_owned_rects`: `-1,16 ms/fr`.
   - `vulkan_direct_host_resolve_color_texture_only` (GOW1): `-1,43 ms/fr`.
   - `spirv_ps_relaxed_precision=2` (FP16 dataflow-guarded em PS): passe `1280×512` `-5,2%`, `gpu_busy` `100% → 94,5% @ 1300 MHz`.
   - Wave32 (`VK_EXT_subgroup_size_control`) e `RADV_PERFTEST=nggc` medidos em A/B e mantidos OFF (neutro/regressão na Xclipse 530).
2. **Defaults globais RADV + Correção R2SS no NFS MW (`417afe07c`):**
   - `kHostExactDefaults[]` em `game_quirks.cc` ativa 9 otimizações matematicamente exatas em todos os títulos sob Mesa RADV.
   - R2SS (`VK_EXT_multisampled_render_to_single_sampled`) é emulado por software por render pass na RDNA2 IMR (`+127 ms` CPU / `+51 ms` GPU no NFS MW); substituído por `vulkan_msaa_single_sample_storage=true` + `vulkan_direct_host_resolve_texture_only=true` + `spirv_ps_relaxed_precision=2` (`6–8 → 48,6–51,3 FPS` na garagem; `31,10 FPS` na pista).
3. **CPU Big/Little + SHM Hoisting (`bbff232d5`):**
   - `ShouldPinGuestCpuToBigCores`: `Guest CPU 0..5` nos 4 Cortex-A78 (`cpu4..7`), `Guest I/O` nos Cortex-A55 (`cpu0..3`).
   - `shm_hoist_unused_in_submission=true`: quebras de render pass por `shared_memory` caíram `125,6 → 44,5 / frame` (`-64,6%`) no NFS MW.
4. **Portal: Still Alive (`58410960`) + Perfil Source Engine (`77558bec9` + `audio_system.cc`):**
   - Startup GOD estabilizado (`8/8` limpos vs `1/6` antes) com `a64_native_reserved_ops=false`, `apu_pump_topup=false`, `apu_adaptive_queue=false` + folga pós-callback de `2,67 ms` em `audio_system.cc`.
   - `kEngineProfiles[]` (`Source Engine`) corrige o 3D preto e texto corrompido (`"PFPPPIPPP"`) para Portal, Orange Box, L4D, L4D2 e Portal 2.
   - Breakdown GPU (`bench/20261213_083103_portal_god_gpu_breakdown/`): Menu 3D (`f:1388..1616`) `passes 16,92 + resolves 5,54 + texload 0,99 ≈ 23,45 ms @ 750 MHz`; Câmara 00 (`f:2937..3448`) `passes 16,48 + resolves 5,66 + texload 1,16 ≈ 23,30 ms @ 720 MHz` (`~12,9 ms` projetados @ 1300 MHz — GPU sobra folgada e o DVFS reduz o clock pela metade).
   - `vulkan_direct_host_resolve_gamma_alias=true` zerou `NOT DIRECT` (`1,97 → 0,00 ms/fr`) mas regrediu boot do GOD (`0/2` travou em `f:0000451`); descartado.

### Placar final limpo (720p nativo, sem breakdown, RADV v1.9.5)

| Jogo | Cena in-game | FPS | GPU % | Clock médio | Temp | Pasta `bench/` |
|---|---|---:|---:|---:|---:|---|
| **Portal: Still Alive** (`58410960`, GOD) | Câmara 00 (1ª pessoa) | **29,9 cravados** | 72–76% | 648–750 MHz | 51–56 °C | `20261213_082604_final_portal_god_720p_clean` |
| **NFS Most Wanted** (`454107D9`) | Quick Race (na pista) | **31,10** | 80,8% | 1118 MHz | 65–73 °C | `20261213_082829_final_nfs_mw_720p_clean` |
| **Gears of War 1** (`4D5307D5`) | Act 1 (salão iluminado) | **30,0 cravados** | 90,3% | 1300/1300 MHz | 70–74 °C | `20261213_085113_final_gow1_720p_clean` |

---

## 2026-12-13 — The Sims 3 (`454108E2`): BC3 direto na imagem + quirks validados

### Contexto

O gargalo estrutural da vizinhança era o caminho de upload de `k_DXT4_5`
(BC2/BC3/BC5, 128 bits por bloco): `IsLoadToImageCandidate` só aceitava
formatos não comprimidos, então cada reload fazia
`AcquireScratchGpuBuffer` → `SubmitBarriers(true)` (fechando o pass
`640×720`) → dispatch → barreira → `vkCmdCopyBufferToImage`. Na vizinhança
isso aparecia como **37,5–66,6 barreiras de textura/fr** e **51,5–83,8
reaberturas do mesmo framebuffer/fr**.

### Mudança implementada

- Novo shader `texture_load_128bpb_image.cs.slang` (variante image do
  `texture_load_128bpb.xesli`): uma thread carrega 2 blocos de 16 B e faz
  `imageStore` de um `uint4` por bloco.
- `vulkan_texture_cache.cc`: BC2/BC3/BC5 agora usam
  `VK_FORMAT_R32G32B32A32_UINT` como alias de storage e a imagem é criada com
  `VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT`; o view de blocos tem
  1 texel por bloco 4×4. O pipeline image do `kLoadShaderIndex128bpb` é
  registrado em `load_shader_code_image`.
- O caminho cobre base e mips (`load_levels_to_image`) e cai para o upload
  por buffer se o driver recusar o alias (com log e sem perder a textura).

### Verificação objetiva

- `xe.log` do build novo: **nenhum `VkMiscTime: texcopy k_DXT4_5`**; o
  `texload` vai direto para a imagem. No build antigo cada `texload k_DXT4_5`
  era seguido de `texcopy k_DXT4_5`.
- Menu principal e mapa da nova partida (`SBench`, Moonlight Bay) renderizam
  100% limpos, sem textura preta/borrada; CAS com o Sim de calça vermelha e o
  reflexo do espelho limpos. A corrupção intermitente de pernas em DXT
  (blocos vermelho/preto) observada no build antigo não reapareceu no build
  novo em 3 entradas de CAS.
- Nenhum `falling back to a plain texture` / `Failed to create the ...
  storing into the image` no log.

### Medições do build novo (breakdown ligado, RADV v1.9.5)

| Cena | FPS | GPU | Clock | Temp | passes | resolves | texload |
|---|---:|---:|---:|---:|---:|---:|---:|
| Menu principal 3D | 30,0 (cap) | 31–45% | 450 MHz | 49–51 °C | — | — | — |
| Mapa da nova partida (60 Hz) | **60,0** | 59–68% | 450 MHz | 51–53 °C | 1 pass `1280×720` 2,87 ms (62 draws) | 1,57 ms | 0,45 ms (k_8_8_8_8) |
| CAS (30 FPS cap) | 30,0 | 68–99% | 1152 MHz | 60–66 °C | 11,7 ms somados | ~8,0 ms | 0,45 ms |

#### Tabela de custo do CAS (f:19725–19815, 30 FPS cap)

| Pass/resolve/misc | ms/fr | Dificuldade (0–10) |
|---|---:|---:|
| pass `1040×512` (8 passes, 13 draws) | 3,92 | 4 |
| pass `1280×720` (8,1 passes, 57 draws) | 3,33 | 3 |
| pass `640×720` (2,1 passes, 32 draws) | 2,70 | 2 |
| resolve color `1024×512` | 2,70 | 3 |
| resolve color `1280×720` | 2,10 | 2 |
| resolve color `640×360` | 0,96 | 2 |
| resolve depth `1024×1024` | 0,97 | 2 |
| resolve color `640×720 2x` | 0,72 | 1 |
| resolve depth `640×720 2x` | 0,82 | 1 |
| resolve color+clear `640×720 2x` | 0,69 | 1 |
| pass `640×368` (6 passes) | 1,13 | 1 |
| pass `320×192` | 0,24 | 0 |
| pass `640×1440` | 0,33 | 0 |
| xfer `1040×1024` + `1280×720` | 0,50 + 0,66 | 1 |
| texload `k_8_8_8_8 2^20tx` | 0,45 | 1 |

O CAS é limitado pelo cap de 30 FPS e por `wait_reg_mem` (27 ms/fr de espera
do guest), não por GPU: a soma GPU é ~20 ms. Não é o alvo da otimização.

#### Baseline live medido na sessão anterior (para comparação)

| Cena | passes | resolves | texload/setup | total GPU | dificuldade |
|---|---:|---:|---:|---:|---:|
| Casa parada | 13,85 ms | 8,76 ms | 0,68 ms | 23,3 ms/fr | 6 |
| Quintal/frente | 17,87 ms | 9,13 ms | 0,83 ms | 27,8 ms/fr | 7 |
| Vizinhança zoom-out | 22,50 ms | 11,23 ms | 1,60 ms | 35,3 ms/fr + 15–25 ms gaps | 9 |

O ganho do caminho BC3 está nas **barreiras/reaberturas** da vizinhança, que
não são capturadas pelo custo de `texcopy` (0,01–0,05 ms/fr): era o
`SubmitBarriers(true)` que picotava o pass. A medição live da casa/vizinhança
com este build ficou pendente porque o save `SXclipse` carrega em **Edit
Town** com a família no household bin (não em live mode); os números acima
são o baseline real e o alvo a revalidar quando o save live estiver
disponível. O mapa/CAS do build novo já confirmam o caminho BC3 sem cópia.

### Quirks promovidos para `454108E2` (Layer 3, `IsMesaRadvDriver`)

Medidos no sweep ao vivo da sessão anterior, visualmente idênticos:

- `vulkan_direct_host_resolve_texture_only=true` — depth `1024×1024 kD24S8`
  1,22 → 0,83 ms/fr (**-32%**).
- `vulkan_direct_host_resolve_color_texture_only=true` — color resolves
  10,1–10,9 → 7,5–8,0 ms/fr (**-2,5 a -3,0 ms/fr**); `1280×720 8888`
  3,98 → 2,82 ms e `640×360 8888` 2,10 → 1,46 ms.
- `vulkan_shading_rate=1` — VRS 2×1, frames do sweep idênticos.

Não promovidos por falta de medição no Sims 3 (ficam fora do perfil):
`submit_on_primary_buffer_end`, `vulkan_msaa_single_sample_storage`,
`spirv_ps_relaxed_math=9`, `spirv_ps_relaxed_precision=2`,
`alu_round_toward_zero=false`. As armadilhas conhecidas da Xclipse 530
continuam proibidas (`vulkan_in_pass_resolve`, `merge_tiling_bands`,
`vulkan_resolve_compute_64x1`, `vulkan_resolve_wave32`, `radv_nggc=1`).

---

## 2026-12-13 (Parte 2) — The Sims 3 (`454108E2`): Correção de Coalescing `SharedMemory`, BC1/BC4 `load_to_image`, Benchmark Live Completo e Diagnóstico CPU/GPU

### 1. Causa raiz das 67 reaberturas de pass na vizinhança (live)
No primeiro benchmark live na vizinhança zoom-out com `feeb4792e`, o `texcopy k_DXT4_5` nos níveis base sumiu, **mas** `VkPassEndBarriers: textures` continuou em **`65,2–67,2/fr`** (`640×720` em **66,6 passes**, `reopened = 77,1/fr`) mesmo com a câmera 100% parada. O `VkWatch` revelou a causa real:

- `protects = 342/fr`, `faults = 153,6/fr`, `unprotect_pages = 2456/fr` (**exatamente 16,0 páginas = 64 KB por fault!**).
- `SharedMemory::MemoryInvalidationCallbackImpl` expandia cada page fault de 4 KB para 64 KB parando apenas em `system_page_flags_valid_and_gpu_written_`, **sem parar em `texture_watched_pages_`**. Como o The Sims 3 aloca buffers dinâmicos de CPU nos mesmos blocos de 64 KB que texturas estáticas (`DXT1`, `DXT4_5`, `k_8`), cada escrita dinâmica invalidava colateralmente dezenas de texturas vizinhas a cada frame.

### 2. Correções implementadas em C++
1. **`xenia/gpu/shared_memory_coalesce.h` + `shared_memory.cc`** (`shm_coalesce_stop_at_texture_watch`, default `true`, prop live `debug.xendroid.shm_stop_tex_coalesce`): para o coalescing de 64 KB antes de qualquer página marcada em `texture_watched_pages_`, preservando invalidação exata da página faltante. Validado com teste C++20 ASan/UBSan (`tools/test_shm_coalesce.sh`: **ALL PASSED**).
2. **`xenia/gpu/vulkan/vulkan_texture_cache.cc`**: adicionados **`BC1` (`VK_FORMAT_BC1_RGBA_UNORM_BLOCK`) e `BC4` (`VK_FORMAT_BC4_UNORM_BLOCK`)** ao caminho `load_to_image` usando `VK_FORMAT_R32G32_UINT` + `VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT` e o shader existente `texture_load_64bpb_image_cs`.
3. **`xenia/gpu/vulkan/vulkan_command_processor.cc`**: props live `debug.xendroid.shm_stop_tex_coalesce` e `debug.xendroid.submit_pbe` para A/B exato na mesma câmera.

### 3. A/B Ao Vivo na Mesma Câmera de Vizinhança (`XclipseBenchLive`, RADV v1.9.5, `breakdown=true`)

| Métrica | Antes (`ab_B`, old coalesce) | Depois (`ab_A`, `shm_stop_tex_coalesce=1`) | + `shm_unwatch_decay_frames=8` + MSAA 1x + FP16 | `submit_pbe=0` (`ab_C`, **REJEITADO**) |
|---|---:|---:|---:|---:|
| **`VkPassEndBarriers: textures`** | **48,9/fr** (baseline antigo 67,2) | **0,0/fr (-100%)** | **0,0/fr (-100%)** | 0,0/fr |
| **`VkPassEndBarriers: shared_memory`** | 0,8/fr | 0,6/fr | **0,3/fr** | **23,3/fr** (pior!) |
| **Passes `640×720`** | **50,5 passes** (baseline 66,9) | **2,3 passes (-95%)** | **2,1–2,5 passes (-97%)** | 21,4 passes |
| **`reopened on same framebuffer`** | **59,7/fr** (baseline 83,8) | **10,8/fr (-82%)** | **8,8/fr (-90%)** | 31,2/fr |
| **`render_passes` totais** | **88** (baseline 112) | **41 (-53%)** | **36 (-68%)** | 58 |
| **`texload/texcopy k_DXT4_5` & `k_DXT1`** | ~60/fr | **0,00 ms (sumiu!)** | **0,00 ms (sumiu!)** | 0,00 ms |
| **`VkWatch` `protects` / `protect_pages`** | 295 / 758 | 219 / 382 | **134 / 204 (-61% / -78%)** | 227 / 395 |
| **Pass `640×720` (ms @ ~700 MHz)** | 12,55 ms | 13,08 ms | **10,94 ms (-16%)** | 13,86 ms |
| **Resolve `640×720 kD24S8 2x`** | 1,33 ms | 1,44 ms | **0,85 ms (-41%)** | 1,42 ms |
| **CPU `GpuFrame exec` / `draw`** | 51,6 / 36,4 ms | 52,9 / 36,2 ms | **41,3 / 28,9 ms (-29%)** | 47,3 / 32,3 ms |
| **FPS (`breakdown=true`)** | 15,53 FPS | 16,37 FPS | **18,24 FPS** | ~17 FPS |

### 4. Tabela de Custo GPU Atualizada (Casa/Quintal vs Vizinhança Zoom-Out)

| Componente GPU | Casa/Quintal (`30,2 FPS` @ 1300 MHz) | Vizinhança (`18,2 FPS` @ ~700 MHz, ~19,3 ms eq. @ 1300) | Dificuldade (0–10) | Status |
|---|---:|---:|---:|---|
| Pass `640×720` (2× MSAA → 1× storage) | **6,89 ms** (13,7p, 389d) | **10,94 ms** (**2,5 passes**, 1681d) | **2** | **Resolvido** (`-97%` passes, `-16%` ms) |
| Pass `1280×720` (pós/UI/HUD) | **4,03 ms** (12,7p, 133d) | **5,82 ms** (14,8p, 321d) | **3** | Otimizado com FP16 PS |
| Resolve `1280×720 k_8_8_8_8 1x` | **2,24 ms** (5,0×) | **3,91 ms** (5,3×) | **2** | **Resolvido** (`-37%` vs 3,58 ms) |
| Pass `640×368` (efeitos meia res.) | **1,98 ms** (10,1p, 34d) | **3,19 ms** (10,5p, 39d) | **3** | Otimizado com FP16 PS |
| Pass `1040×1024` (shadow map) | **0,50 ms** (1,0p, 105d) | **2,23 ms** (1,6p, 319d) | **4** | `spirv_vs_relaxed_math=1` |
| Resolve `640×360 k_8_8_8_8 1x` | **1,10 ms** (10,0×) | **1,97 ms** (10,5×) | **2** | **Resolvido** (`-38%` vs 1,78 ms) |
| Resolve `640×720 k_8_8_8_8 2x` (color+clear) | **1,27 ms** (2,0×) | **1,80 ms** (2,2×) | **1** | **Resolvido** (MSAA 1× + tex-only) |
| EDRAM xfers (`1040×1024` + `1280×720`) | **1,21 ms** (31 xfers) | **1,91 ms** (31 xfers) | **5** | Aliases reais color↔depth |
| Resolve `1024×1024 kD24S8 1x` (depth) | **0,59 ms** (1,0×) | **1,20 ms** (1,1×) | **1** | **Resolvido** (`-53%` vs 1,25 ms) |
| Resolve `640×720 kD24S8 2x` (depth) | **0,83 ms** (2,0×) | **0,85 ms** (2,1×) | **1** | **Resolvido** (`-41%` vs 1,43 ms) |
| Passes menores (`640×1440`, `320×256`, `80×192`) | **0,73 ms** | **1,01 ms** | **1** | Baixo impacto |
| Texload + Setup (`k_8_8_8_8` + `k_8` + setup) | **0,74 ms** | **0,79 ms** (**0,00 ms BC1/BC3!**) | **2** | **Resolvido** (`VkPassEndBarriers: textures=0,0`) |
| **Subtotal GPU real** | **~22,3 ms @ 1300 MHz** | **~35,8 ms @ 700 MHz (~19,3 ms @ 1300)** | — | **GPU sobrando!** |

### 5. Validação Visual & Causa do Gargalo Remanescente na Vizinhança
- **Validação visual (`XclipseBenchLive` dia/noite/interior/vizinhança/thumbnails):**
  - `spirv_ps_relaxed_math=9` causou **pia do banheiro e detalhes da varanda vizinha azul-vivo** em `02_neighborhood_fullopt.png`. A/B isolado (`01_no_ps_relaxed_math.png`) confirmou que **`spirv_ps_relaxed_math=0` corrige 100%** mantendo `vulkan_msaa_single_sample_storage=true`, `spirv_ps_relaxed_precision=2`, `alu_round_toward_zero=false`, `spirv_vs_relaxed_math=1`, `spirv_texture_implicit_lod=true`, `vulkan_shading_rate=1` e `resolve_*_texture_only=true` **pixel-idênticos** (incluindo thumbnails de save da casa + Sim no menu Load!).
- **Por que a vizinhança zoom-out (2250–2390 draws) ainda fica em ~17–19 FPS sem `breakdown`?**
  - **Não é mais gargalo de GPU:** a Xclipse 530 roda folgada em **`65–71% @ 648–750 MHz (54–56 °C)`** (~33–38% da capacidade máxima de 1300 MHz).
  - **Perfil por thread (`top -H` + `/proc/<pid>/task/*/stat`):** **`Guest CPU 0` cravado em `96,4%`** (91% user / 9% sys) rodando a simulação Mono C# + culling da cidade com **`cpu4` (Cortex-A78 Big) limitado pelo governador térmico/bateria da Samsung em `1824–2016 MHz`** (de `2750 MHz`), `Guest CPU 2` em `64%` e `GPU Commands` em `67,8%`. Como o Sims 3 usa VSync step de 16,67 ms (30 → 20 → 15 FPS), cruzar 33,3 ms na CPU trava o quadro em `50,0 / 66,6 ms`. A próxima fase (CPU/JIT) ataca diretamente esse limite.

### 6. Quirks Finais Promovidos para `454108E2` (`game_quirks.cc`, Layer 3)
- `vulkan_direct_host_resolve_texture_only = true` (`IsMesaRadvDriver`)
- `vulkan_direct_host_resolve_color_texture_only = true` (`IsMesaRadvDriver`)
- `vulkan_shading_rate = 1` (`IsMesaRadvDriver`)
- `vulkan_msaa_single_sample_storage = true` (`IsMesaRadvDriver`)
- `spirv_ps_relaxed_precision = 2` (`IsMesaRadvDriver`)
- `spirv_ps_relaxed_math = 0` (guarda explícita contra artefato azul EAGL)
- `alu_round_toward_zero = false`
- `spirv_vs_relaxed_math = 1`
- `spirv_texture_implicit_lod = true`
- `shm_unwatch_decay_frames = 8`
- **Rejeitados:** `spirv_ps_relaxed_math=9` (pia/varanda azuis), `submit_on_primary_buffer_end=false` (`shared_memory` barriers `0,6 → 23,3/fr`, reopens `10,8 → 31,2/fr`), `vulkan_mid_frame_submission_draws=0` (piorou splits).

---

## 2026-12-28 — Resident Evil: Revelations (`43430833`) & Perfil de Engine MT Framework (`[ENG-MTF]`)

### 1. Diagnóstico Inicial (RADV `radv-xclipse-t27-02e4e41.zip`, 720p nativo)
- **CPU vs GPU (`simpleperf --app com.xeniaxclipse.emu`):** 99% GPU-bound (apenas `5,01 B cpu-cycles:u` em 6 s nos 8 núcleos; símbolo de topo `__aarch64_cas2_acq` em `1,30%`; sem spin-wait D3D).
- **Por que gastava tanta GPU no baseline RADV (`bench/re_rev/radv_bd/`):**
  - **Title (`PRESS START`, `draws=90`, 56 passes):** `24,9 FPS`, `GPU 100,0% @ 1300 MHz (58–61 °C)`, `gpu_exec = 37,70 ms`, `resolves = 21,24 ms/fr` (`30× 1280×720 k_8_8_8_8 = 16,83 ms/fr` + `9× 640×360 = 1,32 ms/fr` + `3× depth = 2,09 ms/fr`) e `texcopy k_8 = 1,70 ms/fr` + `texcopy RGBA32F = 0,12 ms/fr`.
  - **Queen Zenobia Deck (`draws=487`, 90 passes):** `GPU 99,8% @ 1300 MHz (66–70 °C)`, `gpu_exec = 16,00 ms`, `resolves = 11,89 ms/fr` (`10× 1280×720 k_8_8_8_8 = 6,50 ms/fr`, `5× 640×360 = 0,82 ms/fr`, `1× k_2_10_10_10 = 0,68 ms/fr`, `3× depth 1280×720 = 2,04 ms/fr`, `1× depth 1024×1024 = 1,16 ms/fr`), `passes = 18,50 ms/fr` (`24× 1280×720 = 15,70 ms/fr`).
  - **Causa do `1× NOT DIRECT 1280×720` (`0,95 ms` no Title, `0,00 ms` no Deck):** `VkDirectRectType` (`reason L4043`) — aliasing real de depth `kD24S8` sobre color no EDRAM; mantido no fallback seguro.

### 2. Otimizações Implementadas em C++ (Globais + Engine `[ENG-MTF]`)
1. **Bite 1 — Direct `load_to_image` para `k_8` (8bpb) e `RGBA32F` (128bpb)** (commit `817fd54c8`):
   - `texture_load_8bpb_image.cs.slang`, `texture_load_8bpb.xesli`, `vulkan_texture_cache.cc`.
   - Eliminou `texcopy k_8` (`1,70 → 0,00 ms/fr`) e `texcopy RGBA32F` (`0,12 → 0,00 ms/fr`) com `VK_FORMAT_R8_UINT` (`shaderStorageImageExtendedFormats`) e `VK_FORMAT_R32G32B32A32_UINT`.
2. **Bite 3A / 3B / 3C — `vkCmdCopyImage` direto + Swizzle R↔B em Hardware + Promoção DCC Frame-0**:
   - `in_pass_resolve_logic.h` (`SwapRedBlueHostSwizzle`, `CanDirectResolveCopyImageApplySwappedRB`, `CanUseDirectResolveCopyImage`), `vulkan_texture_cache.{h,cc}`, `vulkan_render_target_cache.{h,cc}`.
   - Cvars: `vulkan_direct_host_resolve_copy_image` (prop `debug.xendroid.resolve_copy_image`) e `vulkan_direct_host_resolve_dcc_textures` (prop `debug.xendroid.resolve_dcc_textures`).
   - Resolves 1× color contíguos (`texture-only`) copiam via **`vkCmdCopyImage`** sem compute dispatch, sem 3 descritores transientes e sem `shared_memory.Use(kComputeWrite)`.
   - Quando `copy_dest_swap == 1` (D3D9 `A8R8G8B8`, caso dos `10×` resolves `1280×720` no Deck e `30×` no Title!), copia os bytes brutos via `vkCmdCopyImage` e delega o swap R↔B ao `VkImageView` (`VkComponentMapping` custo zero em RDNA2, sincronizado em `UpdateTextureBindingsImpl` e `RequestSwapTexture`).
   - Texturas `>= 512 px` (`1280×720`, `640×360`) elegíveis são promovidas como `resolve_dest_copy_only` **sem `VK_IMAGE_USAGE_STORAGE_BIT`** e ficam em `VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL`, preservando **hardware DCC RDNA2** de ponta a ponta desde o Frame 1 (`VkPromoteDccCopy` = 9 superfícies `1280×720`/`640×360` no Frame 1!).
3. **Bite 4 — VRS em Hardware para Passes 1× 3D (`vulkan_shading_rate_1x_3d`)**:
   - `thermal_vrs_controller.h` (`Is1xDrawEligibleFor3dVrs`), `vulkan_command_processor.cc` (prop `debug.xendroid.shading_rate_1x_3d`).
   - Permite VRS `2×1` (`vulkan_shading_rate=1`) exclusivamente em draws 3D 1× com `z_enable`, `color_write_mask != 0`, sem `kRectangleList`, sem `writes_depth`, sem `kills_pixels` e sem `memexport` — mantendo 100% da UI, HUD, minimapa e post-FX em `1×1`.
4. **Bite 5 — Otimizações CPU Globais no RenderTargetCache**:
   - `render_target_cache.{h,cc}`: fast-path de cache hit em `last_update_used_render_targets_` (inicializado em `{}` e limpo em `DestroyAllRenderTargets`/`ClearCache`) antes de `unordered_map::find`.
   - `vulkan_render_target_cache.{h,cc}`: `probe_transfers_` reutilizável como membro (zero alocações de 5 `std::vector` por atualização).
5. **Perfil Dedicado por Engine com Código Único (`engine_detect.h` + `game_quirks.cc`)**:
   - Códigos únicos por engine (`GameEngineCode`): `ENG-SRC`, `ENG-UE3`, `ENG-MTF`, `ENG-XNA`, `ENG-UNI`, `ENG-CRY`, `ENG-RAGE`.
   - Probe VFS O(1) `GAME:\nativeXenon` + assinaturas `.rdata` (`MT Framework`, `MtPropertyList`, `MtSerializer`, `MtDti`) + `kMtFrameworkTitles[]`.
   - Correção em `ApplyDeferredHostQuirks()` para aplicar quirks condicionados a host (`IsMesaRadvDriver`) também para engines autodetectadas (`profile.engine == detected_engine`), não só listas estáticas de Title ID.
   - Novo teste C++20 ASan/UBSan: `tools/test_resolve_copy_and_vrs.sh` (`ALL PASSED`) + `tools/test_engine_detect.sh` atualizado (`ALL PASSED`).

### 3. A/B Controlado de Câmera Estática — Queen Zenobia Deck (`draws=485..498`, `breakdown=true`, 720p, RADV `02e4e41`)

| Arm (`bench/re_rev/bite3c_true_dcc_ab/`) | Config | FPS | GPU % & Clock | Temp | `gpu_exec` | `resolves` | `1280×720 k_8_8_8_8` (10×) | `640×360` (5×) | `k_2_10_10_10` (1×) | `1280×720 passes` (24×) |
|---|---|---:|---|---:|---:|---:|---:|---:|---:|---:|
| **Baseline RADV** (`radv_bd`) | Padrão RADV | ~29,5 | **99,8% @ 1300 MHz** | 68 °C | 16,00 ms | 11,89 ms | 6,50 ms | 0,82 ms | 0,68 ms | 15,70 ms |
| **`D0`** | `texonly` (compute) | 29,76 | 94,1% @ 1300 MHz | 62 °C | 13,80 ms | 8,32 ms | 4,44 ms | 0,55 ms | 0,45 ms | 14,51 ms |
| **`D2`** | **`+ copy_image + DCC Frame-0`** | **29,85** | **88,9% @ 1300 MHz** | 62 °C | **12,80 ms** | **6,98 ms** (`-41%` vs base) | **3,39 ms** (`-48%`) | **0,35 ms** (`-57%`) | **0,26 ms** (`-62%`) | 14,87 ms |
| **`D3`** | **`+ VRS 2×1 1x 3D`** | 29,55 | **78,8% @ 1152 MHz** (`-26%` ciclos vs `D2`!) | **57 °C** | **11,80 ms** | 7,40 ms* | 3,47 ms* | 0,36 ms* | 0,26 ms* | **12,31 ms** (mesmo @ 1152 MHz!) |
| **`D4`** | `+ VRS 2×2 1x 3D` | 29,60 | 86,5% @ 1025 MHz | 56 °C | 11,50 ms | 7,59 ms* | 3,49 ms* | 0,37 ms* | 0,27 ms* | 11,39 ms |
| **`D5`** | **Retorno a `D2` (VRS OFF)** | **29,88** | **87,7% @ 1300 MHz** | 64 °C | **13,00 ms** | **6,81 ms** | **3,30 ms** | **0,34 ms** | **0,25 ms** | 14,88 ms |

*\*Em `D3`/`D4` a GPU reduziu o clock automaticamente de `1300 → 1152/1025 MHz` por sobra de folga.*

### 4. Tabela de Custo GPU — RE Revelations (Queen Zenobia Deck, Antes vs Depois + Dificuldade 0–10)

| Componente GPU | Baseline RADV (`1300 MHz`) | Final `[ENG-MTF]` + VRS `2×1` (`1152 MHz`) | Dificuldade (0–10) | Status |
|---|---:|---:|---:|---|
| Passes `1280×720` (24p, 370d — 3D + pós-FX) | 15,70 ms | **12,31 ms** (~10,9 ms eq. @ 1300) | **4** | **Otimizado** (`VRS 2×1 1x 3D` + DCC) |
| Resolve color `1280×720 k_8_8_8_8` (10×, `swap=1`) | 6,50 ms | **3,30 ms** @ 1300 (`3,47` @ 1152) | **5** | **Resolvido (`-49%`)** (`vkCmdCopyImage` R↔B + DCC) |
| Resolve depth `1280×720 kD24FS8` (3×) | 2,04 ms | **1,64 ms** @ 1300 (`1,88` @ 1152) | **2** | **Resolvido (`-20%`)** (`texture_only`) |
| Resolve depth `1024×1024 kD24FS8` (1× shadow) | 1,16 ms | **0,68 ms** @ 1300 (`0,76` @ 1152) | **2** | **Resolvido (`-41%`)** (`texture_only`) |
| EDRAM xfer `1040×1024` (shadow alias) | 0,84 ms | 0,73 ms | **7** | Alias real de EDRAM |
| Resolve color `640×360 k_8_8_8_8` (5×, `swap=1`) | 0,82 ms | **0,34 ms** @ 1300 (`0,36` @ 1152) | **3** | **Resolvido (`-59%`)** (`vkCmdCopyImage` + DCC) |
| Pass `640×368` (2p, 4d) | 0,69 ms | 0,73 ms | **6** | Pós-FX fullscreen (`kRectangleList`) |
| Resolve color `1280×720 k_2_10_10_10` (1×) | 0,68 ms | **0,25 ms** @ 1300 (`0,26` @ 1152) | **2** | **Resolvido (`-63%`)** (`vkCmdCopyImage` + DCC) |
| Passes menores (`160×128`, `80×128`, `1040×1024`, `320×192`) | 1,27 ms | 1,35 ms | **5** | Sombras + bloom/exposure |
| Resolves pequenos (`8×8`..`320×184`) | 0,61 ms | 0,56 ms | **4** | Custo residual baixo |
| Texloads + Texcopy (`k_8`, `RGBA32F`, `k_8_8_8_8`) | 0,51 ms (Title `3,3 ms`) | **0,36 ms (`texcopy = 0,00 ms`)** | **2** | **Resolvido** (`load_to_image` 8bpb/128bpb) |

### 5. Benchmark Final Limpo (`breakdown=false`, sem config temporária, out-of-the-box)
- **Title (`PRESS START`, `bench/re_rev/final_clean/01_re_title`):** **`30,0 FPS` travados** (`+5,1 FPS` vs `24,9 FPS` baseline), `GPU 91,5% @ 1300 MHz`, `53–57 °C`. Olho âmbar e raios azuis 100% fiéis.
- **Queen Zenobia Deck parado (20 s, `02_re_deck_static`):** **`30,0 FPS` travados**, **`GPU 86,7% @ 1025–1152 MHz`**, **`51–56 °C` (média `54,2 °C`, `-14 °C` vs baseline!)**.
- **Queen Zenobia Deck andando + câmera (15 s, `03_re_deck_walking`):** **`30,0 FPS` travados**, **`GPU 83,1% @ 960–1152 MHz`**, **`52–58 °C` (média `55,0 °C`)**.
- **Regressão Gears of War 1 (`4D5307D5`, `04_gow1_regression`):** `[ENG-UE3]` detectado via `.rdata:UnrealEngine3`, menu 3D limpo a `GPU 56% @ 1152 MHz / 55 °C`, zero crashes/regressões.

### 6. Quirks Promovidos & Rejeitados (`game_quirks.cc`)
- **Layer 2 — Engine `[ENG-MTF]` (`kMtFrameworkEngineQuirks`, auto-aplicado via `GAME:\nativeXenon` / `.rdata` / `kMtFrameworkTitles`):**
  `spirv_vs_relaxed_math=1`, `spirv_texture_implicit_lod=true`, `spirv_ps_relaxed_math=0`, `vulkan_direct_host_resolve_texture_only=true`, `vulkan_direct_host_resolve_color_texture_only=true`, `vulkan_direct_host_resolve_copy_image=true`, `vulkan_direct_host_resolve_dcc_textures=true` (últimos 4 condicionados a `IsMesaRadvDriver`).
- **Layer 3 — `0x43430833` (Resident Evil: Revelations):** `vulkan_shading_rate=1`, `vulkan_shading_rate_1x_3d=true` (`IsMesaRadvDriver`).
- **Rejeitados:** `spirv_ps_relaxed_math=9` (`+0,36 ms/fr` regressão em `1280×720`), `spirv_ps_relaxed_precision=2` (neutro — RE Revelations é limitado por banda/fillrate, não ALU), `readback_resolve="none"` (mantido `"uma"` para segurança dos ~111 KB/fr de readbacks CPU).


---

## 2026-12-28 — Borderlands GOTY (`545407E7`, `[ENG-UE3]`) — Fyrestone 720p (Galaxy A55 / Xclipse 530 RADV `02e4e41`)

### 1. Diagnóstico Inicial & Causa-Raiz
- **Baseline (Modo Log ON, Fyrestone gameplay):** ~`20–24 FPS`, `GPU 89–98% @ 1300 MHz (71–74 °C)`, `draws=5.612/fr`, `submissions=19,9/fr`, `rp_begins=82`, `431 BeginQuery`, `104 CopyQueryPoolResults`, `31` UMA readbacks 0 KB, freeze intermitente em `XThread0013/14 (F8000090)` sob `guest_scheduler=true` (`5/5` freezes vs `0` freezes em soaks de 60 s / 99 s com `guest_scheduler=false`).
- **Arm 12 (`arm12_diag_xray`, 60 s, `+1.735 frames`, 0 freeze):** provou que a GPU já opera em **`~25–27 ms/fr` fora do Modo Log (`62–81% @ 59–62 °C`)**, mas `XThread8FE0EE40` (`RenderingThread`, CPU 3) queimava **99% de um Cortex-A78** até no Menu 3D (`GPU Commands = 22%`) porque `a64_park_spin_backoff=false` desativava `SpinBackoffParkThunk` nos polls estacionados pelo `MemoryPollParkPass` (`82C25D1C` e `82F2A544`), derrubando `c4-7` de `2750 → 2208 MHz` (`27,1 FPS @ 2750–2496 MHz → 24,1 FPS @ 2208 MHz`).

### 2. Otimizações & Correções Implementadas (C++ + Hierarquia 4 Camadas)
1. **Big-Core Pinning sob `guest_scheduler=false` (`xthread.cc`):** fixa threads guest de CPUs `0..3` nos big cores `c4-7` (Cortex-A78) usando `active_cpu()`. Validado no Arm 6: `c4-7` travado em `2750 MHz`, `+2,35 FPS` (`24,15 → 26,50 FPS` com Modo Log ON), `GPU Commands draw` `19,2 → 16,6 ms/fr (-2,6 ms)`.
2. **Loop-Invariance no `MemoryPollParkPass` (`memory_poll_park_logic.h`, `memory_poll_park_pass.cc`, `tools/test_memory_poll_park.sh`):** rastreia `STORE_CONTEXT`/`LOAD_CONTEXT` dentro do bloco do loop e rejeita loads cujo endereço deriva de registrador mutado no próprio loop. Eliminou stall de 140 s no boot mantendo apenas os 2 polls reais de endereço fixo (`82C25D1C` em `82C25CC0` e `82F2A544` em `82F2A498`); boot voltou a `23–26 s`.
3. **Hardware `vkCmdCopyImage` + HTILE para Depth Resolves 1× `kD24S8 ↔ k_24_8` (`vulkan_direct_host_resolve_depth_copy_image`):**
   - `in_pass_resolve_logic.h` (`DoDepthResolveAndTextureFormatsMatch`, `CanUseDirectResolveDepthCopyImage`), `vulkan_texture_cache.{h,cc}`, `vulkan_render_target_cache.cc`, `vulkan_command_processor.cc`, `tools/test_resolve_copy_and_vrs.sh`.
   - Checagem de features de `VK_FORMAT_D32_SFLOAT_S8_UINT` ajustada para `SAMPLED_IMAGE | TRANSFER_DST (0x8001)` (RADV Xclipse reporta `0x1C601`, sem `FILTER_LINEAR_BIT`) + amostragem point forçada em `GetSamplerParameters` para `k_24_8`.
   - Restrição estrita a `kD24S8 ↔ k_24_8` (Arm 9 mostrou que copiar `kD24FS8` cru removia a neblina distante atrás de `WELCOME` porque `resolve_host_depth.xesli:397` multiplica `kD24FS8` por `2.0f`; Arm 10/11/12 confirmaram 100% pixel-perfect com neblina + sombras intactas).
   - Ganho medido em hardware: `1440×480 kD24S8` **`2,79 → 1,84 ms/fr (-34%)`**, `passes` `19,28 → 18,19 ms/fr`, GPU caiu de **`89% @ 71–74 °C` → `62,8–81,5% @ 59–62 °C` (`-10 °C`!)**.
4. **Hardware `vkCmdBlitImage` para 7e3 `B10G11R11 → RGBA16F` (`CanUseDirectResolveBlit7e3ToRgba16F`):** implementado com swizzle R↔B em hardware e guarda `!copy_dest_exp_bias` (Borderlands usa `exp_bias = -3` no HDR 720p, portanto preservado corretamente no compute resolve).
5. **`SpinBackoffParkState` (`spin_backoff_park_logic.h`, `a64_seq_memory.cc`, `tools/test_spin_backoff_park.sh`):**
   - Corrige o bug de `kGapNs = 200 µs` que causava `NanoSleep` falso entre draws UE3 sob `guest_scheduler=false`: passa `site_id` (`func_addr`) em `x1`, mede gap pós-retorno (`<= 20 µs` via `RecordWake()`), mantém spin barato (`< 5 µs`) por 23 iterações e escalona `30 µs → 100 µs` em esperas contínuas reais.
   - Permite reativar `a64_park_spin_backoff=true` em Borderlands (removendo o override `false` da Layer 3).
6. **Watchdog de Stall no Modo Log (`command_processor.{h,cc}`, `pm4_command_processor_implement.h`):** `DumpGpuStallDiagnostics` registra estado do ring (`rptr`/`wptr`/`wb_val`/`held_signals`) e `lr`/`sp`/`ctr`/`r3`/`r4` + 24 palavras PPC das threads guest em qualquer `Stall` ou `WAIT_REG_MEM` `>= 5 s` (somente com `log_gpu_frame_time_breakdown=true`).
7. **Hierarquia Formal 4 Camadas (`game_quirks.cc`):**
   - **Layer 2 (`[ENG-UE3]` `kUnrealEngine3Quirks`):** consolidado com `alu_round_toward_zero=false`, `spirv_vs_relaxed_math=1`, `spirv_texture_implicit_lod=true`, `shm_unwatch_decay_frames=8`, `spirv_ps_relaxed_precision=2`, `vulkan_shading_rate=1`, `vulkan_direct_host_resolve_copy_image=true`, **`vulkan_direct_host_resolve_depth_copy_image=true`** e `vulkan_direct_host_resolve_dcc_textures=true` (últimos 5 sob `IsMesaRadvDriver`).
   - **Layer 3 (`0x545407E7` Borderlands):** deduplicado; mantém apenas os overrides específicos do título (`guest_scheduler=false`, `occlusion_query="fake"`, `readback_resolve="none"`, `submit_on_primary_buffer_end=false`, `vulkan_drained_submission_draws=0`, `resolve_check_number_format=false`, `spirv_ps_relaxed_math=9`, `render_target_7e3_as_r11g11b10=true`, `vulkan_shading_rate_1x_3d=true`, `vulkan_direct_host_resolve_texture_only=true`, `vulkan_direct_host_resolve_color_texture_only=true`).

### 3. Tabela de Custo GPU — Borderlands Fyrestone (Arm 12, Modo Log ON = `297 WriteTimestamp/fr`, 720p RADV) + Dificuldade (0–10)

| Componente GPU | Baseline (Arm 0/6) | Arm 12 (`kD24S8` HTILE, Modo Log ON) | Dificuldade (0–10) | Status / Nota |
|---|---:|---:|---:|---|
| Passes `1280×720` (23–25p, ~3.900–4.060d) | ~14,50 ms | **13,83–13,91 ms** (~11,5–12,5 ms s/ breakdown) | **5** | VRS `2×1` 1× 3D + FP16 selective + `relaxed_math=9` |
| Resolve color `1280×720 7e3_AS_16` (2×, `exp_bias=-3`) | 2,05 ms | **1,97–2,02 ms** | **7** | `exp_bias=-3` exige escala HDR no compute resolve |
| Resolve depth `1440×480 kD24S8` (6×, sombras) | 2,79 ms | **1,84–1,91 ms (`-32%` a `-34%`)** | **4** | **Otimizado** (`vkCmdCopyImage` + HTILE `[ENG-UE3]`) |
| Resolve depth `1280×720 kD24FS8` (3×, cena) | 1,92 ms | **1,88–1,91 ms** | **8** | `kD24FS8` usa escala `2.0f` no shader (não copiável cru) |
| Passes `1440×480` (6p, 645–671d, shadow maps) | 1,75 ms | **1,55–1,56 ms** | **5** | HTILE preservado |
| Passes `640×368` (9p, 18d + xfer 0,43 ms) | 1,92 ms | **1,87–1,91 ms** | **6** | Pós-FX bloom/DOF + `resolve_check_number_format=false` |
| Passes `400×192` (3p, 5d + xfer 0,10 ms) | 1,55 ms | **1,55–1,56 ms** | **6** | Pós-FX bloom/adapt |
| Resolve depth `800×800 kD24S8` (3×, sombra) | 1,35 ms | **1,18–1,19 ms** | **4** | **Otimizado** (`vkCmdCopyImage` + HTILE `[ENG-UE3]`) |
| Resolve color `1280×720 k_2_10_10_10_FLOAT` (1×) | 1,05 ms | **0,99–1,02 ms** | **7** | Lido como `k_2_10_10_10` UNORM (`15CC0000`, `texload 0,49 ms`) |
| Resolve color `1280×720 k_8_8_8_8` (3×) | 1,25 ms | **0,91–0,93 ms** | **3** | **Otimizado** (`vkCmdCopyImage` + DCC `[ENG-UE3]`) |
| Resolve color `640×360 k_16_16_FLOAT` (5×) | 0,88 ms | **0,73–0,76 ms** | **3** | **Otimizado** (`resolve_check_number_format=false` + DCC) |
| Passes `800×800` (1p, 307d) + `320×256` (20p) | 1,05 ms | **1,03 ms** | **5** | Sombras + luzes pequenas |
| `texload k_2_10_10_10` (`15CC0000` serve-miss) | 0,51 ms | **0,49–0,51 ms** | **7** | Alias `2_10_10_10_FLOAT → UNORM` |
| **Total GPU (com Modo Log `297 WriteTimestamp`)** | **~33,5+ ms (`89% @ 74 °C`)** | **~31,4 ms (~27 ms s/ Modo Log, `62–81% @ 60 °C`)** | — | **Folga p/ 30 FPS na GPU (soak limpo validado abaixo)** |

### 4. Validação Final Out-of-the-Box (`breakdown=false`, sem config temporária, APK commit `9d0782afb`)
- **Borderlands Fyrestone soak limpo 83 s (`bench/borderlands_diag/arm_final_clean_75s`, `f:1605..3720`, `+2.115 frames`):**
  - **0 freezes**, Layer 2 `[ENG-UE3]` + `vulkan_direct_host_resolve_depth_copy_image=true` + `a64_park_spin_backoff=true` (`SpinBackoffParkState`) ativos out-of-the-box.
  - **Média:** `24,13 FPS` (`+2.000 frames / 82,9 s`), **`GPU 76,0% @ 1025–1152 MHz`** (redução automática de clock pela sobra de GPU), **`57–60 °C` (`-13 °C` vs baseline `71–74 °C`)**.
  - **Visual (`fyrestone_start.png`, `fyrestone_end.png`):** 100% limpo (neblina distante atrás de `WELCOME`, neon HDR, outlines cel-shaded, Claptrap, sombras e HUD intactos).
- **Regressão Gears of War 1 (`4D5307D5`, `bench/borderlands_diag/gow1_regression`):**
  - `[ENG-UE3]` detectado (`.rdata:UnrealEngine3`), `vulkan_direct_host_resolve_depth_copy_image` aplicado via Layer 2, `SpinPark 8222F460` estacionando `75–85%` de CPU, **`29,5 FPS` cravados** no menu 3D, visual limpo e `4D5307D5.config.toml` preservado.

