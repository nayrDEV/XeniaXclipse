# Xclipse Bench Console (`tools/xclipse.lua`)

Console Lua de arquivo único para controlar o Galaxy A55 via ADB, automatizar o
GOW1 e medir GPU sem ficar alternando comandos manuais.

## Requisitos

- Lua 5.4+ (`lua` ou `luajit`) no host.
- `adb` em `/home/nayorauraxx/Android/Sdk/platform-tools/adb`.
- Galaxy A55 conectado (`RXCXB05B1FZ` por padrão).

Variáveis de ambiente opcionais: `ADB`, `SERIAL`, `XCLIPSE_ROOT`,
`XCLIPSE_BENCH_DIR`.

## Comandos principais

```bash
# Estado do aparelho, GPU, config e props ativas
tools/xclipse.lua status

# Amostrar GPU e telemetria do jogo
tools/xclipse.lua gpu --seconds 10
tools/xclipse.lua watch --seconds 30

# Abrir o jogo (driver zip RADV v1.9.5 por padrão; "system" = driver Samsung)
tools/xclipse.lua run --driver /sdcard/game/radv-xclipse-27.0.0-devel-1fb017b.zip

# Autoplay: menu -> dificuldade -> cutscene -> cela -> corredor
tools/xclipse.lua auto --goal corridor

# Parar no início do gameplay, sem andar
tools/xclipse.lua auto --goal cell

# A/B ao vivo de uma prop (por exemplo, o filtro de ownership)
tools/xclipse.lua ab --prop resolve_owned_rects --seconds 20

# Benchmark limpo (config backup/restore, screenshots, xe.log, análise)
tools/xclipse.lua bench fase --seconds 24 --vrs 0 --breakdown --resolve-diag

# Analisar um xe.log já salvo
tools/xclipse.lua analyze bench/ALGO/xe.log --top 15
tools/xclipse.lua resolve bench/ALGO/xe.log

# Controles avulsos
tools/xclipse.lua pad 'A:220' --ms 220
tools/xclipse.lua pad 'LY=-1000:9000'
tools/xclipse.lua padscript tools/pad/gow1_menu.pad
tools/xclipse.lua shot nome
tools/xclipse.lua logs --out /tmp/xclipse_logs
```

## Autoplay (GOW1)

`auto` empurra `tools/pad/gow1_menu.pad`, que navega o menu por swaps (não por
wall-clock) e para quando o jogo carrega o primeiro checkpoint
(`XDROID-PAD checkpoint-reset`). O jogo **reinicia pad scripts em checkpoints**;
por isso o console espera esse reset e só então manda os impulsos de caminhada
via `debug.xendroid.pad`, que não pertencem à thread do script.

O caminho validado (12/12/2026):

- `PRESS START` → menu principal → Campaign → Single Player → Casual;
- cutscene inicial real (~55 s, não pulável) até a cela;
- 3 pulsos de `LY=-1` (9 s cada) até o pátio/corredor aberto.

Marcos no `xe.log`: `XDROID-PAD start`, `XDROID-PAD wait-done`,
`XDROID-PAD checkpoint-reset`.

## Config e per-game

Os quirks do GOW1 são aplicados como *config de jogo* e vencem o TOML global.
Para A/B de cvars que também são quirks, o `bench` grava
`config/4D5307D5.config.toml` e restaura no final. `auto`/`ab` não mudam config;
use props ao vivo (`debug.xendroid.*`) quando o cvar for lido por resolve/draw.

## Higiene

`bench` e `recover` restauram o config global + per-game e limpam todas as props
`debug.xendroid.*` / `debug.radv_*`. Se o host for interrompido no meio:

```bash
tools/xclipse.lua recover
```
