package com.meernasir.githubmanager.build

/**
 * Lua projects update straight from the repository (no Actions needed): the main Lua script carries this block
 * with the repository URLs and the version; version.txt, whatsnew.txt and ghm_files.txt sit in the repository.
 * '§' stands for a dollar sign so Kotlin does not treat it as a string template.
 */
private const val LUA_EMBED = """-- GHM-UPDATE-BEGIN  (GitHub Manager Auto Update. Managed automatically: do not edit between BEGIN and END)
do
  local CFG = { repo = "__REPO__", branch = "__BRANCH__", main = "__MAIN__", version = "__VERSION__" }

  local function enc(path)
    return (path:gsub("[^%w%-%._~/]", function(c) return string.format("%%%02X", string.byte(c)) end))
  end
  CFG.base = "https://raw.githubusercontent.com/" .. CFG.repo .. "/" .. CFG.branch .. "/"
  CFG.version_url = CFG.base .. "version.txt"
  CFG.whatsnew_url = CFG.base .. "whatsnew.txt"
  CFG.files_url = CFG.base .. "ghm_files.txt"
  CFG.main_url = CFG.base .. enc(CFG.main)

  local U = { config = CFG, on_update = nil, ask = nil }
  local windows = (package.config:sub(1, 1) == "\\")

  local function script_dir()
    local src = debug.getinfo(1, "S").source
    if src:sub(1, 1) == "@" then
      return src:sub(2):match("^(.*)[/\\][^/\\]*§") or "."
    end
    return "."
  end

  -- folder that holds version.txt and the other files (main.lua may sit in a sub folder)
  local function root()
    local r = script_dir()
    local _, up = CFG.main:gsub("/", "")
    for _ = 1, up do r = r:match("^(.*)[/\\][^/\\]*§") or "." end
    return r
  end

  local function q(s)
    if windows then return '"' .. (s:gsub('"', "")) .. '"' end
    return "'" .. (s:gsub("'", "'\\''")) .. "'"
  end

  local function sh(cmd)
    local p = io.popen(cmd .. (windows and " 2>nul" or " 2>/dev/null"), "r")
    if not p then return nil end
    local out = p:read("*a")
    p:close()
    return out
  end

  local function okexec(r) return r == 0 or r == true end

  local function trim(s) return ((s:gsub("^%s+", "")):gsub("%s+§", "")) end

  local function read_file(path)
    local f = io.open(path, "rb")
    if not f then return nil end
    local d = f:read("*a")
    f:close()
    return d
  end

  -- a changing ?ghm=... makes GitHub's cache hand out the newest file
  local function bust(url) return url .. "?ghm=" .. tostring(os.time()) end

  local function fetch(url, secs)
    url = bust(url)
    secs = secs or 15
    local cmds = {
      "curl -fsSL -m " .. secs .. " " .. q(url),
      "wget -qO- -T " .. secs .. " " .. q(url),
    }
    if windows then
      cmds[#cmds + 1] = 'powershell -NoProfile -Command "(Invoke-WebRequest -UseBasicParsing -TimeoutSec ' .. secs .. " -Uri '" .. url .. "').Content\""
    end
    for _, c in ipairs(cmds) do
      local out = sh(c)
      if out and #out > 0 then return out end
    end
    return nil
  end

  local function download(url, file, secs)
    url = bust(url)
    secs = secs or 120
    local cmds = {
      "curl -fsSL -m " .. secs .. " -o " .. q(file) .. " " .. q(url),
      "wget -q -T " .. secs .. " -O " .. q(file) .. " " .. q(url),
    }
    if windows then
      cmds[#cmds + 1] = 'powershell -NoProfile -Command "Invoke-WebRequest -UseBasicParsing -Uri \'' .. url .. '\' -OutFile \'' .. file .. '\'"'
    end
    for _, c in ipairs(cmds) do
      os.remove(file)
      if okexec(os.execute(c)) then
        local f = io.open(file, "rb")
        if f then
          local n = f:seek("end")
          f:close()
          if n and n > 0 then return true end
        end
      end
    end
    os.remove(file)
    return false
  end

  local function make_dir(path)
    if windows then
      os.execute('mkdir "' .. path:gsub("/", "\\") .. '" >nul 2>nul')
    else
      os.execute("mkdir -p " .. q(path) .. " >/dev/null 2>&1")
    end
  end

  local function vt(v)
    local r = {}
    for n in tostring(v):gmatch("%d+") do r[#r + 1] = tonumber(n) end
    return r
  end

  local function newer(a, b)
    local x, y = vt(a), vt(b)
    for i = 1, math.max(#x, #y) do
      local p, r = x[i] or 0, y[i] or 0
      if p ~= r then return p > r end
    end
    return false
  end

  function U.local_version()
    local d = read_file(root() .. "/version.txt")
    if d then
      local v = trim(d:match("[^\r\n]*") or "")
      if v ~= "" then return v end
    end
    return CFG.version
  end

  function U.describe(info)
    local s = "Update available: version " .. info.version .. " (you have " .. U.local_version() .. ")."
    if info.whatsNew and info.whatsNew ~= "" then s = s .. "\nWhat's new:\n" .. info.whatsNew end
    return s
  end

  --- Blocking check. Returns info when a newer version exists, nil when you are up to date, or nil plus an error text.
  function U.check(secs)
    local body = fetch(CFG.version_url, secs or 10)
    if not body then return nil, "could not reach GitHub (check the internet connection)" end
    local v = trim(body:match("[^\r\n]*") or "")
    if v == "" or v:find("[^%w%._%-+]") then return nil, "version.txt on GitHub is not valid" end
    if not newer(v, U.local_version()) then return nil end
    local wn = fetch(CFG.whatsnew_url, secs or 10)
    return { version = v, whatsNew = wn and trim(wn) or "" }
  end

  local function safe_path(p)
    return not (p:find("..", 1, true) or p:sub(1, 1) == "/" or p:sub(1, 1) == "\\" or p:find("^%a:"))
  end

  --- Downloads every file of the new version, checks them, then replaces your files. Returns true, or false plus an error.
  function U.update(info)
    if not info then
      local e
      info, e = U.check()
      if not info then return false, e or "you already have the newest version" end
    end
    local list, seen = {}, {}
    local body = fetch(CFG.files_url, 15)
    if body then
      for line in body:gmatch("[^\r\n]+") do
        line = trim(line)
        if line ~= "" and line:sub(1, 1) ~= "#" and not seen[line] and line ~= "version.txt" and line ~= "whatsnew.txt" and safe_path(line) then
          seen[line] = true
          list[#list + 1] = line
        end
      end
    end
    if not seen[CFG.main] then list[#list + 1] = CFG.main end
    list[#list + 1] = "version.txt"
    list[#list + 1] = "whatsnew.txt"

    local base = root()
    local staged = {}
    for _, path in ipairs(list) do
      local target = base .. "/" .. path
      local tmp = target .. ".ghmnew"
      local dir = target:match("^(.*)/[^/]+§")
      if dir then make_dir(dir) end
      if download(CFG.base .. enc(path), tmp) then
        if path:match("%.lua§") and not loadfile(tmp) then
          for _, s in ipairs(staged) do os.remove(s.tmp) end
          os.remove(tmp)
          return false, path .. " on GitHub has an error and was not installed"
        end
        staged[#staged + 1] = { target = target, tmp = tmp }
      elseif path ~= "whatsnew.txt" then
        for _, s in ipairs(staged) do os.remove(s.tmp) end
        return false, "could not download " .. path
      end
    end

    local done = {}
    for _, s in ipairs(staged) do
      local old = s.target .. ".ghmold"
      os.remove(old)
      local had = io.open(s.target, "rb")
      if had then
        had:close()
        os.rename(s.target, old)
      end
      if os.rename(s.tmp, s.target) then
        done[#done + 1] = { target = s.target, old = old, had = had ~= nil }
      else
        if had then os.rename(old, s.target) end
        for _, d in ipairs(done) do
          os.remove(d.target)
          if d.had then os.rename(d.old, d.target) end
        end
        for _, t in ipairs(staged) do os.remove(t.tmp) end
        return false, "could not replace " .. s.target
      end
    end
    for _, d in ipairs(done) do os.remove(d.old) end
    os.remove(root() .. "/.ghm_remote_version")
    os.remove(root() .. "/.ghm_remote_whatsnew")
    return true
  end

  --- Starts the program again after an update, then ends this run.
  function U.restart()
    local lv = rawget(_G, "love")
    if lv and lv.event and lv.event.quit then
      lv.event.quit("restart")
      return
    end
    if arg and arg[-1] and arg[0] then
      local cmd = q(arg[-1]) .. " " .. q(arg[0])
      for i = 1, #arg do cmd = cmd .. " " .. q(arg[i]) end
      os.execute(cmd)
      os.exit(0)
    end
  end

  --- Terminal question: Update now or Later.
  function U.prompt(info)
    print(U.describe(info))
    io.write("Update now? (y = Update now, anything else = Later): ")
    local a = io.read("*l")
    if a and a:lower():match("^y") then
      local ok, err = U.update(info)
      if ok then
        print("Updated to version " .. info.version .. ". Starting the new version...")
        U.restart()
      else
        print("Update failed: " .. tostring(err))
      end
    end
  end

  local function background(url, file)
    local cmd
    if windows then
      cmd = "start /b \"\" curl -fsSL -m 15 -o " .. q(file) .. " " .. q(bust(url)) .. " >nul 2>nul"
    else
      cmd = "curl -fsSL -m 15 -o " .. q(file) .. " " .. q(bust(url)) .. " >/dev/null 2>&1 &"
    end
    pcall(os.execute, cmd)
  end

  --- Called once at the start. In a terminal it checks at once and asks. Inside a game or app it never blocks:
  --- it shows an update found earlier (set U.on_update to show your own dialog) and refreshes in the background.
  function U.auto()
    local ask = U.ask
    if ask == nil then ask = (rawget(_G, "love") == nil and arg ~= nil) end
    if ask then
      local info = U.check(6)
      if info then
        if U.on_update then pcall(U.on_update, info) else U.prompt(info) end
      end
      return
    end
    local cv, cw = root() .. "/.ghm_remote_version", root() .. "/.ghm_remote_whatsnew"
    local v = read_file(cv)
    if v then
      v = trim(v:match("[^\r\n]*") or "")
      if v ~= "" and newer(v, U.local_version()) then
        local info = { version = v, whatsNew = trim(read_file(cw) or "") }
        if U.on_update then pcall(U.on_update, info) else print(U.describe(info)) end
      end
    end
    background(CFG.version_url, cv)
    background(CFG.whatsnew_url, cw)
  end

  GHM_UPDATE = U
  pcall(U.auto)
end
-- GHM-UPDATE-END
"""

private fun luaStr(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")

/** The update block with this repository's URLs and version filled in. */
fun luaUpdateBlock(repo: String, branch: String, mainPath: String, version: String): String =
    LUA_EMBED.replace('§', '$')
        .replace("__REPO__", luaStr(repo))
        .replace("__BRANCH__", luaStr(branch))
        .replace("__MAIN__", luaStr(mainPath))
        .replace("__VERSION__", luaStr(version))

/** Puts the block at the top of the script (after a #! line); an older block is replaced. */
fun withLuaUpdateBlock(source: String, block: String): String {
    val text = source.replace("\r\n", "\n")
    val clean = Regex("(?s)-- GHM-UPDATE-BEGIN.*?-- GHM-UPDATE-END\\n?").replace(text, "")
    val lines = clean.split("\n")
    val at = if (lines.isNotEmpty() && lines[0].startsWith("#")) 1 else 0
    return (lines.take(at) + block.trimEnd('\n') + lines.drop(at)).joinToString("\n")
}
