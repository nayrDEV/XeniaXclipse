# GOW1 (`4D5307D5`) — custos de GPU medidos no A55 / Xclipse 530

Fonte: `xe.log` com `log_gpu_frame_time_breakdown=true` e
`log_gpu_frame_time_breakdown_passes=true`, RADV v1.9.5, VRS 1x1, gameplay
(cela/corredor). Runs: `phaseA1_breakdown_v195` (30 s, 28,0 FPS) e
`phaseA1c_rects` (6 s, 25,8 FPS). O baseline `pbb1_dcc_audit` (~20–22,9 FPS)
aparece como referência “antes”.

> **Aviso de medição:** os timestamps de breakdown adicionam esperas de idle e
> inflam os valores. A soma de passes + resolves + misc (52,8 ms) é maior que o
> frame real (33–38 ms). A tabela serve para **ranking relativo**, não para somar
> como se fosse o frame final. O FPS sem timestamps foi 26,9–30 em cenas leves.

## 1. Nível de frame

| Run | FPS | Frame | GPU exec | Resolves somados | Passes somados | Draws/fr | Passes/fr |
|---|---:|---:|---:|---:|---:|---:|---:|
| `pbb1_dcc_audit` (antes) | ~20–22,9 | ~39–48 ms | 12,5 ms | 21,67 ms | 28,69 ms | 1772 | 38 |
| `phaseA1_breakdown_v195` | 28,0 | 33–35 ms | 5,50 ms | 14,87 ms | 22,05 ms | 4282 | 36 |
| `phaseA1c_rects` | 25,8 | 35–38 ms | 6,00 ms | 18,08 ms | 27,33 ms | 4918 | 34 |
| `last_played_xe` (cela, R2SS) | ~30 (cap) | — | 9,50 ms | 16,14 ms | 19,71 ms | 2564 | 29 |
| `gow_courtyard_xe` 5000–5480 (transição) | — | — | 9,20 ms | 11,02 ms | 18,26 ms | 1603 | 35 |
| `gow_courtyard_xe` 6000–7502 (pátio/helicóptero, R2SS) | 29,9 | 34,4 ms | 9,50 ms | 9,94 ms | 20,05 ms | 3426 | 27 |

O “GPU exec” é a média por submission (há ~3 submissions/frame), não o custo
total do frame.

A run `last_played_xe` é a sessão jogada no aparelho com R2SS ativo e
`resolve_texture_only=false`: 29 passes, 2564 draws, resolves somados 16,14 ms,
dos quais **5,29 ms ainda são N/D**. Top: `7e3→16F` 1,60 ms, `8_8_8_8` direct
1,50 ms, `1280x512 2x` 1,45 ms, `7e3` N/D 1,30 ms, `AS10` N/D 1,04 ms,
`8_8_8_8` N/D 0,98 ms. O A/B do texture-only não chegou a rodar nessa sessão
porque o emulador foi fechado antes.

A run `gow_courtyard_xe` é o pátio depois da cela (helicóptero em diante), com
R2SS ativo: **29,9 FPS (cap 30), 34,4 ms, GPU 100% @1300 MHz, 74 °C**. Passes:
`1280x720` 9,02 ms (11,1 passes, 1208 draws), `1280x512` 7,67 ms (4,2 passes,
2202 draws). Resolves somados **9,94 ms**, N/D **3,06 ms**. O pátio está bem
melhor que a cela; o gargalo restante é o cell/corredor e os N/D de
`1280x720`. O `VkFrameSync` do pátio mostra **replay de CPU 16,3 ms/frame**
(3426 draws, 27 passes) — perto do limite do cap de 30 FPS; a cela tinha
replay ~1,5–2 ms. Isso entra no plano como gargalo de tradução/CPU.

## 2. Passes de renderização (ms/fr, breakdown ligado)

| Passe | ms/fr | Passes/fr | Draws/fr | Dificuldade (1–5) | Observação |
|---|---:|---:|---:|---:|---|
| `1280x720` | **9,69–15,90** | 12–19 | 1511–1720 | **3** | Cena color principal; VRS/pass merge/overdraw. |
| `1280x512` 2x MSAA | **8,90–12,13** | 5–6 | 2746–3170 | **4** | Alvo 2x MSAA; R2SS/resolve nativo pode cortar. |
| `400x192` | 1,41–1,76 | 3 | 5–6 | 2 | Pós-processamento pequeno. |
| `1280x1440` | 1,05–1,15 | 5 | 5 | 2 | Provável bloom/DOF vertical. |
| `880x864` | 0,47–0,57 | 3 | 17–92 | 3 | Shadow/atlas; depth copies. |
| `xfer 1280x720` | 0,27–0,33 | 1 | 0 | 1 | Cópia EDRAM; já há skip de tiles. |
| `xfer 400x192` | 0,07 | 1 | 0 | 1 | Pequena. |
| `1280x360` | 0,06 | 1 | 1 | 2 | Pequena. |
| `880x432` | 0,04 | 0,1–1 | 0 | 2 | Pequena. |
| `xfer 1280x512` | 0,03–0,04 | 2 | 0 | 1 | Pequena. |

## 3. Resolves (ms/fr, breakdown ligado)

`direct` = resolve direto no compute; `N/D` = caiu no caminho EDRAM dump +
copy. A coluna de dificuldade é para **reduzir esse custo**, não para corrigir
o jogo.

| Resolve | ms/fr | /fr | Dificuldade | Observação |
|---|---:|---:|---:|---|
| `1280x720 k_2_10_10_10_FLOAT_AS_16_16_16_16` direct | **1,37–3,34** | 2 | **2** | 7e3→16F; variância entre cenas/compilação. |
| `1280x512 k_2_10_10_10_FLOAT` 2x direct | **1,51–1,81** | 1 | **3** | Color 2x MSAA; R2SS pode reduzir. |
| `1280x720 k_8_8_8_8` direct | **1,28–1,50** | 2 | **2** | Já é direto; banda de destino. |
| `1280x720 k_2_10_10_10_FLOAT` 1x **N/D** | **0,51–1,21** | 1 | **3** | Ownership/format mismatch. |
| `1280x720 k_2_10_10_10_AS_10_10_10_10` 1x **N/D** | **1,05–1,31** | 1 | **3** | Fonte AS vs RT 7e3; diagnóstico feito. |
| `1280x720 k_8_8_8_8` 1x **N/D** | **0,38–0,89** | 1 | **3** | Tiles de depth/color aliasados. |
| `1280x720 k_16_16` direct | 0,76–0,83 | 1 | 2 | Já é direto. |
| `1280x512 kD24FS8` 2x depth+clear direct | 0,72–0,82 | 1 | **4** | MSAA depth 2x; resolve de depth nativo. |
| `448x448 kD24S8` 1x **N/D** | 0,45–0,67 | 2–3 | **3** | Shadow/ownership. |
| `1280x208 k_2_10_10_10_FLOAT` 2x color+clear | 0,63–0,73 | 1 | **3** | 2x MSAA. |
| `1280x720 k_16_16` 1x **N/D** | 0,52–0,84 | 0,6–1 | **3** | Ownership. |
| `864x864 kD24S8` direct | 0,42–0,49 | 0,4–1 | 3 | Shadow depth. |
| `864x672 / 864x832 / 864x448 kD24S8` **N/D** | 0,30–0,55 | 0,4–0,5 | **3–4** | Shadow depth; cópia 1x. |
| `1280x720 k_16_16` direct (outro formato) | 0,41 | 0,5 | 2 | Já direto. |
| `328x184 k_16_16_16_16_FLOAT` direct | 0,30–0,35 | 3 | 2 | Pequeno. |
| `1280x208 kD24FS8` 2x depth+clear | 0,30 | 1 | **4** | MSAA depth. |
| `1280x720 k_2_10_10_10` direct | 0,41 | 0,5 | 2 | Já direto. |
| total resolves | **14,87–18,08** | 17–79 tipos | **3** | 5,8–6,8 ms são N/D. |

## 4. Texturas, transfers e queries (ms/fr)

| Item | ms/fr | Dificuldade | Observação |
|---|---:|---:|---|
| `texload k_24_8` | **1,19–1,24** | 2–3 | Upload de depth; promoção/resolve-to-texture. |
| `texload k_16_16_16_16_FLOAT` | 0,43–0,90 | 2 | Upload de HDR. |
| `texcopy k_2_10_10_10` | 1,17 | 2 | Cópia CPU/GPU; `texture_load_to_image` já ajuda. |
| `texload k_2_10_10_10` | 0,46–0,58 | 2 | Idem. |
| `texcopy k_16_16` | 0,48 | 2 | Idem. |
| `texload k_16_16` | 0,40 | 2 | Idem. |
| `VkXfer` (EDRAM) | 1,1–1,3 | 2 | 14 transfers/fr, ~9500 tiles; skip de overwritten já ativo. |
| Occlusion queries + `CopyQueryPoolResults` | ~5,9 (baseline) | **1 (feito)** | Quirk `occlusion_query="fake"` elimina. |
| UMA readbacks | ~0 (quirk) | **1 (feito)** | `readback_resolve="none"`. |
| `VkFrameSync` replay (CPU) | 1,5–2,0 | 3 | Tradução/replay; CPU, não GPU. |
| `VkSubmitWorker` replay | 1,5–2,0 | 3 | Sobreposição CPU/GPU. |
| Compilação de pipelines (stutter) | picos de 10–100 ms | 2 | Cache/precompile; não é custo fixo. |

## 5. Prioridade de ataque

1. **Resolves N/D** (~5,8–6,8 ms): ownership/format. Trabalho iniciado
   (`VkDirectRefused`, `owned_rects`). Dificuldade 3.
2. **Passe 1280x512 2x MSAA** (~8,9–12,1 ms): R2SS/resolve nativo para 2x.
   Dificuldade 4.
3. **Passe 1280x720** (~9,7–15,9 ms): VRS, merge de passes, overdraw.
   Dificuldade 3.
4. **Resolve 7e3→16F** (1,4–3,3 ms): variante de formato/direct host.
   Dificuldade 2.
5. **Texture loads/copies** (~2–5 ms): promoção para resolve-to-texture.
   Dificuldade 2–3.
6. **Depth/shadow copies** (~1–2 ms): texture-only/zero-copy.
   Dificuldade 4.
7. **Transfers EDRAM** (~1,1–1,3 ms): skip de overwritten já ativo; resto é
   arquitetural. Dificuldade 2–3.
8. **CPU replay** (~1,5–2 ms): depois da GPU. Dificuldade 3.

## 6. Escala de dificuldade

- **1** = config/quirk/flag, sem risco visual.
- **2** = ajuste pequeno em C++/shader, baixo risco, A/B simples.
- **3** = lógica de render target/tradução, exige A/B visual e logs.
- **4** = MSAA/depth/tile, risco médio-alto, precisa validação em várias cenas.
- **5** = driver/hardware/API nova, fora do controle do emulador.
