# Plano de Otimização GPU 720p Nativo — XeniaXclipse (Xclipse 530 / RADV)

Objetivo: maximizar FPS, folga térmica e eficiência de banda em **720p nativo (`1280×720`)** na Samsung Xclipse 530 (Galaxy A55 / Exynos 1480 / RADV v1.9.5), testando **uma otimização por vez**, com **cooldown térmico** entre execuções pesadas (esperar GPU ≤ 52 °C antes de cada run de bancada) e **validação visual obrigatória por screenshot** antes de promover qualquer mudança.

> Escopo: **100% GPU**. CPU Replay / JIT ficam para a próxima fase (`docs/CPU_OPTIMIZATION_ROADMAP.md`).
> Dívida visual das sombras do GOW1 (cutscene inicial do Dom): **RESOLVIDA** em 2026-12-13 (bundle de 503 patches embutido no `xenia-patcher` + `Black Shading Fix` habilitado por padrão para `0x4D5307D5`, eliminando 100% os polígonos pretos e reduzindo GPU/temp para `85,2% @ 1152 MHz` / `62–66 °C` a `30,0 FPS`).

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

## Status das etapas (concluído em 2026-12-13)

### Etapa 1 — Fechar A/B das 3 otimizações de banda EDRAM em 720p (GOW1 `4D5307D5`) — **CONCLUÍDA (commit `d248d55d6`)**
Todas validadas uma a uma em A/B controlado na mesma cena estática com inspeção visual por screenshot:
1. **`vulkan_direct_host_resolve_format_alias`** (bit-exato com `SOURCE_PACK_FORMAT_OVERRIDE`): **APROVADA** (`-2,67 ms/fr` resolves + texload; visual idêntico). Promovida globalmente em `kHostExactDefaults` (RADV).
2. **`vulkan_direct_host_resolve_depth_owned_rects`**: **APROVADA** (`-1,16 ms/fr`; visual idêntico). Promovida globalmente em `kHostExactDefaults` (RADV).
3. **`vulkan_direct_host_resolve_color_texture_only`**: **APROVADA** (`-1,43 ms/fr` em jogos com `readback_resolve="none"`; visual idêntico). Promovida no quirk do GOW1 (`4D5307D5`).
- **Ganho combinado na Etapa 1:** **`-4,6 ms/fr`** em resolves/texload em 720p nativo.

### Etapa 2 — Investigar os últimos `NOT DIRECT` de cor no `base 720` (`k_8_8_8_8` e `k_16_16`) — **CONCLUÍDA**
- Auditados `VkDirectRectType` / `VkDirectRefused`; tiles misturadas de cor/depth em `base 720` no GOW1 foram mantidas no caminho conservador para preservar iluminação/tonemapping.
- No Portal: Still Alive (`58410960`), `vulkan_direct_host_resolve_gamma_alias` eliminou os `2,61 ms` de `NOT DIRECT` `k_8_8_8_8_GAMMA → k_8_8_8_8`, mas nos testes de boot causou regressão de estabilidade no `f:0000451` (`0/2` com ON vs `8/8` com OFF) — **mantido OFF** por segurança.

### Etapa 3 — **Wave32 (`VK_EXT_subgroup_size_control`)** na Xclipse 530 (RDNA2) — **CONCLUÍDA (commit `d248d55d6`, mantido OFF)**
- Implementado suporte opcional conforme a spec Vulkan (`vulkan_resolve_wave32`, `vulkan_fragment_wave32`), mas A/B na Xclipse 530 não trouxe ganho líquido sobre Wave64 em 720p; mantido `false` por padrão.

### Etapa 4 — **RADV NGG Primitive Culling (`RADV_PERFTEST=nggc`)** em 720p — **CONCLUÍDA (commit `dcf2488f3`, mantido OFF)**
- A/B controlado no GOW1 mostrou regressão de desempenho/estabilidade na Xclipse 530; removido do preset `xclipse_max_fps` (`radv_nggc = -1`).

### Etapa 5 — **FP16 (`RelaxedPrecision`) seletivo em Pixel Shaders** (RDNA2 2× packed ALU) — **CONCLUÍDA (commit `dcf2488f3`)**
- Implementado `spirv_ps_relaxed_precision=2` dataflow-guarded em `SpirvShaderTranslator` (preserva FP32 em UVs, `vPos`, depth, derivadas e comparações; testado por `tools/test_ps_precision.sh`).
- **Resultado A/B no GOW1:** passe `1280×512` `-5,2%`, `gpu_busy` `100% → 94,5% @ 1300 MHz`, visual 100% idêntico. Promovido em GOW1 (`4D5307D5`) e NFS MW (`454107D9`).

### Etapa 6 — **Otimizações Globais RADV + Correção do NFS Most Wanted (`454107D9`)** — **CONCLUÍDA (commit `417afe07c`)**
- Descoberta crítica: na Xclipse 530 (RDNA2 IMR), `VK_EXT_multisampled_render_to_single_sampled` (R2SS) é **emulado por software pelo RADV por render pass**, causando `+127 ms` de replay CPU e `+51 ms` de GPU no NFS MW!
- Substituído no NFS MW por `vulkan_msaa_single_sample_storage=true` + `vulkan_direct_host_resolve_texture_only=true` + `spirv_ps_relaxed_precision=2`:
  - Garagem 3D: **`6–8 → 48,6–51,3 FPS`** (`passes 54,7 → 8,7 ms`, `replay 137 → 9 ms`).
  - **Corrida na pista (Quick Race, 720p limpo):** **`31,10 FPS`** (`GPU 80,8% @ 1118 MHz`, zero artefatos).
- Promovidos 9 defaults matematicamente exatos para **todos** os títulos em Mesa RADV via `kHostExactDefaults[]` em `game_quirks.cc`.

### Etapas B, C e D (CPU/SHM + Teclado 360 + Portal GOD & Perfis por Engine) — **CONCLUÍDAS (`bbff232d5`, `79a7fdc9d`, `77558bec9`)**
- **CPU Big/Little + SHM Hoisting (`bbff232d5`):** todos os 6 `Guest CPU 0..5` nos 4 Cortex-A78 (`Guest I/O` nos Cortex-A55) + `shm_hoist_unused_in_submission=true` (`-64,6%` quebras de render pass no NFS MW).
- **Diálogos nativos Xbox 360 (`79a7fdc9d`):** teclado virtual Material 3 (`XamShowKeyboardUI`), MessageBox e Disc Swap.
- **Portal: Still Alive (`58410960`) + Perfil Source Engine (`77558bec9`):** texto PT-BR e 3D perfeitos (`readback_resolve="fast"`, reset de flags agressivas UE3), startup GOD estável (`8/8` com `a64_native_reserved_ops=false` + `apu_pump_topup=false` + folga pós-callback em `audio_system.cc`), rodando a **29,9–30,0 FPS** em 720p nativo (`GPU 72–76% @ 648–750 MHz`, `52–55 °C`).

### Etapa 7 — Benchmark final limpo (sem breakdown), documentação e entrega — **CONCLUÍDA**
- **Portal: Still Alive (GOD, Câmara 00, 720p limpo):** `29,9 FPS` cravados (`p50=27,4–31,1 ms`, `GPU 72–76% @ 648–750 MHz`, `51–56 °C`, visual/texto PT-BR perfeitos — `bench/20261213_082604_final_portal_god_720p_clean/`).
- **NFS Most Wanted (Quick Race na pista, 720p limpo):** `31,10 FPS` (`GPU 80,8% @ 1118 MHz`, `65–73 °C`, visual limpo — `bench/20261213_082829_final_nfs_mw_720p_clean/`).
- **Gears of War 1 (Act 1 salão/corredor in-game, 720p limpo):** `30,0 FPS` cravados no salão iluminado (`ZeroFGLatencyBatch`: 3 janelas seguidas de 5 s `f:4062..4513` = `30,0–30,1 FPS`, `p50=25,8–28,4 ms`, `GPU avg 90,3% @ 1300/1300 MHz` sem throttle, `70–74 °C` — `bench/20261213_085113_final_gow1_720p_clean/`).
