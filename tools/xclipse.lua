#!/usr/bin/env lua
-- Xclipse Bench Console
--
-- One-file Lua CLI that drives the Galaxy A55 over ADB:
--   * device / GPU / telemetry inspection
--   * GOW1 launch + deterministic menu navigation
--   * live pad impulses and swap-clocked .pad scripts
--   * config backup / edit / restore
--   * clean benchmark runs with screenshots, logcat and xe.log analysis
--
-- Usage: tools/xclipse.lua <command> [options]
-- Help:  tools/xclipse.lua help
--
-- Overrides (environment): XCLIPSE_ROOT, ADB, SERIAL, XCLIPSE_BENCH_DIR.

local ROOT = os.getenv("XCLIPSE_ROOT") or
    "/home/nayorauraxx/Desktop/XeniaXclipse"
local ADB = os.getenv("ADB") or
    "/home/nayorauraxx/Android/Sdk/platform-tools/adb"
local SERIAL = os.getenv("SERIAL") or "RXCXB05B1FZ"
local PKG = "com.xeniaxclipse.emu"
local ACTIVITY = PKG .. "/.ui.MainActivity"
local TITLE_ID = "4D5307D5"
local GAME = "/sdcard/game/XBOX 360/GoysOfWar1/default.xex"
local DEFAULT_DRIVER =
    "/sdcard/game/radv-xclipse-27.0.0-devel-1fb017b.zip"
local STORAGE =
    "/storage/emulated/0/Android/data/com.xeniaxclipse.emu/files/compose"
local CONFIG = STORAGE .. "/xenia-canary.config.toml"
local XE_LOG = STORAGE .. "/xe.log"
local GAME_CONFIG_DIR = STORAGE .. "/config"
local BENCH_DIR = os.getenv("XCLIPSE_BENCH_DIR") or (ROOT .. "/bench")
local EVENTS_LOG = BENCH_DIR .. "/events.log"

local PROPS = {
  "debug.radv_xclipse_perf",
  "debug.radv_xclipse_log",
  "debug.xendroid.live_bench",
  "debug.xendroid.pad",
  "debug.xendroid.pad_script",
  "debug.xendroid.pad_record",
  "debug.xendroid.shading_rate",
  "debug.xendroid.shading_rate_1x_3d",
  "debug.xendroid.draw_ceiling",
  "debug.xendroid.resolve_dest_diag",
  "debug.xendroid.resolve_4px",
  "debug.xendroid.defer_resolve_clears",
  "debug.xendroid.resolve_clear_in_guest_pass",
  "debug.xendroid.tight_render_area",
  "debug.xendroid.skip_texload",
  "debug.xendroid.texload_mode",
  "debug.xendroid.fence_collect",
  "debug.xendroid.gpu_probe",
  "debug.xendroid.edram_trace",
  "debug.xendroid.bench_mark",
  "debug.xendroid.resolve_format_alias",
  "debug.xendroid.resolve_owned_rects",
  "debug.xendroid.resolve_depth_owned_rects",
  "debug.xendroid.resolve_texture_only",
  "debug.xendroid.resolve_color_texture_only",
  "debug.xendroid.resolve_copy_image",
  "debug.xendroid.resolve_dcc_textures",
  "debug.xendroid.resolve_prepromote",
  "debug.xendroid.resolve_wave32",
  "debug.xendroid.fragment_wave32",
  "debug.xendroid.ps_relaxed_precision",
  "debug.xendroid.shm_stop_tex_coalesce",
  "debug.xendroid.submit_pbe",
  "debug.xendroid.a64_precise_load_clobber",
  "debug.xendroid.a64_ra_stats",
  "debug.xendroid.a64_perf_map",
  "debug.xendroid.a64_omit_branch_barrier",
  "debug.xendroid.a64_loop_promo",
  "debug.xendroid.a64_delay_collapse",
  "debug.xendroid.a64_peephole",
}

-- Keys of the verified GOW1 performance profile (final_xclipse_v195).
local PROFILE_GOW1 = {
  {"GPU", "render_target_path", '"performance"'},
  {"GPU", "readback_resolve", '"none"'},
  {"GPU", "occlusion_query", '"fake"'},
  {"GPU", "draw_resolution_scale_x", "1"},
  {"GPU", "draw_resolution_scale_y", "1"},
  {"GPU", "vulkan_shading_rate", "0"},
  {"GPU", "vulkan_auto_vrs_thermal", "false"},
  {"GPU", "msaa_4x_as_2x", "false"},
  {"GPU", "alpha_to_coverage_as_alpha_test", "false"},
  {"GPU", "alu_round_toward_zero", "false"},
  {"GPU", "spirv_ps_relaxed_math", "9"},
  {"GPU", "spirv_texture_implicit_lod", "true"},
  {"GPU", "spirv_structured_forward_jumps", "true"},
  {"GPU", "texture_partial_reload", "true"},
  {"GPU", "skip_overwritten_transfers_cutout", "true"},
  {"GPU", "transfer_cleared_sources_as_clears", "true"},
  {"GPU", "merge_tiling_bands", "false"},
  {"GPU", "vulkan_mid_frame_submission_draws", "1300"},
  {"GPU", "gpu_allow_invalid_fetch_constants", "true"},
  {"GPU", "log_gpu_frame_time_breakdown", "false"},
  {"Vulkan", "vulkan_async_skip_draws", "true"},
  {"Vulkan", "vulkan_graphics_pipeline_library", "true"},
  {"Vulkan", "vulkan_pipeline_creation_threads", "4"},
  {"Vulkan", "vulkan_dynamic_pipeline_state", "true"},
  {"Vulkan", "vulkan_avoid_geometry_shaders", "true"},
  {"Vulkan", "vulkan_postprocess_fp16", "true"},
  {"Vulkan", "vulkan_texture_load_to_image", "true"},
  {"Vulkan", "vulkan_resolve_compute_64x1", "false"},
  {"Vulkan", "vulkan_skip_unused_stencil_resolve", "true"},
  {"Vulkan", "vulkan_resolve_clear_in_guest_pass", "true"},
  {"Vulkan", "vulkan_in_pass_resolve", "false"},
  {"Vulkan", "vulkan_spirv_structured_forward_cf", "true"},
  {"Vulkan", "vulkan_skip_aniso_without_mipmaps", "true"},
  {"Vulkan", "vulkan_tight_render_area", "true"},
  {"Vulkan", "render_target_7e3_as_r11g11b10", "true"},
  {"Vulkan", "vulkan_msaa_single_sample_storage", "true"},
  {"Vulkan", "log_gpu_frame_time_breakdown_passes", "false"},
  {"XeniaXclipse", "radv_pbb", "-1"},
  {"XeniaXclipse", "radv_dcc", "-1"},
  {"XeniaXclipse", "radv_nggc", "-1"},
}

local NAV_STEPS = {
  {label = "press_start", pad = "START:220", wait = 3},
  {label = "campaign", pad = "A:220", wait = 3},
  {label = "new_game", pad = "A:220", wait = 3},
  {label = "difficulty", pad = "A:220", wait = 4},
  {label = "confirm", pad = "A:220", wait = 6},
  {label = "skip_start", pad = "START:220", wait = 3},
  {label = "skip_a", pad = "A:220", wait = 3},
  {label = "gameplay", pad = "B:220", wait = 5},
}

local cleanup = {}
local active_bench = nil

local function addCleanup(fn) table.insert(cleanup, fn) end

local function runCleanup()
  for i = #cleanup, 1, -1 do pcall(cleanup[i]) end
  cleanup = {}
end

local function q(s)
  return "'" .. tostring(s):gsub("'", "'\\''") .. "'"
end

local function trim(s)
  return (tostring(s or ""):gsub("^%s+", ""):gsub("%s+$", ""))
end

local function sh(cmd)
  local p = io.popen(cmd .. " 2>&1")
  if not p then return "", false, -1 end
  local out = p:read("*a") or ""
  local ok, _, code = p:close()
  return out, ok and true or false, code
end

local function shBinary(cmd)
  local p = io.popen(cmd .. " 2>/dev/null")
  if not p then return "", false end
  local out = p:read("*a") or ""
  local ok = p:close()
  return out, ok and true or false
end

local function adb(args)
  return sh(ADB .. " -s " .. q(SERIAL) .. " " .. args)
end

local function adbSh(cmd)
  return adb("shell " .. q(cmd))
end

local function ensureDevice()
  local out = sh(ADB .. " devices")
  if not out:find(SERIAL .. "%s+device") then
    error("device " .. SERIAL .. " not available:\n" .. out, 0)
  end
end

local function appRunning()
  local out = adbSh("pidof " .. PKG .. ":emu")
  return trim(out) ~= ""
end

local function sleep(seconds)
  local n = tonumber(seconds) or 0
  if n > 0 then os.execute(string.format("sleep %.3f", n)) end
end

local function mkdirp(path)
  os.execute("mkdir -p " .. q(path))
end

local function writeFile(path, data)
  mkdirp(path:match("^(.*)/[^/]+$") or ".")
  local f = assert(io.open(path, "wb"))
  f:write(data)
  f:close()
end

local function readFile(path)
  local f = io.open(path, "rb")
  if not f then return nil end
  local data = f:read("*a")
  f:close()
  return data
end

local function appendEvent(kind, message)
  mkdirp(BENCH_DIR)
  local f = io.open(EVENTS_LOG, "a")
  if not f then return end
  f:write(string.format("%s|%s|%s\n", os.date("%H:%M:%S"), kind,
      tostring(message):gsub("[\r\n]+", " ")))
  f:close()
end

local SOUNDS = {
  done = "/usr/share/sounds/freedesktop/stereo/complete.oga",
  mark = "/usr/share/sounds/freedesktop/stereo/message.oga",
  warn = "/usr/share/sounds/freedesktop/stereo/dialog-warning.oga",
  bell = "/usr/share/sounds/freedesktop/stereo/bell.oga",
}
local last_sound_at = 0

local function playSound(kind, force)
  local now = os.clock()
  if not force and now - last_sound_at < 0.8 then return end
  last_sound_at = now
  local path = SOUNDS[kind] or SOUNDS.bell
  os.execute("paplay " .. q(path) .. " >/dev/null 2>&1 &")
end

local function stamp()
  return os.date("%Y%m%d_%H%M%S")
end

local function csvCell(value)
  local s = tostring(value or "")
  if s:find('[,"\n]') then
    return '"' .. s:gsub('"', '""') .. '"'
  end
  return s
end

local function jsonEscape(s)
  return tostring(s or ""):gsub('[%z\1-\31\\"]', function(c)
    if c == '"' then return '\\"' end
    if c == "\\" then return "\\\\" end
    if c == "\n" then return "\\n" end
    if c == "\r" then return "\\r" end
    return string.format("\\u%04x", c:byte())
  end)
end

local function jsonValue(v)
  if type(v) == "number" then return tostring(v) end
  if type(v) == "boolean" then return v and "true" or "false" end
  return '"' .. jsonEscape(v) .. '"'
end

local function jsonObject(tbl, indent)
  indent = indent or ""
  local keys = {}
  for k in pairs(tbl) do keys[#keys + 1] = k end
  table.sort(keys)
  local parts = {}
  for _, k in ipairs(keys) do
    local v = tbl[k]
    local rendered
    if type(v) == "table" then
      rendered = jsonObject(v, indent .. "  ")
    else
      rendered = jsonValue(v)
    end
    parts[#parts + 1] = indent .. "  " .. jsonValue(k) .. ": " .. rendered
  end
  return "{\n" .. table.concat(parts, ",\n") .. "\n" .. indent .. "}"
end

local function setProp(name, value)
  if not name:find("^debug%.") then name = "debug." .. name end
  adbSh("setprop " .. name .. " " .. q(value or ""))
end

local function clearProps()
  local parts = {}
  for _, name in ipairs(PROPS) do
    parts[#parts + 1] = "setprop " .. name .. " ''"
  end
  adbSh(table.concat(parts, "; "))
end

local function getProps()
  local out = adbSh("getprop")
  local props = {}
  for line in out:gmatch("[^\n]+") do
    local name, value = line:match("^%[([^%]]+)%]: %[(.*)%]$")
    if name and (name:match("^debug%.xendroid") or
                 name:match("^debug%.radv")) then
      props[name] = value
    end
  end
  return props
end

local function parseGpuSample(out)
  local lines = {}
  for line in (out or ""):gmatch("[^\n]+") do
    lines[#lines + 1] = trim(line)
  end
  -- gpu_tmu is Celsius on some kernels and millidegrees on others.
  local temp = tonumber(lines[4]) or 0
  if temp > 200 then temp = temp / 1000 end
  return {
    busy = tonumber(lines[1]) or -1,
    clock_mhz = lines[2] and math.floor((tonumber(lines[2]) or 0) / 1000) or -1,
    max_mhz = lines[3] and math.floor((tonumber(lines[3]) or 0) / 1000) or -1,
    temp_c = temp,
  }
end

local function gpuSample()
  return parseGpuSample(adbSh("cat /sys/kernel/gpu/gpu_busy " ..
      "/sys/kernel/gpu/gpu_clock /sys/kernel/gpu/gpu_max_clock " ..
      "/sys/kernel/gpu/gpu_tmu 2>/dev/null"))
end

local function parseTelemetry(out)
  local result = nil
  for line in (out or ""):gmatch("[^\n]+") do
    local fps, frame, busy, mhz, maxmhz, temp, shaders =
        line:match("fps=([%d%.]+) frame_ms=([%d%.]+) gpu_busy=(%-?%d+)" ..
            " gpu_mhz=(%d+)/(%d+) temp_c=(%-?[%d%.]+) shaders=(%d+)")
    if fps then
      result = {
        fps = tonumber(fps), frame_ms = tonumber(frame),
        gpu_busy = tonumber(busy), gpu_mhz = tonumber(mhz),
        gpu_max_mhz = tonumber(maxmhz), temp_c = tonumber(temp),
        shaders = tonumber(shaders),
      }
    end
  end
  return result
end

local function perfSnapshot()
  return parseTelemetry(adbSh("logcat -d -t 400 -s XeniaXclipsePerf:I"))
end

local function mark(label)
  adbSh("log -t BenchPhase " .. q(label))
end

local function parseSections(text)
  local sections, current = {}, nil
  for line in (text or ""):gmatch("[^\n]+") do
    local name = line:match("^@@(.+)$")
    if name then
      current = name
      sections[current] = ""
    elseif current then
      sections[current] = sections[current] .. line .. "\n"
    end
  end
  return sections
end

local function readNewEvents(position)
  local f = io.open(EVENTS_LOG, "rb")
  if not f then return {}, position end
  local size = f:seek("end")
  if position == nil then position = size end
  if size < position then position = 0 end
  f:seek("set", position)
  local data = f:read("*a") or ""
  position = f:seek() or position
  f:close()
  local list = {}
  for line in data:gmatch("[^\n]+") do
    local time, kind, message = line:match("^(%S+)|([^|]+)|(.*)$")
    if kind then
      list[#list + 1] = {time = time, kind = kind, msg = message}
    end
  end
  return list, position
end

local function shot(path)
  local data = shBinary(ADB .. " -s " .. q(SERIAL) ..
      " exec-out screencap -p")
  if not data or #data == 0 then
    print("!! screencap failed: " .. path)
    return false
  end
  writeFile(path, data)
  print("   shot " .. path)
  return true
end

local function startGame(opts)
  opts = opts or {}
  local driver = opts.driver or DEFAULT_DRIVER
  local game = opts.game or GAME
  local title = opts.title ~= nil and opts.title or TITLE_ID
  adbSh("am force-stop " .. PKG)
  sleep(1)
  local args = {
    "am start -n " .. ACTIVITY,
    "--es game_path " .. q(game),
    "--es radv_zip " .. q(driver),
  }
  if title ~= "" then
    args[#args + 1] = "--es title_id " .. q(title)
  end
  print(">> " .. table.concat(args, " "))
  local out = adbSh(table.concat(args, " "))
  print(trim(out))
end

local function pushPadScript(path)
  local text = readFile(path)
  if not text then error("cannot read " .. path, 0) end
  local name = path:match("([^/]+)$")
  adbSh("mkdir -p " .. q(STORAGE .. "/pad"))
  local tmp = "/tmp/xclipse_" .. name
  writeFile(tmp, text)
  local out, ok = adb("push " .. q(tmp) .. " " .. q(STORAGE .. "/pad/" .. name))
  if not ok then error("push failed: " .. out, 0) end
  return "pad/" .. name
end

local function waitForLog(pattern, timeout_s, label)
  local started = os.time()
  local last_report = 0
  while os.time() - started < timeout_s do
    local cmd = string.format(
        "if grep -aq %s %s; then echo FOUND; else echo WAIT; fi",
        q(pattern), q(XE_LOG))
    local state = trim(adbSh(cmd))
    local elapsed = os.time() - started
    if state == "FOUND" then
      print(string.format(">> %s after %ds", label or pattern, elapsed))
      return true
    end
    if elapsed - last_report >= 15 then
      print(string.format("   waiting for %s... %ds", label or pattern,
          elapsed))
      last_report = elapsed
    end
    sleep(3)
  end
  print("!! timeout waiting for " .. (label or pattern))
  return false
end

local function waitForCheckpoint(timeout_s)
  local found = waitForLog("XDROID-PAD checkpoint-reset", timeout_s,
      "control (checkpoint reset)")
  if not found then
    print("   no checkpoint reset logged; falling back to a fixed wait")
    sleep(20)
  end
  return found
end

local function stopGame()
  adbSh("am force-stop " .. PKG)
end

local function pullConfig(dest)
  mkdirp(dest:match("^(.*)/[^/]+$") or ".")
  local out, ok = adb("pull " .. q(CONFIG) .. " " .. q(dest))
  if not ok or not readFile(dest) then
    error("failed to pull config:\n" .. out, 0)
  end
  return readFile(dest)
end

local function pushConfig(path)
  local out, ok = adb("push " .. q(path) .. " " .. q(CONFIG))
  if not ok then error("failed to push config:\n" .. out, 0) end
end

local function gameConfigPath(title)
  return GAME_CONFIG_DIR .. "/" .. (title or TITLE_ID) .. ".config.toml"
end

local function gameConfigExists(title)
  local out = adbSh("test -f " .. q(gameConfigPath(title)) ..
      " && echo yes || echo no")
  return trim(out) == "yes"
end

local function pullGameConfig(title, dest)
  if not gameConfigExists(title) then return false end
  local out, ok = adb("pull " .. q(gameConfigPath(title)) .. " " .. q(dest))
  if not ok or not readFile(dest) then
    error("failed to pull per-game config:\n" .. out, 0)
  end
  return true
end

local function pushGameConfig(title, path)
  adbSh("mkdir -p " .. q(GAME_CONFIG_DIR))
  local out, ok = adb("push " .. q(path) .. " " .. q(gameConfigPath(title)))
  if not ok then error("failed to push per-game config:\n" .. out, 0) end
end

local function removeGameConfig(title)
  adbSh("rm -f " .. q(gameConfigPath(title)))
end

-- Per-game overrides win over the compiled-in title quirks (loaded after
-- game_quirks::Apply), so A/B configs must be written there to take effect.
local function stripSection(text, section)
  local out, skipping = {}, false
  for line in (text .. "\n"):gmatch("(.-)\n") do
    local sec = line:match("^%s*%[([^%]]+)%]")
    if sec then skipping = (trim(sec) == section) end
    if not skipping then out[#out + 1] = line end
  end
  return table.concat(out, "\n")
end

-- Line-based TOML setter that keeps every other key/comment untouched.
local function tomlSet(text, section, key, value)
  local lines = {}
  for line in (text .. "\n"):gmatch("(.-)\n") do lines[#lines + 1] = line end
  local current = nil
  local section_start, section_last_key = nil, nil
  for i, line in ipairs(lines) do
    local sec = line:match("^%s*%[([^%]]+)%]")
    if sec then
      current = trim(sec)
      if current == section and not section_start then
        section_start = i
      end
    elseif current == section then
      local k = line:match("^%s*([%w_%-%.]+)%s*=")
      if k then
        section_last_key = i
        if k == key then
          local indent = line:match("^(%s*)") or ""
          lines[i] = indent .. key .. " = " .. tostring(value)
          return table.concat(lines, "\n")
        end
      end
    end
  end
  if section_start then
    local insert_at = (section_last_key or section_start) + 1
    table.insert(lines, insert_at, key .. " = " .. tostring(value))
  else
    lines[#lines + 1] = ""
    lines[#lines + 1] = "[" .. section .. "]"
    lines[#lines + 1] = key .. " = " .. tostring(value)
  end
  return table.concat(lines, "\n")
end

local function tomlGet(text, section, key)
  local current = nil
  for line in (text .. "\n"):gmatch("(.-)\n") do
    local sec = line:match("^%s*%[([^%]]+)%]")
    if sec then
      current = trim(sec)
    elseif current == section then
      local k, v = line:match("^%s*([%w_%-%.]+)%s*=%s*(.-)%s*$")
      if k == key then return v end
    end
  end
  return nil
end

local function splitAssign(spec)
  local key, value = spec:match("^([^=]+)=(.*)$")
  if not key then error("expected key=value, got " .. tostring(spec), 0) end
  local section, name = key:match("^([^%.]+)%.(.+)$")
  if not section then error("expected Section.key=value, got " .. key, 0) end
  return trim(section), trim(name), trim(value)
end

local function applyProfile(text, profile, extra)
  for _, row in ipairs(profile) do
    text = tomlSet(text, row[1], row[2], row[3])
  end
  for _, spec in ipairs(extra or {}) do
    local section, key, value = splitAssign(spec)
    text = tomlSet(text, section, key, value)
  end
  return text
end

local pad_nonce = (os.time() % 100000) * 100
local function sendPad(spec)
  if not spec:find("#") then
    pad_nonce = pad_nonce + 1
    spec = spec .. "#" .. tostring(pad_nonce)
  end
  setProp("debug.xendroid.pad", spec)
end

local function navigate(outdir)
  for index, step in ipairs(NAV_STEPS) do
    sendPad(step.pad)
    sleep(step.wait)
    if outdir then
      shot(string.format("%s/nav_%02d_%s.png", outdir, index, step.label))
    end
  end
end

-- ---------------------------------------------------------------------------
-- Log analysis
-- ---------------------------------------------------------------------------

local function readLines(path)
  local text = readFile(path)
  if not text then error("cannot read " .. path, 0) end
  local lines = {}
  for line in text:gmatch("[^\n]+") do lines[#lines + 1] = line end
  return lines
end

local function analyzeLog(path, from_frame, to_frame)
  local resolves, passes, misc = {}, {}, {}
  local frame, xfer, no_store, refused, serve = nil, nil, {}, {}, {}
  local promote = nil
  local owned_skips, owned_partials = {}, {}
  local lines = readLines(path)
  if from_frame or to_frame then
    local filtered = {}
    for _, line in ipairs(lines) do
      local f = tonumber(line:match("f:(%d+)"))
      if f and (not from_frame or f >= from_frame) and
         (not to_frame or f <= to_frame) then
        filtered[#filtered + 1] = line
      end
    end
    lines = filtered
  end
  for _, line in ipairs(lines) do
    local name, ms = line:match("VkResolveTime:%s+(.-)%s+:%s+([%d%.]+)ms/fr")
    if name then
      local per_frame, each, peak, copy, clear =
          line:match("%(([%d%.]+)/fr,%s+([%d%.]+)ms ea, max ([%d%.]+)%)" ..
              "%s+|%s+copy%s+([%d%.]+)ms/fr%s+clear%s+([%d%.]+)ms/fr")
      resolves[name] = {
        ms = tonumber(ms), each = tonumber(each or 0),
        peak = tonumber(peak or 0), per_frame = tonumber(per_frame or 0),
        copy = tonumber(copy or ms), clear = tonumber(clear or 0),
      }
    end
    local pname, pms, ppass, pdraw =
        line:match("VkPassTime:%s+(.-)%s+:%s+([%d%.]+)ms/fr%s+" ..
            "%(([%d%.]+)pass%s+([%d%.]+)draw/fr")
    if pname then
      passes[pname] = {
        ms = tonumber(pms), passes = tonumber(ppass), draws = tonumber(pdraw),
      }
    end
    local mname, mms = line:match("VkMiscTime:%s+(.-)%s+:%s+([%d%.]+)ms/fr")
    if mname then
      misc[mname] = {ms = tonumber(mms),
        per_frame = tonumber(line:match("(%d+%.?%d*)/fr") or 0)}
    end
    if line:find("VkFrameSync:", 1, true) then
      local exec, resolve_ms, draws, rp =
          line:match("gpu exec avg=([%d%.]+)ms .-resolve_ms=([%d%.]+) .-" ..
              "draws=(%d+) rp_begins=(%d+)")
      frame = {
        gpu_exec_ms = tonumber(exec or 0),
        resolve_ms = tonumber(resolve_ms or 0),
        draws = tonumber(draws or 0), rp_begins = tonumber(rp or 0),
      }
    end
    local transfers, tiles, skipped =
        line:match("VkXfer: per frame: transfers=([%d%.]+) tiles=([%d%.]+)" ..
            " skipped as overwritten=([%d%.]+)")
    if transfers then
      xfer = {transfers = tonumber(transfers), tiles = tonumber(tiles),
        skipped = tonumber(skipped)}
    end
    local ns = line:match("VkResolveNoStore:%s+(.*)$")
    if ns and #no_store < 80 then no_store[#no_store + 1] = ns end
    local dr = line:match("VkDirectRefused:%s+(.*)$")
    if dr and #refused < 80 then refused[#refused + 1] = dr end
    local pm = line:match("VkPromoteQueue:%s+(.*)$")
    if pm then promote = pm end
    local sm = line:match("VkServeMiss:%s+(.*)$")
    if sm and #serve < 120 then serve[#serve + 1] = sm end
    local os = line:match("VkDirectOwnedSkip:%s+(.*)$")
    if os and #owned_skips < 40 then owned_skips[#owned_skips + 1] = os end
    local op = line:match("VkDirectOwnedPartial:%s+(.*)$")
    if op and #owned_partials < 40 then
      owned_partials[#owned_partials + 1] = op
    end
  end

  local function sortedByMs(tbl)
    local list = {}
    for name, v in pairs(tbl) do
      list[#list + 1] = {name = name, ms = v.ms, data = v}
    end
    table.sort(list, function(a, b) return a.ms > b.ms end)
    return list
  end

  local resolve_list = sortedByMs(resolves)
  local pass_list = sortedByMs(passes)
  local misc_list = sortedByMs(misc)
  local resolve_total, pass_total, misc_total = 0, 0, 0
  local non_direct_total = 0
  for _, e in ipairs(resolve_list) do
    resolve_total = resolve_total + e.ms
    if not e.name:find("direct", 1, true) then
      non_direct_total = non_direct_total + e.ms
    end
  end
  for _, e in ipairs(pass_list) do pass_total = pass_total + e.ms end
  for _, e in ipairs(misc_list) do misc_total = misc_total + e.ms end

  return {
    frame = frame, xfer = xfer, promote = promote,
    resolves = resolve_list, resolve_total = resolve_total,
    non_direct_total = non_direct_total,
    passes = pass_list, pass_total = pass_total,
    misc = misc_list, misc_total = misc_total,
    no_store = no_store, refused = refused, serve = serve,
    owned_skips = owned_skips, owned_partials = owned_partials,
  }
end

local function printAnalysis(a, top)
  top = top or 12
  print("== GPU frame ==")
  if a.frame then
    print(string.format(
        "gpu_exec=%.2fms resolve_ms=%.2f draws=%d render_passes=%d",
        a.frame.gpu_exec_ms, a.frame.resolve_ms, a.frame.draws,
        a.frame.rp_begins))
  else
    print("(no VkFrameSync with timestamps)")
  end
  if a.xfer then
    print(string.format("xfer: transfers=%.1f/fr tiles=%.0f/fr skipped=%.1f",
        a.xfer.transfers, a.xfer.tiles, a.xfer.skipped))
  end
  if a.promote then print("promote: " .. a.promote) end
  print(string.format(
      "\nresolves: total=%.2fms/fr non-direct=%.2fms/fr (%d kinds)",
      a.resolve_total, a.non_direct_total, #a.resolves))
  for i = 1, math.min(top, #a.resolves) do
    local e = a.resolves[i]
    local d = e.data
    print(string.format("  %6.2f ms/fr  %.1fx  %s%s",
        e.ms, d.per_frame, e.name,
        e.name:find("direct", 1, true) and "" or "   <-- NOT DIRECT"))
  end
  print(string.format("\npasses: total=%.2fms/fr", a.pass_total))
  for i = 1, math.min(top, #a.passes) do
    local e = a.passes[i]
    print(string.format("  %6.2f ms/fr  %.1f pass  %.0f draws  %s",
        e.ms, e.data.passes, e.data.draws, e.name))
  end
  print(string.format("\nmisc: total=%.2fms/fr", a.misc_total))
  for i = 1, math.min(top, #a.misc) do
    local e = a.misc[i]
    print(string.format("  %6.2f ms/fr  %s", e.ms, e.name))
  end
  if #a.no_store > 0 then
    print("\nVkResolveNoStore (why the store into the texture was refused):")
    for i = 1, math.min(top, #a.no_store) do print("  " .. a.no_store[i]) end
  end
  if #a.refused > 0 then
    print("\nVkDirectRefused (why the direct host resolve was refused):")
    for i = 1, math.min(top, #a.refused) do print("  " .. a.refused[i]) end
  end
  if #a.owned_skips > 0 then
    print("\nVkDirectOwnedSkip (ranges with no tile of this resolve kind):")
    for i = 1, math.min(6, #a.owned_skips) do
      print("  " .. a.owned_skips[i])
    end
  end
  if #a.owned_partials > 0 then
    print("\nVkDirectOwnedPartial (resolved only the same-kind tiles):")
    for i = 1, math.min(6, #a.owned_partials) do
      print("  " .. a.owned_partials[i])
    end
  end
  if #a.serve > 0 then
    print("\nVkServeMiss reasons (last " .. math.min(12, #a.serve) .. "):")
    for i = math.max(1, #a.serve - 11), #a.serve do
      print("  " .. a.serve[i])
    end
  end
  local est = a.resolve_total + a.pass_total + a.misc_total
  print(string.format(
      "\nsum(resolve+pass+misc)=%.2fms/fr  |  1000ms / %.2f = %.1f fps ceiling",
      est, est, est > 0 and 1000 / est or 0))
end

-- ---------------------------------------------------------------------------
-- Commands
-- ---------------------------------------------------------------------------

local commands = {}

commands.help = function()
  print([[
Xclipse Bench Console (ADB + GOW1 + GPU log analysis)

  status                      device, GPU, app, active props/config
  gpu [--seconds N]           sample /sys/kernel/gpu (default 5s)
  watch [--seconds N]         live GPU + Xenia telemetry (default 30s)
  tui [--mute]                janela de monitor ao vivo + som de notificação
  run [--driver ZIP|system] [--game PATH] [--title ID]
  stop                        force-stop the emulator
  nav [--out DIR]             GOW1 menu -> Act 1 (screenshots optional)
  auto [--goal cell|corridor] launch + autoplay GOW1 to a mark
  pad SPEC [--ms N]           live pad impulse, e.g. "A:220" / "LY=-900:5000"
  padscript FILE [--stop]     push and run a swap-clocked .pad script
  prop NAME [VALUE]           set/get a debug property (empty VALUE clears)
  need [MESSAGE]              toca o sininho na janela do monitor
  clearprops                  clear every debug.xendroid/debug.radv prop
  shot NAME                   screenshot to bench/NAME.png
  cfg get Section.key         read a config key
  cfg set Section.key=VALUE   edit the device config (backs it up first)
  cfg pull [FILE]             pull the live config
  cfg push FILE               push a config file
  cfg restore FILE            alias for push
  logs [--out DIR]            pull xe.log + logcat + meminfo
  ab [options]                A/B a live debug property on the current scene
  bench NAME [options]        clean benchmark (see bench --help)
  analyze XE.LOG [--top N]    top GPU costs, direct/non-direct resolves
  segments XE.LOG [--window N] table of ms per frame window (default 1000)
  resolve XE.LOG              only resolve / store diagnostics
  recover                     force-stop, clear props, restore last backup
  help

Environment: XCLIPSE_ROOT, ADB, SERIAL, XCLIPSE_BENCH_DIR.
]])
end

commands.status = function()
  ensureDevice()
  local soc = trim(adbSh("getprop ro.soc.model"))
  local model = trim(adbSh("getprop ro.product.model"))
  local android = trim(adbSh("getprop ro.build.version.release"))
  local gpu_model = trim(adbSh("cat /sys/kernel/gpu/gpu_model 2>/dev/null"))
  local g = gpuSample()
  local p = perfSnapshot()
  print(string.format("%s (%s) | Android %s | GPU %s", model, soc, android,
      gpu_model ~= "" and gpu_model or "?"))
  print(string.format("gpu: busy=%d%% clock=%d/%dMHz temp=%.1fC | app=%s",
      g.busy, g.clock_mhz, g.max_mhz, g.temp_c,
      appRunning() and "running" or "stopped"))
  if p then
    print(string.format("telemetry: fps=%.1f frame=%.2fms gpu=%d%% %dMHz " ..
        "shaders=%d", p.fps, p.frame_ms, p.gpu_busy, p.gpu_mhz, p.shaders))
  end
  local cfg = adbSh("cat " .. q(CONFIG) .. " 2>/dev/null")
  if cfg and cfg ~= "" then
    print(string.format("config: vrs=%s readback=%s driver=%s",
        tomlGet(cfg, "GPU", "vulkan_shading_rate") or "?",
        tomlGet(cfg, "GPU", "readback_resolve") or "?",
        tomlGet(cfg, "Vulkan", "vulkan_lib_path") or "(system)"))
  end
  local props = getProps()
  local names = {}
  for name, value in pairs(props) do
    if value ~= "" then names[#names + 1] = name .. "=" .. value end
  end
  table.sort(names)
  print("props: " .. (#names > 0 and table.concat(names, " ") or "(clean)"))
end

commands.gpu = function(args)
  ensureDevice()
  local seconds = tonumber(args.seconds or 5)
  local interval = tonumber(args.interval or 1)
  local sum, peak, n = 0, 0, 0
  for i = 1, math.max(1, math.floor(seconds / interval)) do
    local g = gpuSample()
    sum = sum + math.max(0, g.busy)
    peak = math.max(peak, g.busy)
    n = n + 1
    print(string.format("[%02d] busy=%3d%% clock=%4d/%dMHz temp=%.1fC",
        i, g.busy, g.clock_mhz, g.max_mhz, g.temp_c))
    sleep(interval)
  end
  print(string.format("avg=%.1f%% peak=%d%%",
      n > 0 and sum / n or 0, peak))
end

commands.watch = function(args)
  ensureDevice()
  local seconds = tonumber(args.seconds or 30)
  print("t   gpu%  mhz      temp   | fps  frame_ms  gpu%  mhz  shaders")
  for i = 1, seconds do
    local g = gpuSample()
    local p = perfSnapshot()
    if p then
      print(string.format("%3d %4d  %4d/%d  %4.1fC | %4.1f %8.2f  %4d  %4d  %d",
          i, g.busy, g.clock_mhz, g.max_mhz, g.temp_c, p.fps, p.frame_ms,
          p.gpu_busy, p.gpu_mhz, p.shaders))
    else
      print(string.format("%3d %4d  %4d/%d  %4.1fC | (no telemetry)",
          i, g.busy, g.clock_mhz, g.max_mhz, g.temp_c))
    end
    sleep(1)
  end
end

commands.tui = function(args)
  if args.help then
    print([[
tui [options]                 live terminal dashboard with notification sounds
  --interval N              refresh seconds (default 1)
  --mute                    no sounds
]])
    return
  end
  ensureDevice()
  local interval = tonumber(args.interval or 1)
  local mute = args.mute and true or false
  local model = trim(adbSh("getprop ro.product.model"))
  local soc = trim(adbSh("getprop ro.soc.model"))
  local android = trim(adbSh("getprop ro.build.version.release"))
  local gpu_model = trim(adbSh("cat /sys/kernel/gpu/gpu_model 2>/dev/null"))
  local tty = io.open("/dev/tty", "r")
  if tty then
    os.execute("stty -F /dev/tty -icanon -echo min 0 time 0 2>/dev/null")
  end
  local on_exit = function()
    os.execute("stty -F /dev/tty sane 2>/dev/null")
    io.write("\27[?25h\27[0m\n")
  end
  addCleanup(on_exit)
  io.write("\27[?25l")
  local seen_pad, recent = {}, {}
  local events_pos
  local cfg, props = "", {}
  local priming = true
  local function addRecent(kind, message)
    recent[#recent + 1] = {time = os.date("%H:%M:%S"), kind = kind,
      msg = message}
    while #recent > 9 do table.remove(recent, 1) end
  end
  addRecent("phase", "monitor iniciado")
  local function handleEvents()
    local list
    list, events_pos = readNewEvents(events_pos)
    for _, ev in ipairs(list) do
      addRecent(ev.kind, ev.msg)
      if not mute then
        if ev.kind == "done" then playSound("done")
        elseif ev.kind == "warn" or ev.kind == "need" then
          playSound("warn", true)
        elseif ev.kind == "mark" then playSound("mark")
        elseif ev.kind == "phase" then playSound("bell")
        end
      end
    end
  end
  local tick = 0
  while true do
    tick = tick + 1
    local raw = adbSh(table.concat({
      "echo @@GPU",
      "cat /sys/kernel/gpu/gpu_busy /sys/kernel/gpu/gpu_clock " ..
          "/sys/kernel/gpu/gpu_max_clock /sys/kernel/gpu/gpu_tmu 2>/dev/null",
      "echo @@PERF",
      "logcat -d -t 300 -s XeniaXclipsePerf:I 2>/dev/null",
      "echo @@XE",
      "tail -n 18 " .. q(XE_LOG) .. " 2>/dev/null",
      "echo @@PID",
      "pidof " .. PKG .. ":emu 2>/dev/null",
    }, "\n"))
    local sec = parseSections(raw)
    local g = parseGpuSample(sec.GPU)
    local p = parseTelemetry(sec.PERF)
    local running = trim(sec.PID or "") ~= ""
    if tick == 1 or tick % 5 == 0 then
      cfg = adbSh("cat " .. q(CONFIG) .. " 2>/dev/null")
      props = getProps()
    end
    for line in (sec.XE or ""):gmatch("[^\n]+") do
      if line:find("XDROID-PAD mark", 1, true) or
         line:find("XDROID-PAD checkpoint-reset", 1, true) then
        if not seen_pad[line] then
          seen_pad[line] = true
          if not priming then
            addRecent("mark", line:match("XDROID%-PAD (.*)$") or line)
            if not mute then playSound("mark") end
          end
        end
      end
    end
    priming = false
    handleEvents()

    local vrs = tomlGet(cfg, "GPU", "vulkan_shading_rate") or "?"
    local readback = tomlGet(cfg, "GPU", "readback_resolve") or "?"
    local breakdown = tomlGet(cfg, "GPU",
        "log_gpu_frame_time_breakdown") or "?"
    local driver = cfg:match('vulkan_lib_path%s*=%s*"([^"]+)"')
    driver = driver and driver:match("([^/]+)$") or "system"
    local active_props = {}
    for name, value in pairs(props) do
      if value ~= "" then active_props[#active_props + 1] = name end
    end
    table.sort(active_props)
    local prop_line = #active_props == 0 and "(clean)" or
        table.concat(active_props, " ")

    io.write("\27[2J\27[H")
    io.write("\27[1;36m╔══ Xclipse Monitor ═════════════════════════════════════════════════╗\27[0m\n")
    io.write(string.format("  %-14s %-10s Android %-4s  GPU: %s\n",
        model ~= "" and model or "?", soc ~= "" and soc or "?",
        android ~= "" and android or "?",
        gpu_model ~= "" and gpu_model or "?"))
    io.write(string.format(
        "  \27[1mGPU\27[0m %3d%%  %4d/%d MHz  %4.1f°C   \27[1mJogo\27[0m %s\n",
        g.busy, g.clock_mhz, g.max_mhz, g.temp_c,
        running and "\27[32mrunning\27[0m" or "\27[90mstopped\27[0m"))
    if p then
      io.write(string.format(
          "  \27[1mFPS\27[0m %5.1f   \27[1mframe\27[0m %6.2f ms   " ..
              "GPU(telemetria) %3d%%  %4d MHz  shaders %d\n",
          p.fps, p.frame_ms, p.gpu_busy, p.gpu_mhz, p.shaders))
    else
      io.write("  \27[90m(telemetria do jogo indisponível)\27[0m\n")
    end
    io.write(string.format(
        "  VRS %s  readback %s  breakdown %s  driver %s\n",
        vrs, readback, breakdown, driver))
    io.write(string.format("  props: %s\n", prop_line))
    io.write("\27[1;36m╠══ Eventos ═════════════════════════════════════════════════════════╣\27[0m\n")
    local icons = {done = "OK", warn = "!!", need = "!!", mark = ">>",
      phase = "..", sound = "S "}
    for _, ev in ipairs(recent) do
      io.write(string.format("  %s  %-3s %s\n", ev.time,
          icons[ev.kind] or "..", ev.msg))
    end
    io.write("\27[1;36m╚═══════════════════════════════════════════════════════════════════╝\27[0m\n")
    io.write("  [q] sair   [s] testar som   atualiza a cada " ..
        tostring(interval) .. "s\n")
    if tty then
      local ch = tty:read(1)
      if ch == "q" or ch == "Q" then break end
      if ch == "s" or ch == "S" then
        playSound("done", true)
        addRecent("sound", "teste de notificação")
      end
    end
    sleep(interval)
  end
  io.write("\27[?25h")
end

commands.run = function(args)
  ensureDevice()
  local driver = args.driver == "system" and "system" or args.driver
  appendEvent("phase", "launch " .. (args.game or GAME) .. " [" ..
      (driver or DEFAULT_DRIVER) .. "]")
  startGame({driver = driver, game = args.game, title = args.title})
end

commands.stop = function()
  ensureDevice()
  stopGame()
  appendEvent("phase", "game stopped")
  print("stopped")
end

commands.nav = function(args)
  ensureDevice()
  local out = args.out
  if out then mkdirp(out) end
  navigate(out)
  if out then shot(out .. "/nav_final.png") end
  print("navigation done")
end

commands.pad = function(args)
  ensureDevice()
  local spec = args._[1]
  if not spec then error("usage: pad SPEC (e.g. A:220 or LY=-900:5000)", 0) end
  if args.ms and not spec:find(":") then
    spec = spec .. ":" .. tostring(args.ms)
  end
  sendPad(spec)
  print("pad " .. spec)
end

commands.auto = function(args)
  if args.help then
    print([[
auto [options]
  --goal cell|corridor   stop before/after walking out (default corridor)
  --script FILE          menu .pad (default tools/pad/gow1_menu.pad)
  --wait N               control-handover timeout (default 180s)
  --walk-pulses N        forward walk pulses after control (default 3)
  --driver ZIP|system    Vulkan driver
  --game PATH            default GOW1 default.xex
  --stop                 stop the emulator after the goal
]])
    return
  end
  ensureDevice()
  local script = args.script or (ROOT .. "/tools/pad/gow1_menu.pad")
  local goal = args.goal or "corridor"
  local timeout = tonumber(args.wait or 180)
  local walk_pulses = tonumber(args.walk_pulses or 3)
  local rel = pushPadScript(script)
  stopGame()
  sleep(1)
  adbSh("logcat -c")
  adbSh("rm -f " .. q(XE_LOG))
  clearProps()
  startGame({driver = args.driver, game = args.game, title = args.title})
  -- The property is still polled on the first frame; the script waits for the
  -- title, so setting it right after am start is safe.
  setProp("debug.xendroid.pad_script", rel)
  appendEvent("phase", "auto " .. goal .. " start")
  print(string.format(">> autoplay %s, goal %s (timeout %ds)", rel, goal,
      timeout))
  local control = waitForCheckpoint(timeout)
  setProp("debug.xendroid.pad_script", "stop")
  if control then
    appendEvent("mark", "controle entregue (checkpoint)")
  end
  local outdir = BENCH_DIR .. "/auto_" .. goal .. "_" .. stamp()
  mkdirp(outdir)
  shot(outdir .. "/01_cell.png")
  if control and goal ~= "cell" then
    for i = 1, walk_pulses do
      print(string.format(">> walk %d/%d", i, walk_pulses))
      sendPad("LY=-1000:9000")
      sleep(10)
      shot(string.format("%s/02_walk_%02d.png", outdir, i))
    end
  end
  shot(outdir .. "/03_final.png")
  print("auto out " .. outdir)
  appendEvent(control and "done" or "warn",
      "auto " .. goal .. (control and " pronto" or " timeout"))
  if args.stop then stopGame() end
  if not control then os.exit(1) end
end

commands.padscript = function(args)
  ensureDevice()
  if args.stop then
    setProp("debug.xendroid.pad_script", "")
    print("padscript stopped")
    return
  end
  local path = args._[1]
  if not path then error("usage: padscript FILE.pad [--stop]", 0) end
  local rel = pushPadScript(path)
  setProp("debug.xendroid.pad_script", rel)
  print("padscript " .. rel .. " running")
end

commands.prop = function(args)
  ensureDevice()
  local name = args._[1]
  if not name then error("usage: prop NAME [VALUE]", 0) end
  if args._[2] == nil then
    local props = getProps()
    if not name:find("^debug%.") then name = "debug." .. name end
    print(name .. "=" .. (props[name] or ""))
  else
    setProp(name, args._[2])
    print("set " .. name .. "=" .. args._[2])
  end
end

commands.need = function(args)
  local message = table.concat(args._, " ")
  if message == "" then message = "preciso de você" end
  appendEvent("need", message)
  print("sininho: " .. message)
end

commands.clearprops = function()
  ensureDevice()
  clearProps()
  print("props cleared")
end

commands.shot = function(args)
  ensureDevice()
  local name = args._[1] or ("shot_" .. stamp())
  local path = name:find("/") and name or (BENCH_DIR .. "/" .. name .. ".png")
  shot(path)
end

commands.cfg = function(args)
  ensureDevice()
  local sub = args._[1] or "pull"
  if sub == "get" then
    local spec = args._[2]
    if not spec then error("usage: cfg get Section.key", 0) end
    local section, key = spec:match("^([^%.]+)%.(.+)$")
    local text = adbSh("cat " .. q(CONFIG) .. " 2>/dev/null")
    print(tomlGet(text, section, key) or "(missing)")
  elseif sub == "set" then
    local spec = args._[2]
    if not spec then error("usage: cfg set Section.key=VALUE", 0) end
    local section, key, value = splitAssign(spec)
    mkdirp(BENCH_DIR)
    local backup = string.format("%s/config_%s.toml", BENCH_DIR, stamp())
    local text = pullConfig(backup)
    text = tomlSet(text, section, key, value)
    local tmp = backup .. ".new"
    writeFile(tmp, text)
    pushConfig(tmp)
    print("set " .. section .. "." .. key .. " = " .. value)
    print("backup " .. backup)
  elseif sub == "pull" then
    local dest = args._[2] or (BENCH_DIR .. "/config_pull.toml")
    pullConfig(dest)
    print(dest)
  elseif sub == "push" or sub == "restore" then
    local src = args._[2]
    if not src then error("usage: cfg push FILE", 0) end
    pushConfig(src)
    print("pushed " .. src)
  else
    error("unknown cfg subcommand " .. sub, 0)
  end
end

commands.logs = function(args)
  ensureDevice()
  local out = args.out or (BENCH_DIR .. "/logs_" .. stamp())
  mkdirp(out)
  adb("pull " .. q(XE_LOG) .. " " .. q(out .. "/xe.log"))
  local logcat = adbSh("logcat -d -v threadtime")
  writeFile(out .. "/logcat.txt", logcat)
  local mem = adbSh("dumpsys meminfo " .. PKG .. ":emu")
  writeFile(out .. "/meminfo.txt", mem)
  print(out)
end

commands.analyze = function(args)
  local path = args._[1]
  if not path then
    error("usage: analyze XE.LOG [--top N] [--from-frame N] " ..
        "[--to-frame N]", 0)
  end
  local a = analyzeLog(path, tonumber(args.from_frame),
      tonumber(args.to_frame))
  printAnalysis(a, tonumber(args.top or 12))
end

commands.segments = function(args)
  local path = args._[1]
  if not path then
    error("usage: segments XE.LOG [--window N]", 0)
  end
  local window = tonumber(args.window or 1000)
  local max_frame = 0
  for _, line in ipairs(readLines(path)) do
    local f = tonumber(line:match("f:(%d+)"))
    if f and f > max_frame then max_frame = f end
  end
  local function find_ms(list, name)
    for _, e in ipairs(list) do
      if e.name == name then return e.ms end
    end
    return 0
  end
  print("| Frames | GPU exec | Resolves | N/D | Passes | 1280x720 | " ..
      "1280x512 | Draws |")
  print("|---|---:|---:|---:|---:|---:|---:|---:|")
  for start = 0, max_frame, window do
    local a = analyzeLog(path, start, start + window - 1)
    if a.frame then
      print(string.format("| %d–%d | %.2f | %.2f | %.2f | %.2f | %.2f | " ..
          "%.2f | %d |", start, math.min(start + window - 1, max_frame),
          a.frame.gpu_exec_ms, a.resolve_total, a.non_direct_total,
          a.pass_total, find_ms(a.passes, "1280x720"),
          find_ms(a.passes, "1280x512"), a.frame.draws))
    end
  end
end

commands.resolve = function(args)
  local path = args._[1]
  if not path then error("usage: resolve XE.LOG", 0) end
  for _, line in ipairs(readLines(path)) do
    if line:find("VkResolveTime:", 1, true) or
       line:find("VkResolveNoStore:", 1, true) or
       line:find("VkDirectRefused:", 1, true) or
       line:find("VkDirectRectType:", 1, true) or
       line:find("VkDirectFormatMismatch:", 1, true) or
       line:find("VkDirectOwnedSkip:", 1, true) or
       line:find("VkDirectOwnedPartial:", 1, true) or
       line:find("VkPromoteQueue:", 1, true) or
       line:find("VkServeMiss:", 1, true) then
      print(line)
    end
  end
end

commands.bench = function(args)
  if args.help then
    print([[
bench NAME [options]
  --driver ZIP|system   Vulkan driver (default: radv-xclipse v1.9.5 zip)
  --game PATH           default GOW1 default.xex
  --seconds N           measurement window (default 24)
  --post-nav N          wait after navigation, before settle (default 60;
                        GOW1's opening cutscene runs ~55s before control)
  --settle N            settle after navigation (default 5)
  --vrs 0|1|2|3         fixed vulkan_shading_rate (default 0)
  --breakdown           timestamps + per-pass breakdown (adds GPU overhead)
  --resolve-diag        vulkan_resolve_dest_diag=1
  --owned-rects         direct-host resolve only with same-kind EDRAM tiles
  --dcc                 debug.radv_xclipse_log=1 (very large log)
  --nggc                RADV_PERFTEST=nggc via radv_nggc=1
  --walk                hold LY=-0.90 while measuring (resend every 8s)
  --set S.k=V           extra config override (repeatable)
  --keep-running        do not force-stop at the end
  --no-nav              measure right after boot
  --dir PATH            explicit output directory
]])
    return
  end
  ensureDevice()
  local name = args._[1] or ("bench_" .. stamp())
  local outdir = args.dir or string.format("%s/%s_%s", BENCH_DIR,
      stamp(), name:gsub("[^%w%._%-]", "_"))
  mkdirp(outdir)
  print("== Xclipse bench: " .. name .. " ==")
  print("out " .. outdir)
  appendEvent("phase", "bench " .. name .. " start")

  local driver = args.driver or DEFAULT_DRIVER
  local title = args.title or TITLE_ID
  local seconds = tonumber(args.seconds or 24)
  local post_nav = tonumber(args.post_nav or 60)
  local settle = tonumber(args.settle or 5)
  local extra = {}
  for _, spec in ipairs(args.set or {}) do extra[#extra + 1] = spec end
  if args.vrs then
    extra[#extra + 1] = "GPU.vulkan_shading_rate=" .. tostring(args.vrs)
  end
  if args.breakdown then
    extra[#extra + 1] = "GPU.log_gpu_frame_time_breakdown=true"
    extra[#extra + 1] = "Vulkan.log_gpu_frame_time_breakdown_passes=true"
  end
  if args.resolve_diag then
    extra[#extra + 1] = "Vulkan.vulkan_resolve_dest_diag=true"
  end
  if args.owned_rects then
    extra[#extra + 1] = "Vulkan.vulkan_direct_host_resolve_owned_rects=true"
  end
  if args.nggc then
    extra[#extra + 1] = "XeniaXclipse.radv_nggc=1"
  end

  local backup = outdir .. "/xenia-canary.config.toml.bak"
  local original = pullConfig(backup)
  writeFile(BENCH_DIR .. "/last_config.toml", original)
  local bench_config = applyProfile(original, PROFILE_GOW1, extra)
  local test_path = outdir .. "/test.toml"
  writeFile(test_path, bench_config)
  pushConfig(test_path)

  -- Quirks are loaded at game-config priority; write the same overrides to
  -- the per-title file so they win, and restore it exactly on cleanup.
  local game_backup = outdir .. "/game.config.toml.bak"
  local had_game_config = pullGameConfig(title, game_backup)
  local game_test_path = outdir .. "/game.config.toml"
  writeFile(game_test_path, stripSection(bench_config, "Profiles"))
  pushGameConfig(title, game_test_path)

  writeFile(BENCH_DIR .. "/ACTIVE.json", jsonObject({
    bench = name, dir = outdir, backup = backup, started = os.time(),
    game_backup = had_game_config and game_backup or "",
    had_game_config = had_game_config,
    title_id = title,
  }))
  active_bench = {
    outdir = outdir, backup = backup, kept = args.keep_running,
    game_backup = game_backup, had_game_config = had_game_config,
    title = title,
  }

  clearProps()
  adbSh("rm -f " .. q(XE_LOG))
  adbSh("logcat -c")
  setProp("debug.radv_xclipse_perf", "1")
  setProp("debug.xendroid.live_bench", "1")
  if args.dcc then setProp("debug.radv_xclipse_log", "1") end
  if args.resolve_diag then setProp("debug.xendroid.resolve_dest_diag", "1") end

  addCleanup(function()
    print(">> cleanup: restoring config and props")
    pcall(function() pushConfig(backup) end)
    pcall(function()
      if had_game_config then
        pushGameConfig(title, game_backup)
      else
        removeGameConfig(title)
      end
    end)
    pcall(clearProps)
    if not (active_bench and active_bench.kept) then pcall(stopGame) end
    os.remove(BENCH_DIR .. "/ACTIVE.json")
  end)

  startGame({driver = driver, game = args.game, title = title})
  print(string.format(">> boot wait 22s (driver=%s)", driver))
  sleep(22)
  shot(outdir .. "/01_press_start.png")

  if not args.no_nav then
    print(">> navigating menu -> Act 1")
    for i, step in ipairs(NAV_STEPS) do
      sendPad(step.pad)
      sleep(step.wait)
      shot(string.format("%s/nav_%02d_%s.png", outdir, i, step.label))
    end
    if post_nav > 0 then
      print(string.format(
          ">> waiting %ds for the opening cutscene to hand over control",
          post_nav))
      sleep(post_nav)
      shot(outdir .. "/02a_after_cutscene.png")
    end
  end
  sleep(settle)
  shot(outdir .. "/02_ingame_before.png")

  local samples = {}
  local csv = {"t_seconds,gpu_busy,gpu_mhz,gpu_max_mhz,temp_c,fps,frame_ms," ..
      "telemetry_gpu,telemetry_mhz,shaders"}
  mark("TAG_PHASE_START")
  print(string.format(">> measuring %.0fs", seconds))
  for t = 1, math.floor(seconds) do
    local g = gpuSample()
    local p
    if t % 2 == 1 or #samples == 0 then
      p = perfSnapshot()
    else
      p = samples[#samples].perf
    end
    samples[#samples + 1] = {t = t, gpu = g, perf = p}
    csv[#csv + 1] = table.concat({
      t, g.busy, g.clock_mhz, g.max_mhz, string.format("%.1f", g.temp_c),
      p and string.format("%.1f", p.fps) or "",
      p and string.format("%.2f", p.frame_ms) or "",
      p and p.gpu_busy or "", p and p.gpu_mhz or "", p and p.shaders or "",
    }, ",")
    if args.walk and (t == 1 or t % 8 == 0) then
      sendPad("LY=-900:9000")
    end
    if t % 5 == 0 then
      print(string.format("   %2ds gpu=%3d%% %4dMHz %4.1fC%s", t, g.busy,
          g.clock_mhz, g.temp_c,
          p and string.format(" | fps=%.1f %.1fms", p.fps, p.frame_ms) or ""))
    end
    if t == math.floor(seconds / 2) then
      shot(outdir .. "/03_ingame_mid.png")
    end
    sleep(1)
  end
  mark("TAG_PHASE_END")
  shot(outdir .. "/04_ingame_after.png")
  writeFile(outdir .. "/gpu.csv", table.concat(csv, "\n") .. "\n")

  local mem = adbSh("dumpsys meminfo " .. PKG .. ":emu")
  writeFile(outdir .. "/meminfo.txt", mem)
  local props = adbSh("getprop | grep -E 'debug.(xendroid|radv)'")
  writeFile(outdir .. "/props.txt", props)
  local logcat = adbSh("logcat -d -v threadtime")
  writeFile(outdir .. "/logcat.txt", logcat)
  adb("pull " .. q(XE_LOG) .. " " .. q(outdir .. "/xe.log"))
  adb("pull " .. q(CONFIG) .. " " .. q(outdir .. "/config_used.toml"))

  local total_busy, peak_busy, fps_sum, fps_n = 0, 0, 0, 0
  for _, s in ipairs(samples) do
    total_busy = total_busy + math.max(0, s.gpu.busy)
    peak_busy = math.max(peak_busy, s.gpu.busy)
    if s.perf then fps_sum = fps_sum + s.perf.fps; fps_n = fps_n + 1 end
  end
  local meta = {
    bench = name, started = os.date("%Y-%m-%d %H:%M:%S"),
    game = args.game or GAME, title_id = title,
    driver = driver, seconds = seconds, post_nav = post_nav,
    vrs = tonumber(args.vrs or 0),
    breakdown = args.breakdown and true or false,
    resolve_diag = args.resolve_diag and true or false,
    owned_rects = args.owned_rects and true or false,
    walk = args.walk and true or false,
    gpu_busy_avg = total_busy / math.max(1, #samples),
    gpu_busy_peak = peak_busy,
    fps_avg = fps_n > 0 and fps_sum / fps_n or 0,
  }
  local frame = nil
  if readFile(outdir .. "/xe.log") then
    local a = analyzeLog(outdir .. "/xe.log")
    local text = {}
    local old_print = print
    print = function(s) text[#text + 1] = tostring(s) end
    printAnalysis(a, 15)
    print = old_print
    writeFile(outdir .. "/analysis.txt", table.concat(text, "\n") .. "\n")
    if a.frame then frame = a.frame end
    print(string.format("gpu_busy avg=%.1f%% peak=%.0f%% | fps avg=%.1f",
        meta.gpu_busy_avg, meta.gpu_busy_peak, meta.fps_avg))
    print(table.concat(text, "\n"))
    if a.frame then
      meta.gpu_exec_ms = a.frame.gpu_exec_ms
      meta.resolve_ms = a.frame.resolve_ms
    end
  end
  writeFile(outdir .. "/meta.json", jsonObject(meta))
  print("DONE " .. outdir)
  appendEvent("done", "bench " .. name .. " concluído")
end

commands.ab = function(args)
  if args.help then
    print([[
ab [options]                 A/B a live debug property on the current scene
  --prop NAME               property under debug.xendroid (default resolve_owned_rects)
  --seconds N               each phase (default 20)
  --settle N                settle before each phase (default 4)
  --once                    only the "on" phase
]])
    return
  end
  ensureDevice()
  if not appRunning() then error("launch/auto the game first", 0) end
  local prop = args.prop or "resolve_owned_rects"
  local seconds = tonumber(args.seconds or 20)
  local settle = tonumber(args.settle or 4)
  local outdir = args.dir or string.format("%s/ab_%s_%s", BENCH_DIR,
      prop:gsub("[^%w_%-]", "_"), stamp())
  mkdirp(outdir)
  local phases = args.once and {{name = "on", value = "1"}} or
      {{name = "off", value = "0"}, {name = "on", value = "1"},
       {name = "off2", value = "0"}}
  setProp("debug.xendroid.live_bench", "1")
  print("ab " .. prop .. " -> " .. outdir)
  for _, phase in ipairs(phases) do
    setProp("debug.xendroid." .. prop, phase.value)
    sleep(settle)
    mark("TAG_AB_" .. phase.name .. "_START")
    appendEvent("phase", "ab " .. prop .. "=" .. phase.value)
    print(string.format("== %s (%s=%s) ==", phase.name, prop, phase.value))
    local csv = {"t,gpu_busy,gpu_mhz,temp_c,fps,frame_ms"}
    local sum_busy, peak_busy, sum_fps, n_fps = 0, 0, 0, 0
    local perf
    for t = 1, math.floor(seconds) do
      local g = gpuSample()
      if t == 1 or t % 2 == 1 then perf = perfSnapshot() end
      csv[#csv + 1] = table.concat({t, g.busy, g.clock_mhz,
        string.format("%.1f", g.temp_c),
        perf and string.format("%.1f", perf.fps) or "",
        perf and string.format("%.2f", perf.frame_ms) or ""}, ",")
      sum_busy = sum_busy + math.max(0, g.busy)
      peak_busy = math.max(peak_busy, g.busy)
      if perf then sum_fps = sum_fps + perf.fps; n_fps = n_fps + 1 end
      if t % 5 == 0 then
        print(string.format("   %2ds gpu=%3d%% %4dMHz %4.1fC%s", t, g.busy,
            g.clock_mhz, g.temp_c,
            perf and string.format(" | fps=%.1f %.1fms", perf.fps,
                perf.frame_ms) or ""))
      end
      sleep(1)
    end
    mark("TAG_AB_" .. phase.name .. "_END")
    shot(outdir .. "/" .. phase.name .. ".png")
    writeFile(outdir .. "/" .. phase.name .. ".csv", table.concat(csv, "\n"))
    print(string.format("   avg gpu=%.1f%% peak=%d%% fps=%.1f",
        sum_busy / math.max(1, seconds), peak_busy,
        n_fps > 0 and sum_fps / n_fps or 0))
  end
  adb("pull " .. q(XE_LOG) .. " " .. q(outdir .. "/xe.log"))
  if readFile(outdir .. "/xe.log") then
    local a = analyzeLog(outdir .. "/xe.log")
    local text = {}
    local old_print = print
    print = function(s) text[#text + 1] = tostring(s) end
    printAnalysis(a, 10)
    print = old_print
    writeFile(outdir .. "/analysis.txt", table.concat(text, "\n") .. "\n")
    print(table.concat(text, "\n"))
  end
  print("ab done " .. outdir)
  appendEvent("done", "ab " .. prop .. " concluído")
end

commands.recover = function()
  ensureDevice()
  stopGame()
  clearProps()
  local active = readFile(BENCH_DIR .. "/ACTIVE.json")
  local backup = BENCH_DIR .. "/last_config.toml"
  if active then
    local dir = active:match('"dir":%s*"([^"]+)"')
    local b = active:match('"backup":%s*"([^"]+)"')
    local game_backup = active:match('"game_backup":%s*"([^"]*)"')
    local title = active:match('"title_id":%s*"([^"]+)"') or TITLE_ID
    local had_game = active:match('"had_game_config":%s*(%a+)') == "true"
    if b and readFile(b) then backup = b end
    if had_game and game_backup and readFile(game_backup) then
      pushGameConfig(title, game_backup)
      print("per-game config restored from " .. game_backup)
    else
      removeGameConfig(title)
    end
    if dir then print("active bench: " .. dir) end
  end
  if readFile(backup) then
    pushConfig(backup)
    print("config restored from " .. backup)
  else
    print("!! no backup found")
  end
  os.remove(BENCH_DIR .. "/ACTIVE.json")
  appendEvent("warn", "recover executado")
  print("recovered")
end

-- ---------------------------------------------------------------------------
-- Argument parsing and dispatch
-- ---------------------------------------------------------------------------

local VALUE_OPTS = {
  seconds = "seconds", interval = "interval", driver = "driver",
  game = "game", title = "title", out = "out", ms = "ms", top = "top",
  vrs = "vrs", settle = "settle", dir = "dir", set = "set",
  ["post-nav"] = "post_nav", goal = "goal", script = "script",
  ["walk-pulses"] = "walk_pulses", prop = "prop", wait = "wait",
  ["from-frame"] = "from_frame", ["to-frame"] = "to_frame", window = "window",
  restore = "restore", preset = "preset", driver_zip = "driver",
}

local FLAG_OPTS = {
  help = "help", breakdown = "breakdown", ["resolve-diag"] = "resolve_diag",
  ["owned-rects"] = "owned_rects", dcc = "dcc", nggc = "nggc", walk = "walk",
  ["keep-running"] = "keep_running", once = "once", mute = "mute",
  ["no-nav"] = "no_nav", stop = "stop",
}

local function parseArgs(argv)
  local args = {_ = {}}
  local i = 1
  while i <= #argv do
    local token = argv[i]
    if token:sub(1, 2) == "--" then
      local name = token:sub(3)
      if name == "set" then
        args.set = args.set or {}
        i = i + 1
        args.set[#args.set + 1] = argv[i] or error("--set needs value", 0)
      elseif VALUE_OPTS[name] then
        i = i + 1
        args[VALUE_OPTS[name]] = argv[i] or
            error("--" .. name .. " needs value", 0)
      elseif FLAG_OPTS[name] then
        args[FLAG_OPTS[name]] = true
      else
        error("unknown option --" .. name, 0)
      end
    else
      args._[#args._ + 1] = token
    end
    i = i + 1
  end
  return args
end

local argv = {...}
local command = argv[1] or "help"
table.remove(argv, 1)
local ok, err = xpcall(function()
  local fn = commands[command]
  if not fn then
    print("unknown command: " .. command .. "\n")
    commands.help()
    os.exit(1)
  end
  local args = parseArgs(argv)
  ensureDevice()
  fn(args)
end, debug.traceback)
runCleanup()
if not ok then
  io.stderr:write(tostring(err) .. "\n")
  os.exit(1)
end
