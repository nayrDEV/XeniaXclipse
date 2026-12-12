# Plano de Otimização GPU 720p Nativo — XeniaXclipse (Xclipse 530 / RADV)

Objetivo: maximizar FPS, folga térmica e eficiência de banda em **720p nativo (`1280×720`)** na Samsung Xclipse 530 (Galaxy A55 / Exynos 1480 / RADV v1.9.5), testando **uma otimização por vez**, com **cooldown térmico** entre execuções pesadas (esperar GPU ≤ 52 °C antes de cada run de bancada) e **validação visual obrigatória por screenshot** antes de promover qualquer mudança.

> Escopo: **100% GPU**. CPU Replay / JIT ficam para a próxima fase (`docs/CPU_OPTIMIZATION_ROADMAP.md`).
> Dívida visual conhecida (sombras duras na cutscene do Dom) permanece congelada até o fechamento desta fase.

---

## Regras de bancada (protocolo científico)

1. **Uma variável por vez:** cada otimização nasce atrás de cvar/prop desligada por padrão e só é promovida após A/B na **mesma cena estática** (`off → on → off2`) ou run pareada com `xe.log` + screenshots.
2. **Critério de aprovação:**
   - Zero regressão visual (verificada via inspeção direta dos screenshots `off.png` vs `on.png`).
   - Ganho mensurável em `ms/fr` (breakdown), `gpu_busy`, clock/temperatura ou FPS limpo.
   - Zero erros/regressões nos testes host (`test_xclipse_hal.sh`, `test_render_scale.sh`) e unitários Kotlin (`:app:testDebugUnitTest`).
3. **Saúde térmica do aparelho:** aguardar resfriamento da GPU para **≤ 52 °C** entre benchmarks pesados (evitando contaminação térmica e estresse prolongado da bateria).
4. **Higiene final:** restaurar `xenia-canary.config.toml` limpo (720p nativo, `render_scale_075x=false`, RADV v1.9.5), limpar todas as `debug.*` props e encerrar o app.

---

## Etapas do plano

### Etapa 1 — Fechar A/B das 3 otimizações de banda EDRAM em 720p (GOW1 `4D5307D5`)
Já compiladas no APK atual; validar uma a uma na mesma cena 3D (com `breakdown` para medir `resolves`, `non-direct` e `texload` + screenshots):
1. **`vulkan_direct_host_resolve_format_alias`** (bit-exato com `SOURCE_PACK_FORMAT_OVERRIDE`): eliminar N/D `7e3 ↔ AS10` (`~2,2 ms`) + `texload 16F/2_10_10_10` (`~1,5 ms`).
2. **`vulkan_direct_host_resolve_depth_owned_rects`**: trazer shadow maps `448×448` / `864×672` / `864×832` para direct-host + `texture_only`, eliminando N/D (`~1,3 ms`) + `texload k_24_8` (`~0,8–1,2 ms`).
3. **`vulkan_direct_host_resolve_color_texture_only`**: pular escritas mortas na RAM guest em resolves diretos de cor já promovidos (`readback_resolve="none"`).
- **Saída:** promover no quirk do GOW1 apenas as que provarem ganho real e visual idêntico.

### Etapa 2 — Investigar os últimos `NOT DIRECT` de cor no `base 720` (`k_8_8_8_8` e `k_16_16`)
- Inspecionar logs de `VkDirectRectType` / `VkDirectRefused` após a Etapa 1.
- Verificar se as tiles `kD24S8` misturadas em `base 720` são parciais/padding ou totais (`0` tiles de cor) — só otimizar se for 100% seguro para iluminação/tonemapping.

### Etapa 3 — **Wave32 (`VK_EXT_subgroup_size_control`)** na Xclipse 530 (RDNA2)
- O RADV na Xclipse 530 anuncia `subgroupSize=64`, `minSubgroupSize=32`, `subgroupSizeControl=true`.
- Implementar suporte limpo e opcional (cvar + runtime/boot prop) para exigir `requiredSubgroupSize = 32` via `VkPipelineShaderStageRequiredSubgroupSizeCreateInfo`:
  - **3a:** Compute resolves (`VulkanRenderTargetCache`, workgroups `8×8`).
  - **3b:** Pixel shaders do jogo (`VulkanPipelineCache`, pipelines gráficos / GPL).
- Medir A/B controlado em 720p (passes + resolves + FPS + temp). Manter ligado apenas onde houver ganho real.

### Etapa 4 — **RADV NGG Primitive Culling (`RADV_PERFTEST=nggc`)** em 720p
- A/B controlado no pátio do GOW1 (~3.400 draws) entre `radv_nggc = 0` e `radv_nggc = 1` (verificando ganho de geometria/passes e ausência de artefatos de culling).

### Etapa 5 — **FP16 (`RelaxedPrecision`) seletivo em Pixel Shaders** (RDNA2 2× packed ALU)
- Analisar a arquitetura do `SpirvShaderTranslator` para decorar com `spv::DecorationRelaxedPrecision` apenas ALUs/temporários seguros de cor/iluminação em pixel shaders (preservando FP32 estrito em posições, coordenadas de textura/UVs, derivadas, depth e empacotamentos inteiros), protegido por cvar dedicado + sufixo próprio de cache de pipelines.
- Validar rigorosamente em A/B visual + medição de `1280×720` e `1280×512` passes! Só manter se o visual for limpo e o ganho real.

### Etapa 6 — Validação de **R2SS corrigido** e otimização no **NFS Most Wanted (`454107D9`)**
- Validar na pista (Quick Race) o R2SS agora 100% conforme a spec Vulkan (`DeferredCommandBuffer` preservando `pNext` + `VK_IMAGE_CREATE_MULTISAMPLED_RENDER_TO_SINGLE_SAMPLED_BIT_EXT`).
- Medir breakdown e checar quais otimizações seguras (ex.: `occlusion_query="fake"`, `vulkan_skip_unused_stencil_resolve`, `vulkan_direct_host_resolve_texture_only`, `vulkan_tight_render_area`) aliviam os `88,9 passes` em `1280×256` e `1600×1600 depth` sem regressão visual.

### Etapa 7 — Benchmark final limpo (sem breakdown), documentação e entrega
- Rodar benchmark final **limpo (sem breakdown)** em 720p nativo no GOW1 comparando baseline vs final otimizado.
- Atualizar `docs/GPU_OPTIMIZATION_LOG.md`, `docs/RENDER_SCALE_075X.md` e `docs/CODEBASE_MAP.md`.
- Compilar e instalar Release APK final, rodar todos os testes, fazer commits organizados no git e deixar o aparelho limpo e frio.
