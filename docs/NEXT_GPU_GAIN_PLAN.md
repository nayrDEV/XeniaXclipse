# Próximo ganho seguro de GPU — GOW1 / Xclipse 530

Base: `gow_courtyard_xe.log` (sessão jogada em 2026-12-12, R2SS ativo,
breakdown/passes ligados) + `last_played_xe.log` (cela). Os tempos de breakdown
são inflados pelos timestamps; use a tabela para **ranking**, não para somar
como frame final.

## 1. Uso de ms por cena

| Cena | FPS | Frame | GPU exec | Resolves | N/D | Passes | Draws | Passes/fr | Replay CPU |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Cela (`last_played_xe`) | ~30 cap | — | 9,50 | **16,14** | **5,29** | 19,71 | 2564 | 29 | ~1,5–2 ms |
| Transição 5000–5480 | — | — | 9,20 | 11,02 | 3,72 | 18,26 | 1603 | 35 | — |
| Pátio/helicóptero 6000–7502 | 29,9 | 34,4 | 9,50 | **9,94** | **3,06** | 20,05 | 3426 | 27 | **16,3 ms** |

O pátio está no cap de 30 FPS, mas o **replay de CPU 16,3 ms** está perto do
limite; a cela é o verdadeiro bloqueio de GPU (16,14 ms de resolves, 5,29 N/D).

## 1b. Última sessão segmentada (`gow_latest_xe.log`, janelas de 1000 frames)

| Frames | GPU exec | Resolves | N/D | Passes | 1280x720 | 1280x512 | Draws |
|---|---:|---:|---:|---:|---:|---:|---:|
| 0–999 | 4,50 | 4,10 | 0,03 | 2,76 | 1,17 | 0,39 | 2 |
| 1000–1999 (cutscene/cela) | 10,30 | 16,09 | 5,00 | 17,89 | 10,11 | 3,87 | 893 |
| 2000–2999 (cela jogável) | 5,10 | **13,28** | **3,67** | 22,46 | 9,17 | 9,70 | 5751 |
| 3000–3999 | 8,80 | 10,95 | 4,08 | 14,13 | 8,18 | 2,56 | 832 |
| 4000–4999 (pátio) | 8,10 | 10,36 | 3,84 | 15,83 | 7,58 | 4,77 | 1615 |
| 5000–5999 (pátio) | 9,40 | 10,54 | 3,63 | 16,81 | 7,98 | 5,36 | 1731 |
| 6000–6999 (pátio pesado) | 7,10 | 10,45 | 3,33 | 22,00 | 10,04 | 8,50 | 3926 |
| 7000–7999 | 5,60 | 10,22 | 3,09 | 22,44 | 10,30 | 8,67 | 4257 |
| 8000–8099 | 5,80 | 11,83 | 3,71 | 24,46 | 11,14 | 9,42 | 4255 |

A cela jogável caiu para 13,28 ms de resolves (3,67 N/D) contra 16,09/5,00
na cutscene/cela inicial — mas são conteúdos diferentes. O pátio fica em
~10,4 ms de resolves; os trechos 6000+ são mais pesados em passes
(22–24 ms), não em resolves. Isso explica a sensação de “melhorou na cela/
courtyard, piora em combate/área cheia”.

## 2. Top passes (ms/fr)

| Passe | Cela | Pátio | Dificuldade | Observação |
|---|---:|---:|---:|---|
| `1280x720` | 9,71 | 9,02 | 3 | Cena principal; 1200–1500 draws. |
| `1280x512` 2x MSAA | 6,22 | **7,67** | 4 | 2202 draws no pátio; alvo 2x. |
| `400x192` | 1,76 | 1,51 | 2 | Pós-processamento. |
| `1280x1440` | 1,19 | 1,07 | 2 | Bloom/DOF. |
| `880x864` | 0,34 | 0,34 | 3 | Shadow/atlas. |
| `xfer 1280x720` | 0,28 | 0,28 | 1 | Skip de tiles ativo. |

## 3. Top resolves (ms/fr)

| Resolve | Cela | Pátio | Dificuldade | Observação |
|---|---:|---:|---:|---|
| `1280x512 k_2_10_10_10_FLOAT` 2x direct | 1,45 | **1,41** | 3 | Maior color isolado; MSAA 2x. |
| `1280x720 k_2_10_10_10_FLOAT_AS_16F` direct | 1,60 | 1,32 | 2 | 7e3→16F; já direct. |
| `1280x720 k_8_8_8_8` direct | 1,50 | 1,23 | 2 | Banda de destino. |
| `1280x720 k_2_10_10_10_FLOAT` N/D | 1,30 | 1,02 | 3 | Formato/ownership. |
| `1280x720 AS10` N/D | 1,04 | 0,94 | 3 | Alias AS10↔7e3; fast alias rejeitado. |
| `1280x720 k_16_16` direct | 0,82 | 0,81 | 2 | Já direct. |
| `1280x720 k_8_8_8_8` N/D | 0,98 | 0,79 | 3 | Ownership color; não pular. |
| `1280x512 kD24FS8` 2x depth+clear direct | 0,77 | 0,72 | 4 | Depth MSAA. |
| `1280x208 k_2_10_10_10_FLOAT` 2x color+clear | 0,63 | 0,60 | 3 | 2x MSAA. |
| `864x672 kD24S8` N/D | 0,60 | 0,60 | 3–4 | Shadow/depth. |
| `1280x208 kD24FS8` 2x depth+clear | 0,30 | 0,31 | 4 | Depth MSAA. |
| `448x448 kD24S8` N/D | 0,67 | 0,22 | 3 | Shadow. |

## 4. Plano — próximo ganho seguro

Definição de “seguro”: não muda formato/cor por shader novo sem A/B, não pula
resolve color, e mantém screenshot da mesma cena antes/depois.

| # | Ação | Alvo | Potencial | Dificuldade | Risco | Status |
|---|---|---|---:|---:|---|---|
| 1 | **Texture-only para depth** | depth `1280x512 2x` 0,72, `1280x208 2x` 0,31, `448/864` 0,22–0,60 | **1,5–2,2 ms** | 2 | Baixo/médio | **Feito e promovido no quirk do GOW1**; A/B estável: 30 FPS nos dois, ON 1152 MHz/68 °C vs OFF 1300 MHz/74 °C, visual igual |
| 2 | **VRS 2x1 fixo desde o boot** | passes `1280x512/720` | ~1 FPS medido antes | 2 | Visual leve | Testado ao vivo; sem ganho claro no cap 30 (28,8→27,4→26,2); quirk já tinha VRS 1, não é o próximo lever |
| 3 | **Pré-promover destinos + direct store** | 7e3 1,32, 2x 1,41, 208 0,60, depth 0,72 | **2–4 ms** | 3–4 | Médio | **Próximo C++** |
| 4 | **Shader dedicado de alias AS10↔7e3** | N/D AS10 0,94 + 7e3 1,02 | **1,5–2 ms** | 3 | Médio | Fast alias rejeitado (corrompeu a imagem) |
| 5 | **Reduzir replay de CPU** | 16,3 ms no pátio | Pode destravar o cap 30 | 3–4 | Baixo visual | CPU; depois da GPU |
| 6 | **Passe 1280x512 2x** | 7,67 pátio / 6,22 cela | 2–4 ms | 4 | Alto | R2SS/2x/VRS |
| 7 | **Eliminar resolves mortos** | N/D restante | 0,5–1 ms | 3 | Médio | Precisa tracking de uso |
| 8 | **Ownership color skip** | N/D color 3,7–5,0 | 2–3 ms | 3 | **Alto (luz)** | Rejeitado por enquanto |

### Ordem prática

1. **Feito:** texture-only depth promovido no quirk do GOW1; A/B controlado na
   mesma cena mostrou 30 FPS nos dois, mas ON a 1152 MHz/68 °C contra
   1300 MHz/74 °C, sem diferença visual.
2. **Feito:** VRS 2x1 testado ao vivo; sem ganho claro no cap 30. O quirk do
   GOW1 já pede VRS 1; não vale insistir como próximo lever.
3. **Próximo:** pré-promoção do destino de resolve (textura antes do resolve)
   para permitir direct store + texture-only nos `1280x720`/`1280x512`.
4. Só então o shader dedicado de alias de formato.
5. Replay de CPU: perfilar `IssueDraw`/replay no pátio (16,3 ms) antes de
   prometer 60 FPS; o cap de 30 pode estar mascarando CPU.

## 5. O que NÃO fazer agora

- Não ligar `vulkan_direct_host_resolve_format_alias` (corrompeu a imagem).
- Não ligar `vulkan_direct_host_resolve_owned_rects` em color (pulou resolve de
  luz; sem ganho claro).
- Não mexer no artefato de sombra do personagem até fechar esses ganhos; ele
  está documentado como dívida visual.
