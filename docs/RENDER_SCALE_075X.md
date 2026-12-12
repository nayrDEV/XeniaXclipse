# Render Scale 0,75x — 960×540 no XeniaXclipse

Status: **projeto/documentação; não implementado no runtime ainda**.  
Objetivo: permitir alternar entre **720p nativo (1x)** e **960×540 (0,75x)**,
com 720p como default e fallback automático.

---

## 1. Por que 960×540 e não “2/3 exato”

720p = 921.600 pixels. 2/3 = 614.400 pixels. Em 16:9 exato isso é
~1045×588, que não é resolução inteira. As opções próximas:

| Resolução | Pixels | % de 720p | Escala linear | Tile EDRAM 80×16 |
|---|---:|---:|---:|---|
| 1280×720 | 921.600 | 100% | 1,00 | 80×16 |
| 1120×630 | 705.600 | 76,6% | 0,875 | 70×14 ✅ |
| 1024×576 | 589.824 | 64,0% | 0,80 | 64×12,8 ❌ |
| **960×540** | **518.400** | **56,25%** | **0,75** | **60×12 ✅** |
| 640×360 | 230.400 | 25,0% | 0,50 | 40×8 ✅ |

**960×540** é o downscale “limpo”: a tile de 80×16 vira 60×12, ambos
inteiros. 1024×576 é mais perto de 2/3 em pixels, mas quebra a altura da tile
(12,8), o que contamina o alinhamento de EDRAM/resolve.

---

## 2. Situação atual do core

O Xenia só escala **para cima**:

- `draw_resolution_scale_x/y` são inteiros `1..3`;
- `TextureCache::GetConfigDrawResolutionScale` faz `max(1, cvar)`;
- `GetKeyScaleX/Y` retorna `scale_native ? 1 : draw_resolution_scale_x()`;
- os shaders, resolves e buffers escalados assumem `>= 1`.

Não existe caminho de downscale. Um “960×540” hoje só poderia ser feito
renderizando 720p e reduzindo no presenter — o que **não economiza GPU**, pois
os passes/resolves continuam 720p. Não é o que queremos.

---

## 3. Arquitetura proposta

Separar três conceitos que hoje são o mesmo `draw_resolution_scale`:

1. **Guest resolution** — sempre 1280×720 (o jogo acha que é 720p).
2. **Host render resolution** — 960×540 quando o modo 0,75x está ligado.
3. **Resolve/output resolution** — a memória guest continua 1280×720; o
   resolve precisa **upscalar** 960×540 → 1280×720.

Representação racional:

```cpp
struct RenderScale {
  uint32_t numerator = 1;    // 3 no modo 0,75x
  uint32_t denominator = 1;  // 4 no modo 0,75x
  bool IsOne() const { return numerator == denominator; }
  uint32_t Apply(uint32_t guest_pixels) const {
    return guest_pixels * numerator / denominator;
  }
};
```

Config:

- `render_scale_075` (bool, default `false`) ou enum
  `render_scale = 1x | 0.75x`;
- exposto em `SettingSpec` como **“Resolução interna 960×540 (0,75x)”**,
  `restartRequired = true`, `default 720p`;
- fallback: se qualquer estágio não suportar, volta para 1x no boot e loga
  `VkRenderScale: 0.75x indisponível, usando 720p`.

---

## 4. Onde o código precisa mudar

### 4.1 Alocação de render targets

`emulator-core/src/main/cpp/xenia/src/xenia/gpu/vulkan/vulkan_render_target_cache.cc`:

- `CreateRenderTargetBackingResources`:
  - hoje: `image_create_info.extent.width = key.GetWidth() * GetKeyScaleX(key);`
  - novo: aplicar `RenderScale` (3/4) na largura/altura.
- `GetKeyScaleX/Y`: trocar o retorno inteiro por escala racional (ou manter
  inteiro para upscale e adicionar `GetKeyDownscale`).
- `Framebuffer::host_extent`: 960×540.
- `GetMaxRenderTargetHeight` / alturas de tiling: precisam considerar 540.
- `ComputeRtTileHeightPixels`: tile Y = 12 no modo 0,75x.

### 4.2 Viewport e shaders

`spirv_shader_translator` / `dxbc_shader_translator`:

- posição de tela: o guest pensa em 720p; o host renderiza 540p. Toda leitura
  de `vPos`/`gl_FragCoord` precisa multiplicar por `denominator/numerator`
  (4/3) para voltar ao espaço guest.
- texcoord de texturas guest: **não** muda (continuam 720p).
- texturas que são o próprio render target (feedback): precisam de coordenada
  host (0,75x), como no caminho de upscale atual.
- depth/alpha-to-coverage: a taxa de cobertura é por pixel host; validar.

### 4.3 Resolve (o ponto mais delicado)

Hoje o resolve copia o host RT para a memória guest no mesmo tamanho. Com
960×540, o destino guest é 1280×720; o resolve precisa **upscalar**.

Caminho proposto:

1. Caminho rápido: compute resolve lê 960×540 e escreve 1280×720 com
   amostragem bilinear/point (definir filtro; point preserva texels, bilinear
   suaviza).
2. Reutilizar o shader de resolve atual com uma constante de escala
   `source_scale = 3/4`; o dispatch é no tamanho guest (720p), mas o fetch
   converte para o host.
3. Se o destino for uma textura promovida (resolve-to-texture), a textura
   guest também é 720p; o store precisa upscalar.
4. MSAA/R2SS: o render target 540p 2x/4x é ainda menor; validar resolve de
   depth/stencil e `vulkan_msaa_single_sample_storage`.
5. Resolve-to-texture serve: a textura guest 720p não pode ser servida
   diretamente de uma imagem 540p sem um view/upscale; manter fallback para o
   caminho staged nesse caso.

### 4.4 Texture cache

`vulkan_texture_cache.cc` / `texture_cache.cc`:

- `GetConfigDrawResolutionScale` aceita `0.75` (ou o enum) e não faz clamp
  para 1.
- `draw_resolution_scale_x_divisor` (MagicDiv) precisa representar 4/3 para
  converter coordenadas host→guest.
- `GetScaledResolveBuffer`, `EnsureScaledResolveMemoryCommitted` e
  `GetCurrentScaledResolveBufferBaseOffset` são usados no caminho >1x; para
  <1x o guest buffer é 720p e o host 540p. O caminho mais seguro é **não**
  usar scaled resolve buffers no downscale na primeira versão; resolver
  direto para a memória guest com upscale.
- Texturas que são carregadas do guest e sampleadas não mudam (guest 720p).

### 4.5 Presenter

`ui/vulkan/vulkan_presenter.cc`:

- o swapchain continua no tamanho da janela (1080×2340 / 16:9);
- a imagem final 960×540 é upscalada no present (bilinear/FSR se houver);
- HUD/overlay Android continua na resolução nativa.

### 4.6 Config/UI

`app/src/main/java/com/xeniaxclipse/emu/config/SettingSpec.kt`:

- `ChoiceSpec` “Resolução interna” com:
  - `1x — 1280×720 (nativo)`
  - `0.75x — 960×540 (experimental)`
- `restartRequired = true`; `perGameAllowed = true`.
- Preset `xclipse_balanced` pode ganhar 0,75x opcional; `xclipse_max_fps`
  também, mas **não** default até A/B.

---

## 5. Fases de implementação

### Fase 0 — infraestrutura (sem renderizar diferente)
- Adicionar `RenderScale` e o cvar/enum, default 1x.
- Logar a escolha no boot; UI desabilitada até a fase 1.
- Testes unitários do `Apply` (720*3/4=540, 1280*3/4=960; tile 80×3/4=60,
  16×3/4=12).

### Fase 1 — alocação e viewport
- RTs 960×540, framebuffer/clear/viewport 960×540.
- Sem resolves corretos ainda: esperado imagem quebrada/preta; só validar que
  não crasha e que o tamanho é 960×540.
- Fallback para 1x se `vkCreateImage`/framebuffer falhar.

### Fase 2 — shaders de posição
- Corrigir `vPos`/`gl_FragCoord` (fator 4/3) e scissor/viewport.
- Testar cena simples (menu/cela) com resolução 960×540 e sem resolve; a
  imagem deve ficar correta, mas o output guest ainda não.

### Fase 3 — resolve upscale
- Implementar resolve 960×540 → 1280×720 (compute, point/bilinear).
- Validar depth/stencil e MSAA 2x/4x; R2SS.
- Aqui a imagem in-game começa a ficar correta.

### Fase 4 — texturas/feedback
- Resolver o caso de o jogo samplear o próprio RT; decidir entre view 540p
  com coordenada host ou upscale para uma textura 720p.
- Testar HUD, DOF, bloom, sombras, partículas.

### Fase 5 — A/B e presets
- Cela, corredor e courtyard: screenshots 720p vs 960×540.
- Medir `VkPassTime`, `VkResolveTime`, `VkMiscTime`, FPS, GPU%, temp.
- Só então expor o preset; default continua 720p.

---

## 6. Riscos e armadilhas

1. **Tile Y fracionário** — 0,75 é seguro; 0,8 não é. Não usar 1024×576 sem
   um plano para tile 12,8.
2. **Resolve upscale** — o caminho atual não tem upscale; é a parte mais
   cara de implementar e validar.
3. **Shaders que usam posição de tela** — DOF, bloom, motion blur, HUD;
   precisam do fator 4/3.
4. **Feedback de render target** — o jogo pode samplear o RT como textura;
   pode exigir view 540p e coordenadas host.
5. **MSAA/R2SS/depth** — o resolve de depth/stencil em 540p para 720p é
   delicado; validar separadamente.
6. **EDRAM/tiling bands** — `merge_tiling_bands`, `tight_render_area` e
   `depth_4x_as_1x` podem assumir 1x; desligar/validar no modo 0,75x.
7. **Texto/HUD** — a UI Android é nativa; o HUD do jogo (guest) renderiza em
   540p e sobe; pode borrar.
8. **CPU replay** — não muda; no courtyard (16,3 ms) o ganho de resolução
   pode não aparecer em FPS.

---

## 7. Ganho esperado

- Pixels: **−43,75%** (921.600 → 518.400).
- Em cena GPU-bound (cela, passes ~22–24 ms, GPU 100%): potencial de
  **20–40%** menos tempo de passes/resolves, dependendo de quanto é
  fill-rate/banda.
- Em cena CPU-bound (courtyard, replay ~16,3 ms): pouco ou nenhum ganho de
  FPS; deve reduzir GPU/temperatura.
- Visual: perda de nitidez/aliasing; 960×540 é 0,75x, não 0,5x — ainda é
  bem melhor que 640×360.

---

## 8. Critérios de aceite

1. Alternar 720p ↔ 960×540 na UI **sem crash** e com fallback para 720p.
2. Cena da cela e courtyard com imagem correta (sem esticada, sem HUD
   desalinhado, sem sombra quebrada).
3. `xe.log` mostrando RTs 960×540 e resolução guest 1280×720.
4. Ganho mensurável em GPU ms na cela; no courtyard, GPU/temp menores.
5. 720p continua default e intocado.

---

## 9. Status atual

- **Fase 0 concluída:** `xenia/gpu/render_scale.h` com `RenderScale` racional
  (`kRenderScale075 = 3/4`) e teste host `tools/test_render_scale.sh`
  (`render_scale_test: ALL PASSED`). Cobre 1280→960, 720→540, tile 80→60,
  16→12 e a conversão inversa.
- **Fase 1 concluída (experimental):** render targets e framebuffer 960×540
  quando `render_scale_075x=true`; fallback/default 720p. A opção já existe na
  UI com aviso de experimental. O resolve ainda não upscala.
- **Fase 2 concluída (experimental):** fator host→guest (4/3) passado ao
  `SpirvShaderTranslator`; `PsParamGen`/vPos e dithering
  alpha-to-coverage usam coordenadas guest. Cache de pipelines ganhou o
  sufixo `.rs075` para não reutilizar shaders de 720p.
- **Fase 3 pendente:** resolve upscale 960×540 → 1280×720. Ainda sem ela, a
  imagem in-game fica incorreta; não remover o aviso da UI.
- O caminho completo exige a fase 3; sem ela não existe imagem correta.

Este documento é o mapa de implementação. A próxima alteração é o resolve
upscale (fase 3), começando pelo color 1x e depois depth/MSAA/R2SS. Só pedir
teste no aparelho quando a fase 3 estiver renderizando a cena corretamente.
