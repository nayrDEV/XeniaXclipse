# Lista de Compatibilidade — XeniaXclipse

Todas as notas e medições abaixo foram obtidas em hardware real no **Samsung Galaxy A55 5G** (**Exynos 1480** `s5e8845` • **GPU AMD Xclipse 530 / Mesa RADV**) em **720p nativo** (`draw_resolution_scale = 1`, `render_scale_075x = false`), out-of-the-box com a **Hierarquia Automática de 4 Camadas** (`4 > 3 > 2 > 1`).

## Critérios de Avaliação

- **Performance (`0–10`):** proximidade do alvo nativo de FPS do jogo, estabilidade de frame time e margem térmica/GPU em 720p nativo.
- **Suporte (`0–5`):** confiabilidade de boot/saves, ausência de crashes/deadlocks, fidelidade visual (sombras, pós-FX, HUD, texto) e funcionamento out-of-the-box sem ajustes manuais.

---

## Jogos Testados no Galaxy A55 (720p Nativo)

| Jogo | Title ID | Engine (Camada 2) | Performance | Suporte | FPS Medido | GPU / Temp | Notas & Status |
|---|---|---|---:|---:|---:|---:|---|
| **Resident Evil: Revelations** | `43430833` | MT Framework (`[ENG-MTF]`) | **9.5 / 10** | **4.8 / 5** | **30.0 travados** (título, deck parado e andando) | `83–87% @ 960–1152 MHz` • `54–55 °C` | Out-of-the-box perfeito. `vkCmdCopyImage` R↔B + DCC Frame-0 + VRS `2×1` 1× 3D (`-14 °C`, resolves `-41%`). |
| **Gears of War 1** | `4D5307D5` | Unreal Engine 3 (`[ENG-UE3]`) | **9.0 / 10** | **4.5 / 5** | **29.54 avg** Ato 1 / **30.65** menu (cap 30) | `82–90% @ 1300 MHz` • `62–67 °C` | Patch oficial `Black Shading Fix` embutido ativo por padrão, `SpinPark 8222F460` (`-39,2%` ciclos CPU), `+42,9%` vs Xendroid+. |
| **Mini Ninjas** | `534307E4` | Glacier Engine (`[ENG-GLC]`) | **9.5 / 10** | **4.5 / 5** | **29.5–30.0 travados** (Casa do Hiro e Vila Ninja externa andando, cap 30) | `60–89% @ 648–864 MHz` • `45–52 °C` | `[ENG-GLC]` autodetectado; casa andando `17–23 → 29,5–30,0 FPS` (até `4.683` draws), vila externa `29,5–29,7 FPS` (`20,41 ms/fr @ ~700 MHz`). Fix spinlock XAudio2 (`apu_pump_topup=false`, crashes `4/5 → 0/5`), `framerate_limit=30` (elimina softlock da varanda), `Little mask=48` + `SpinPark 82429858` + `msaa1x` + depth HTILE. (Residual raro: stall upstream D3D9 `lr=82429860` em 1/4 boots.) |
| **Portal: Still Alive** (GOD) | `58410960` | Source Engine (`[ENG-SRC]`) | **9.0 / 10** | **4.5 / 5** | **29.9 HUD** Câmara 00 (`24.96 avg` c/ loading) | `73% @ 648 MHz` • `52 °C` | Boot GOD→Menu 3D `1/6 → 5/5 (100%)` com quirk XAudio/reserved-ops; portais, HDR 7e3 e texto VGUI limpos. |
| **Borderlands GOTY** | `545407E7` | Unreal Engine 3 (`[ENG-UE3]`) | **8.5 / 10** | **4.5 / 5** | **28.33 avg** Fyrestone (picos **28.60**, `p50=28,8–29,5 ms`) | `85.7% @ 1300 MHz` • `61–65 °C` | Deadlock `F8000090` eliminado (`0` freezes em soaks longos), A64 FPCR FTZ + `IndirectionJumpHelper` (`L1i -16,5%`) + `kD24S8` HTILE + VRS `2×2` (`-10 °C`). Visual cel-shaded 100% limpo. |
| **NFS: Most Wanted (2005)** | `454107D9` | EA Render (Layer 3) | **7.5 / 10** | **4.5 / 5** | **32.95 avg** corrida (picos `35.5`, garagem `51.3`, menu `60.0`) | `100% @ 1300 MHz` • `66–71 °C` | Garagem `6–8 → 51,3 FPS` (`msaa_single_sample`), `-64,6%` quebras de pass SHM, `SpinPark 825A5D18` (`-70,5%` ciclos CPU). Alvo original é 60 FPS, limitado pela banda da Xclipse 530 em corrida aberta. |
| **The Sims 3** | `454108E2` | EAGL / Sims3 (Layer 3) | **6.5 / 10** | **4.0 / 5** | **60.0** mapa / **30.0** casa / **18.6** vizinhança | `75% @ 648 MHz` • `56 °C` | `BC1–BC5` direto na imagem + `shm_coalesce_stop_at_texture_watch` (`VkPassEndBarriers: textures 67,2 → 0,0/fr`). Vizinhança zoom-out segue CPU-bound; miniaturas de lote pretas são comportamento base. |

---

## Perfis Automáticos de Engine (Camada 2 — Detecção Padrão)

Por padrão, qualquer jogo sem configuração manual passa pela detecção automática no boot (`engine_detect.h` + `QuirkLayerPrecedence` **`4 > 3 > 2 > 1`**):

| Código | Engine | Detecção Automática (`.xex` / VFS / `.rdata`) | Cobertura |
|---|---|---|---|
| **`ENG-UE3`** | Unreal Engine 3 | `GAME:\Engine\Config\BaseEngine.ini`, `Xbox360TOC.txt`, `UnrealEngine3`, `CookedXenon`, `FSceneRenderer` | A64 FPCR FTZ, VMX estimates, LoopPromo 12b/10r, `vkCmdCopyImage` color + `kD24S8` depth HTILE, DCC Frame-0, FP16 PS, VRS `2×1` MSAA |
| **`ENG-MTF`** | Capcom MT Framework | `GAME:\nativeXenon`, `MT Framework`, `MtPropertyList`, `MtSerializer`, `MtDti` | Texture-only color/depth, `vkCmdCopyImage` R↔B em hardware, DCC Frame-0, `spirv_ps_relaxed_math=0` |
| **`ENG-GLC`** | IO Interactive Glacier Engine (1 & 2) | `GAME:\XBox2_Def.str`, `GAME:\scenes\AllLevels`, `GAME:\runtime\common`, `GAME:\Scenes\HitmanBloodMoney`, `ZRenderDevice`, `ZResourceManager`, `ZRenderManager`, `ZHM5MainCamera` | Pronto p/ **Hitman** (Blood Money, Absolution, HD Pack), **Kane & Lynch 1/2** e **Mini Ninjas**: `a64_native_reserved_ops=false`, `apu_pump_topup=false`, `apu_adaptive_queue=false`, `shm_unwatch_decay_frames=8`, `msaa_single_sample`, FP16 PS, VRS `2×1`, depth `texture_only` + `depth_copy_image` (preserva 4-bandas `swapped-rb`) |
| **`ENG-SRC`** | Valve Source Engine | `tier0_360.dll`, `vstdlib_360.dll`, `shaderapidx9_360.dll`, `AppChooser_360.dll` | `readback_resolve="fast"` (VGUI), `occlusion_query="fast"`, proteção de `7e3`, MSAA e A2C contra presets agressivos |
| **`ENG-XNA`** | Microsoft XNA Framework | `XNAGSFW`, `XNAFX`, `Microsoft.Xna.Framework` | Proteção de compatibilidade (`7e3`, PS exato, MSAA nativo) |
| **`ENG-UNI`** | Unity | `UnityPlayer`, `UnityEngine.CoreModule`, `UnityEngine.dll` | `spirv_vs_relaxed_math=1`, `spirv_texture_implicit_lod=true` |
| **`ENG-CRY`** | CryEngine | `CryRenderD3D9`, `CrySystem.dll`, `CryEngine` | `alu_round_toward_zero=false`, `spirv_vs_relaxed_math=1`, `spirv_texture_implicit_lod=true` |
| **`ENG-RAGE`** | Rockstar RAGE | `rage::grcDevice`, `grcTextureXenon`, `rage::phInst` | `spirv_vs_relaxed_math=1`, `spirv_texture_implicit_lod=true` |
