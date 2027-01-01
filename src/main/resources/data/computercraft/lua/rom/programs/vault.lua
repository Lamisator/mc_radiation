-- The vault's control system: one program for every terminal, and for the status board on the monitors.
-- "vault help" lists what it can be started with.

local VERSION = "1.17"
local CHANNEL = 7676
local PROTOCOL = "vault-control"
local CONFIG, LOG = "/.vault_config", "/.vault_log"
local MAX_LOG = 80

local args = { ... }
local command = args[1] or "start"

if command == "help" then
    print("vault [start] [role] [board]")
    print("  role: overseer, door, gate, security, power, reactor, radio")
    print("  board: also shows the overview on all monitors")
    print("vault board")
    print("  only the monitors")
    print("vault install [role] [board]")
    print("  starts it whenever this computer starts")
    print("See also: help vault")
    return
end

local options = {}
for i = 2, #args do options[args[i]] = true end
local role = "overseer"
for _, r in ipairs { "overseer", "door", "gate", "security", "power", "reactor", "radio" } do
    if options[r] then role = r end
end

if command == "install" then
    local f = fs.open("/startup.lua", "w")
    f.write(('shell.run("vault", "start", "%s"%s)\n'):format(role, options.board and ', "board"' or ""))
    f.close()
    print("This computer is now the vault terminal \"" .. role .. "\".")
    return
elseif command ~= "start" and command ~= "board" then
    printError("Unknown command. Try \"vault help\".")
    return
end

local gate = role == "gate"
-- the door's terminal looks after the board
local board = command == "board" or options.board or role == "door"
if gate then
    -- it stands outside: nobody gets past it with a disk
    settings.set("shell.allow_disk_startup", false)
    settings.save()
end

------------------------------------------------------------------------ small things

local function readTable(path)
    if not fs.exists(path) then return {} end
    local f = fs.open(path, "r")
    local t = textutils.unserialise(f.readAll() or "")
    f.close()
    return type(t) == "table" and t or {}
end

local function writeTable(path, t)
    pcall(function()
        local f = fs.open(path, "w")
        f.write(textutils.serialise(t, { compact = true }))
        f.close()
    end)
end

-- sleep() ends the program on Ctrl+T; this does not
local function pause(seconds)
    local timer = os.startTimer(seconds)
    repeat
        local event, id = os.pullEventRaw("timer")
    until event == "timer" and id == timer
end

local function clock()
    return ("DAY %d %s"):format(os.day("ingame"), textutils.formatTime(os.time("ingame"), true))
end

local function watts(w)
    w = w or 0
    if math.abs(w) >= 1e6 then return ("%.2f MW"):format(w / 1e6) end
    if math.abs(w) >= 1e3 then return ("%.1f kW"):format(w / 1e3) end
    return ("%d W"):format(math.floor(w + 0.5))
end

local function rads(r)
    return ("%.2f rad/s"):format(r or 0)
end

local function frequency(hz)
    return ("%.3f MHz"):format(hz / 1e6)
end

local WINDS = { "N", "NE", "E", "SE", "S", "SW", "W", "NW" }
local function wind(degrees)
    return WINDS[math.floor((degrees % 360) / 45 + 0.5) % 8 + 1]
end

------------------------------------------------------------------------ what the terminals share

-- key -> { value, time of the change }
local shared = readTable(CONFIG)
local DEFAULTS = { seal = false, limit = 0.1 }

local function setting(key)
    local s = shared[key]
    if s then return s[1] end
    return DEFAULTS[key]
end

local modem
for _, side in ipairs(rs.getSides()) do
    if peripheral.hasType(side, "modem") and not peripheral.call(side, "isWireless") then modem = side end
end

local function tell(message)
    if modem then
        message.protocol = PROTOCOL
        peripheral.call(modem, "transmit", CHANNEL, CHANNEL, message)
    end
end

local function change(key, value)
    shared[key] = { value, os.epoch("utc") }
    writeTable(CONFIG, shared)
    tell { shared = shared }
end

local function networkLoop()
    if modem then
        peripheral.call(modem, "open", CHANNEL)
        tell { hello = true }
    end
    while true do
        local _, _, channel, _, message = os.pullEventRaw("modem_message")
        if channel == CHANNEL and type(message) == "table" and message.protocol == PROTOCOL then
            if message.hello then tell { shared = shared } end
            if type(message.shared) == "table" then
                local new = false
                for key, default in pairs(DEFAULTS) do
                    local theirs, ours = message.shared[key], shared[key]
                    if type(theirs) == "table" and type(theirs[1]) == type(default) and type(theirs[2]) == "number"
                        and (not ours or theirs[2] > ours[2]) then
                        shared[key] = { theirs[1], theirs[2] }
                        new = true
                    end
                end
                if new then
                    writeTable(CONFIG, shared)
                    os.queueEvent("vault_refresh")
                end
            end
        end
    end
end

------------------------------------------------------------------------ measuring

local data = { radiation = {}, motion = {}, weather = {}, seismic = {}, networks = {}, meters = {}, diodes = {}, water = {}, radios = {}, reactors = {} }
local number = "--"
local log = readTable(LOG)
local notice -- what the last command answered, for a few seconds
local ready = false

local function note(level, text)
    table.insert(log, { clock(), level, text })
    while #log > MAX_LOG do table.remove(log, 1) end
    writeTable(LOG, log)
    if level == "!" then
        for _, name in ipairs { peripheral.find("speaker") } do pcall(name.playNote, "bit", 2, 6) end
    end
end

local function ask(name, method, ...)
    local result = table.pack(pcall(peripheral.call, name, method, ...))
    if result[1] then return table.unpack(result, 2, result.n) end
end

local function byLabel(a, b)
    if a.outside ~= b.outside then return not a.outside end
    if a.label ~= b.label then return a.label < b.label end
    return a.name < b.name
end

local function measure()
    local new = { radiation = {}, motion = {}, weather = {}, seismic = {}, networks = {}, meters = {}, diodes = {}, water = {}, radios = {}, reactors = {} }
    local tasks = {}
    local function task(f) tasks[#tasks + 1] = f end
    local function sensor(list, name, fill)
        task(function()
            local s = { name = name, label = ask(name, "getLabel") or "", outside = ask(name, "isOutside") or false }
            if s.label == "" then s.label = name:upper():gsub("_SENSOR", "") end
            if fill(s) then table.insert(list, s) end
        end)
    end
    local networks = {}
    for _, name in ipairs(peripheral.getNames()) do
        local kind = peripheral.getType(name)
        if kind == "radiation_sensor" then
            sensor(new.radiation, name, function(s)
                s.rate, s.peak, s.ground = ask(name, "getRadiation"), ask(name, "getPeak"), ask(name, "getContamination")
                return s.rate and s.peak and s.ground
            end)
        elseif kind == "motion_sensor" then
            sensor(new.motion, name, function(s)
                s.contacts = ask(name, "getContacts")
                return s.contacts
            end)
        elseif kind == "weather_sensor" then
            sensor(new.weather, name, function(s)
                s.now = ask(name, "getWeather")
                return s.now
            end)
        elseif kind == "seismic_sensor" then
            sensor(new.seismic, name, function(s)
                s.last = ask(name, "getLastEvent")
                return true
            end)
        elseif kind == "vault_door" then
            if not new.doorName then
                new.doorName = name
                task(function() new.door = ask(name, "getStatus") end)
            end
        elseif kind == "grid_storage" then
            task(function()
                local n = ask(name, "getNetwork")
                if n and n.id and not networks[n.id] then
                    networks[n.id] = true
                    table.insert(new.networks, n)
                end
            end)
        elseif kind == "electricity_meter" then
            task(function()
                local m = ask(name, "getStatus")
                if m and m.power then table.insert(new.meters, m) end
            end)
        elseif kind == "power_diode" then
            task(function()
                local p = ask(name, "getPower")
                if p then table.insert(new.diodes, { name = name, power = p }) end
            end)
        elseif kind == "water_purifier" then
            task(function()
                local w = ask(name, "getStatus")
                if w then table.insert(new.water, w) end
            end)
        elseif kind == "radio" then
            task(function()
                local r = ask(name, "getStatus")
                if r then
                    r.name = name
                    table.insert(new.radios, r)
                end
            end)
        elseif kind == "fission_reactor" then
            -- one in the vault; every panel stands for the same one
            if #new.reactors == 0 then
                new.reactors[1] = { name = name }
                task(function()
                    for k, v in pairs(ask(name, "getStatus") or {}) do new.reactors[1][k] = v end
                end)
            end
        end
    end
    if #tasks > 0 then parallel.waitForAll(table.unpack(tasks)) end
    if new.reactors[1] and not new.reactors[1].power then new.reactors = {} end
    for _, list in ipairs { new.radiation, new.motion, new.weather, new.seismic } do table.sort(list, byLabel) end
    table.sort(new.networks, function(a, b) return a.demand > b.demand end)
    table.sort(new.radios, function(a, b) return a.kind .. a.name < b.kind .. b.name end)
    table.sort(new.diodes, function(a, b) return a.name < b.name end)
    table.sort(new.meters, function(a, b) return a.name < b.name end)
    -- the highest inside and outside
    for _, s in ipairs(new.radiation) do
        local key = s.outside and "outside" or "inside"
        new[key] = math.max(new[key] or 0, s.rate)
    end
    new.hostiles, new.people = 0, 0
    for _, s in ipairs(new.motion) do
        for _, c in ipairs(s.contacts) do
            if c.kind == "monster" then new.hostiles = new.hostiles + 1 end
            if c.kind == "player" then new.people = new.people + 1 end
        end
    end
    return new
end

local function seal(why)
    note("!", "AUTO-SEAL: " .. why)
    ask(data.doorName, "lock")
    ask(data.doorName, "setAlarm", true)
end

-- Notes what changed since the last time, and seals the vault if that is wanted.
local function compare(old, new)
    local a, b = old.door, new.door
    if b then
        number = tostring(b.number)
        if a then
            if a.open ~= b.open then note(" ", b.open and "VAULT DOOR OPENED" or "VAULT DOOR CLOSED") end
            if a.locked ~= b.locked then note(" ", b.locked and "VAULT DOOR LOCKED" or "VAULT DOOR UNLOCKED") end
        end
    end
    local limit = setting("limit")
    if old.outside and new.outside and (old.outside >= limit) ~= (new.outside >= limit) then
        if new.outside >= limit then
            note("!", "SURFACE RADIATION " .. rads(new.outside))
            if setting("seal") and b and not b.locked then seal("RADIATION") end
        else
            note(" ", "SURFACE RADIATION BACK TO NORMAL")
        end
    end
    if old.inside and new.inside and (old.inside >= limit) ~= (new.inside >= limit) then
        note(new.inside >= limit and "!" or " ", new.inside >= limit and "RADIATION INSIDE THE VAULT " .. rads(new.inside) or "RADIATION INSIDE BACK TO NORMAL")
    end
    if (old.hostiles or 0) == 0 and new.hostiles > 0 then note("!", "HOSTILE CONTACTS: " .. new.hostiles) end
    local p, q = old.reactors[1], new.reactors[1]
    if p and q and p.scram ~= q.scram then
        note(q.scram and "!" or " ", q.scram and "REACTOR SCRAM: " .. q.trip or "REACTOR RESET")
    end
    local m, n = old.networks[1], new.networks[1]
    if m and n and n.capacity > 0 and m.capacity > 0 then
        local low, was = n.stored / n.capacity < 0.15, m.stored / m.capacity < 0.15
        if low ~= was then note(low and "!" or " ", low and "VAULT BATTERIES LOW" or "VAULT BATTERIES CHARGED AGAIN") end
    end
end

local function measureLoop()
    while true do
        local ok, new = pcall(measure)
        if ok then
            if ready then compare(data, new) elseif new.door then number = tostring(new.door.number) end
            data, ready = new, true
            os.queueEvent("vault_refresh")
        end
        -- once a second, and right after a command
        local timer = os.startTimer(1)
        repeat
            local event, id = os.pullEventRaw()
        until event == "vault_measure" or event == "timer" and id == timer
    end
end

local lastBlast = -100
local function blastLoop()
    while true do
        local event, _, magnitude, distance, bearing = os.pullEventRaw("seismic_event")
        -- several sensors feel the same one
        if event == "seismic_event" and os.clock() - lastBlast > 2 then
            lastBlast = os.clock()
            note("!", ("BLAST: MAGNITUDE %.1f, %d M %s"):format(magnitude, distance, wind(bearing)))
            if magnitude >= 3 and setting("seal") and data.door and not data.door.locked then seal("BLAST") end
            os.queueEvent("vault_refresh")
        end
    end
end

------------------------------------------------------------------------ drawing

-- a phosphor screen: text, dim text, warnings, alarms, background, bars
local TEXT, DIM, WARN, ALARM, BACK, BAR = colours.lime, colours.green, colours.yellow, colours.red, colours.black, colours.grey

local function phosphor(t)
    if t.isColour() then
        t.setPaletteColour(TEXT, 0x4dff7c)
        t.setPaletteColour(DIM, 0x1f9a48)
        t.setPaletteColour(WARN, 0xffc24a)
        t.setPaletteColour(ALARM, 0xff5544)
        t.setPaletteColour(BACK, 0x03110a)
        t.setPaletteColour(BAR, 0x0d3a1f)
    end
end

-- Basic computers show only black and white.
local function paint(t, colour, back)
    if t.isColour() then
        t.setTextColour(colour)
        t.setBackgroundColour(back or BACK)
    else
        local inverse = back and back ~= BACK and back ~= BAR
        t.setTextColour(inverse and colours.black or colours.white)
        t.setBackgroundColour(inverse and colours.white or colours.black)
    end
end

local function put(t, x, y, text, colour, back)
    t.setCursorPos(x, y)
    paint(t, colour or TEXT, back)
    t.write(text)
end

local function right(t, x, y, text, colour)
    put(t, x - #text + 1, y, text, colour)
end

local function clip(text, width)
    return #text > width and text:sub(1, math.max(0, width - 1)) .. "~" or text
end

local function gauge(t, x, y, width, share, colour)
    share = math.max(0, math.min(1, share or 0))
    local full = math.floor(share * width + 0.5)
    put(t, x, y, "[" .. ("="):rep(full), colour or TEXT, BAR)
    put(t, x + 1 + full, y, ("-"):rep(width - full) .. "]", DIM, BAR)
end

local function header(t, w, title)
    local text = ("---- VAULT %s CENTRAL CONTROL SYSTEM ----"):format(number)
    put(t, 1, 1, (" "):rep(w), BACK, TEXT)
    put(t, math.floor((w - #text) / 2) + 1, 1, text, BACK, TEXT)
    put(t, 2, 2, title, TEXT)
    right(t, w - 1, 2, clock(), DIM)
    put(t, 1, 3, ("-"):rep(w), DIM)
end

-- What is wrong right now, the worst first.
local function alerts()
    local out = {}
    local limit = setting("limit")
    local r = data.reactors[1]
    if (data.inside or 0) >= limit then out[#out + 1] = { "RADIATION INSIDE: " .. rads(data.inside), ALARM } end
    if data.hostiles and data.hostiles > 0 then out[#out + 1] = { "HOSTILE CONTACTS: " .. data.hostiles, ALARM } end
    if (data.outside or 0) >= limit then out[#out + 1] = { "SURFACE RADIATION: " .. rads(data.outside), ALARM } end
    if r and r.scram then out[#out + 1] = { "REACTOR SCRAM", ALARM } end
    local n = data.networks[1]
    if n and n.capacity > 0 and n.stored / n.capacity < 0.15 then out[#out + 1] = { "BATTERIES LOW", WARN } end
    if n and n.demand > 1 and n.delivered < n.demand * 0.95 then out[#out + 1] = { "POWER SHORTAGE", ALARM } end
    if data.door and data.door.open and (data.outside or 0) >= limit then out[#out + 1] = { "VAULT DOOR IS OPEN", ALARM } end
    return out
end

local function footer(t, w, h, hint)
    put(t, 1, h - 1, ("-"):rep(w), DIM)
    if notice and os.clock() < notice[3] then
        put(t, 2, h, clip(notice[1], w - 2), notice[2])
        return
    end
    local list = alerts()
    if #list > 0 then
        local a = list[math.floor(os.clock() / 3) % #list + 1]
        put(t, 2, h, clip("! " .. a[1] .. " !", w - 2), a[2])
    else
        put(t, 2, h, "ALL SYSTEMS NOMINAL", DIM)
    end
    if hint then right(t, w - 1, h, hint, DIM) end
end

local function say(text, colour)
    notice = { text, colour or TEXT, os.clock() + 4 }
end

local function doorText()
    local d = data.door
    if not d then return "NO CONTACT", WARN end
    if d.moving then return "MOVING", WARN end
    if d.locked then return "SEALED AND LOCKED", TEXT end
    return d.open and "OPEN" or "CLOSED, NOT LOCKED", d.open and WARN or TEXT
end

local function radiationColour(rate)
    return rate >= setting("limit") and ALARM or rate >= 0.01 and WARN or TEXT
end

local function weatherText(w)
    return ("%s, %d \176C, WIND %s %d M/S"):format(w.thundering and "THUNDERSTORM" or w.falling ~= "none" and w.falling:upper() or w.raining and "OVERCAST" or "CLEAR",
        math.floor(w.temperature + 0.5), wind(w.windFrom), math.floor(w.windSpeed + 0.5))
end

local function reactorText(r)
    if r.scram then return "SCRAM - " .. r.trip:upper(), ALARM end
    return ("%s, %s THERMAL"):format(r.auto and "AUTOMATIC" or "MANUAL", watts(r.power)), TEXT
end

-- The overview, from line 4 on; returns the first free line.
local function overview(t, w)
    local y = 5
    local function line(name, text, colour)
        put(t, 2, y, name, DIM)
        put(t, 15, y, clip(text, w - 15), colour)
        y = y + 1
    end
    line("VAULT DOOR", doorText())
    if data.inside then line("RADS INSIDE", rads(data.inside), radiationColour(data.inside)) end
    if data.outside then line("RADS OUTSIDE", rads(data.outside), radiationColour(data.outside)) end
    if data.weather[1] then line("SURFACE", weatherText(data.weather[1].now)) end
    if #data.motion > 0 then
        line("CONTACTS", ("%d PEOPLE, %d HOSTILE"):format(data.people, data.hostiles), data.hostiles > 0 and ALARM or TEXT)
    end
    local n = data.networks[1]
    if n then
        line("POWER", ("%s USED, %s ON OFFER"):format(watts(n.delivered), watts(n.supply)), n.demand > 1 and n.delivered < n.demand * 0.95 and ALARM or TEXT)
        if n.capacity > 0 then
            local share = n.stored / n.capacity
            put(t, 2, y, "BATTERIES", DIM)
            gauge(t, 15, y, 20, share, share < 0.15 and WARN or TEXT)
            put(t, 38, y, ("%d %%"):format(math.floor(share * 100 + 0.5)))
            y = y + 1
        end
    end
    if data.reactors[1] then line("REACTOR", reactorText(data.reactors[1])) end
    if data.water[1] then
        local p = data.water[1]
        line("WATER", ("%d BOTTLES%s"):format(p.tank, p.working and ", PURIFYING" or ""), p.power < 0.5 and WARN or TEXT)
    end
    if #data.radios > 0 then
        local on = {}
        for _, r in ipairs(data.radios) do
            if r.onAir and r.on then on[#on + 1] = r.broadcast and r.station or frequency(r.frequency) end
        end
        line("ON THE AIR", #on > 0 and table.concat(on, ", ") or "NOTHING")
    end
    return y
end

local function logLines(t, x, y, w, count)
    for i = math.max(1, #log - count + 1), #log do
        local e = log[i]
        put(t, x, y, e[1], DIM)
        put(t, x + #e[1] + 1, y, clip(e[3], w - #e[1] - 1), e[2] == "!" and ALARM or TEXT)
        y = y + 1
    end
    return y
end

local function sensorLines(t, x, y, w, last)
    for _, s in ipairs(data.radiation) do
        if y > last then break end
        put(t, x, y, clip(s.label, w - 13), s.outside and DIM or TEXT)
        right(t, x + w - 1, y, rads(s.rate), radiationColour(s.rate))
        y = y + 1
    end
    return y
end

local function drawBoard(m)
    m.setTextScale(1)
    local w, h = m.getSize()
    if w < 51 or h < 17 then
        m.setTextScale(0.5)
        w, h = m.getSize()
    end
    phosphor(m)
    local t = window.create(m, 1, 1, w, h, false)
    phosphor(t)
    paint(t, TEXT)
    t.clear()
    header(t, w, "VAULT STATUS")
    if w >= 68 then
        -- two columns: the overview, and every radiation sensor
        local wide = w - 28
        overview(t, wide)
        put(t, wide + 1, 4, "RADIATION SENSORS", DIM)
        sensorLines(t, wide + 1, 5, w - wide - 1, h - 3)
        local from = 16
        if h - 2 - from >= 1 then
            put(t, 2, from - 1, "LATEST EVENTS", DIM)
            logLines(t, 2, from, wide - 3, h - 1 - from)
        end
    else
        local y = overview(t, w)
        if h - 2 - y >= 2 then logLines(t, 2, y + 1, w - 3, h - 2 - y) end
    end
    footer(t, w, h)
    t.setVisible(true)
end

local function boardLoop()
    while true do
        if ready then
            for _, m in ipairs { peripheral.find("monitor") } do pcall(drawBoard, m) end
        end
        pause(1)
    end
end

------------------------------------------------------------------------ the terminal

local W, H = term.getSize()
local screen = window.create(term.current(), 1, 1, W, H, true)
local running = true
local page, selected, scroll = "menu", 1, 0
local buttons = {}

-- A line of input at the bottom. Returns nil if it was left empty.
local function prompt(label, hidden, limit)
    local text = ""
    while true do
        screen.setVisible(false)
        put(screen, 1, H, (" "):rep(W), TEXT)
        put(screen, 2, H, label .. "> ", WARN)
        local room = W - #label - 5
        local shown = hidden and ("*"):rep(#text) or text
        put(screen, #label + 4, H, shown:sub(-room), TEXT)
        screen.setCursorBlink(true)
        screen.setVisible(true)
        local event, a = os.pullEventRaw()
        if event == "char" and #text < (limit or 32) then
            text = text .. a
        elseif event == "paste" then
            text = (text .. a):sub(1, limit or 32)
        elseif event == "key" and a == keys.backspace then
            text = text:sub(1, -2)
        elseif event == "key" and (a == keys.enter or a == keys.numPadEnter) then
            screen.setCursorBlink(false)
            return text ~= "" and text or nil
        elseif event == "terminate" then
            screen.setCursorBlink(false)
            return nil
        end
    end
end

local function command_(name, method, ...)
    local result = table.pack(pcall(peripheral.call, name, method, ...))
    os.queueEvent("vault_measure")
    if not result[1] then
        say("ERROR: " .. tostring(result[2]):upper(), ALARM)
        return false
    end
    if result[2] == false then
        say("REFUSED" .. (result[3] and ": " .. tostring(result[3]):upper() or ""), ALARM)
        return false
    end
    return true
end

-- Each page has a title, whether its equipment is there, and a draw function that returns what can be done on it:
-- a list of { text, function }.
local pages = {}
local order = { "overview", "door", "radiation", "surface", "security", "power", "reactor", "water", "radio", "log", "system" }

pages.overview = {
    title = "STATUS OVERVIEW",
    draw = function(t)
        overview(t, W)
        return {}
    end,
}

pages.door = {
    title = "VAULT DOOR",
    there = function() return data.door end,
    draw = function(t)
        local d, name = data.door, data.doorName
        local text, colour = doorText()
        put(t, 2, 5, "STATE", DIM)
        put(t, 15, 5, text, colour)
        put(t, 2, 6, "ACCESS CODE", DIM)
        put(t, 15, 6, d.code and "SET" or "NONE", d.code and TEXT or WARN)
        if not gate then
            put(t, 2, 7, "AUTO-SEAL", DIM)
            put(t, 15, 7, setting("seal") and ("ON: BLASTS, OR %s OUTSIDE"):format(rads(setting("limit"))) or "OFF", setting("seal") and TEXT or WARN)
        elseif d.locked and not d.code then
            put(t, 2, 8, "WITHOUT AN ACCESS CODE, THIS TERMINAL CANNOT", WARN)
            put(t, 2, 9, "UNLOCK THE VAULT. ASK SOMEONE INSIDE.", WARN)
        end
        local actions = {}
        local function code(label)
            return prompt(label or "ACCESS CODE", true, 16)
        end
        if d.locked then
            if d.code or not gate then
                actions[#actions + 1] = { "UNLOCK", function()
                    local c = d.code and code() or nil
                    if d.code and not c then return end
                    if command_(name, "unlock", c) then say("VAULT DOOR UNLOCKED") elseif gate then note("!", "WRONG CODE AT THE GATE") end
                end }
                actions[#actions + 1] = { "UNLOCK AND OPEN", function()
                    local c = d.code and code() or nil
                    if d.code and not c then return end
                    if command_(name, "unlock", c) then
                        if command_(name, "open") then say("STAND CLEAR OF THE DOOR", WARN) end
                    elseif gate then
                        note("!", "WRONG CODE AT THE GATE")
                    end
                end }
            end
        else
            actions[#actions + 1] = { d.open and "CLOSE" or "OPEN", function()
                if command_(name, d.open and "close" or "open") then say("STAND CLEAR OF THE DOOR", WARN) end
            end }
            if d.code or not gate then
                actions[#actions + 1] = { "CLOSE AND LOCK", function()
                    if command_(name, "lock") then say("VAULT SEALED") end
                end }
            end
        end
        if not gate then
            actions[#actions + 1] = { d.code and "CHANGE ACCESS CODE" or "SET ACCESS CODE", function()
                local old
                if d.code then
                    old = code("OLD CODE")
                    if not old then return end
                end
                local new = code("NEW CODE (EMPTY: NONE)")
                if command_(name, "setCode", new or "", old) then say(new and "ACCESS CODE SET" or "ACCESS CODE REMOVED") end
            end }
            actions[#actions + 1] = { "AUTO-SEAL " .. (setting("seal") and "OFF" or "ON"), function()
                change("seal", not setting("seal"))
                note(" ", "AUTO-SEAL " .. (setting("seal") and "ON" or "OFF"))
            end }
        end
        return actions
    end,
}

pages.radiation = {
    title = "RADIATION SENSORS",
    there = function() return #data.radiation > 0 end,
    draw = function(t)
        put(t, 2, 4, "SENSOR", DIM)
        right(t, 32, 4, "NOW", DIM)
        right(t, 41, 4, "PEAK", DIM)
        right(t, 50, 4, "GROUND", DIM)
        local rows = H - 9
        scroll = math.max(0, math.min(scroll, #data.radiation - rows))
        for i = 1, math.min(rows, #data.radiation) do
            local s = data.radiation[i + scroll]
            local y = 4 + i
            put(t, 2, y, clip(s.label, 18), s.outside and DIM or TEXT)
            right(t, 32, y, ("%.2f"):format(s.rate), radiationColour(s.rate))
            right(t, 41, y, ("%.2f"):format(s.peak), radiationColour(s.peak))
            right(t, 50, y, ("%.2f"):format(s.ground), radiationColour(s.ground))
        end
        put(t, 2, H - 4, ("RAD/S. DIM: OUTSIDE. %d SENSORS%s"):format(#data.radiation, #data.radiation > rows and ", PAGE UP/DOWN" or ""), DIM)
        return {
            { "RESET PEAKS", function()
                for _, s in ipairs(data.radiation) do ask(s.name, "resetPeak") end
            end },
            { ("ALARM FROM %s"):format(rads(setting("limit"))), function()
                local v = tonumber(prompt("RAD/S", false, 8) or "")
                if v and v > 0 then change("limit", v) end
            end },
        }
    end,
}

pages.surface = {
    title = "SURFACE CONDITIONS",
    there = function() return #data.weather + #data.seismic > 0 end,
    draw = function(t)
        local y = 5
        for _, s in ipairs(data.weather) do
            local w = s.now
            put(t, 2, y, s.label, DIM)
            put(t, 2, y + 1, weatherText(w))
            put(t, 2, y + 2, ("WIND FROM %d\176, LIGHT %d OF 15"):format(math.floor(w.windFrom + 0.5), w.skyLight))
            y = y + 4
        end
        if data.outside then
            put(t, 2, y, "RADIATION", DIM)
            put(t, 15, y, rads(data.outside), radiationColour(data.outside))
            put(t, 2, y + 1, (data.outside >= setting("limit")) and "DO NOT LEAVE THE VAULT WITHOUT PROTECTION" or "SAFE TO GO OUT", radiationColour(data.outside))
            y = y + 3
        end
        for _, s in ipairs(data.seismic) do
            put(t, 2, y, "LAST BLAST", DIM)
            local e = s.last
            put(t, 15, y, e and ("M %.1f, %d M %s, %d S AGO"):format(e.magnitude, e.distance, wind(e.bearing), e.age) or "NONE", e and WARN or TEXT)
            y = y + 1
        end
        return {}
    end,
}

pages.security = {
    title = "SECURITY",
    there = function() return #data.motion > 0 or data.door end,
    draw = function(t)
        local y = 5
        for _, s in ipairs(data.motion) do
            if y > H - 6 then break end
            put(t, 2, y, clip(s.label, 24), DIM)
            if #s.contacts == 0 then put(t, 27, y, "CLEAR") end
            y = y + 1
            for i, c in ipairs(s.contacts) do
                if y > H - 6 or i > 5 then break end
                put(t, 4, y, clip(c.name, 22), c.kind == "monster" and ALARM or TEXT)
                put(t, 27, y, c.kind:upper(), c.kind == "monster" and ALARM or DIM)
                right(t, 48, y, ("%d M"):format(c.distance), TEXT)
                y = y + 1
            end
        end
        if #data.motion == 0 then put(t, 2, 5, "NO MOTION SENSORS", DIM) end
        if not data.doorName then return {} end
        return {
            { "ALARM ON", function() ask(data.doorName, "setAlarm", true) note("!", "ALARM") end },
            { "ALARM OFF", function() ask(data.doorName, "setAlarm", false) end },
        }
    end,
}

pages.power = {
    title = "POWER",
    there = function() return #data.networks + #data.meters > 0 end,
    draw = function(t)
        local y = 5
        for i, n in ipairs(data.networks) do
            if y > H - 5 then break end
            put(t, 2, y, i == 1 and "VAULT SUPPLY" or "RESERVE", DIM)
            put(t, 15, y, ("USED %s, OFFER %s, %d V"):format(watts(n.delivered), watts(n.supply), math.floor(n.volts + 0.5)),
                n.demand > 1 and n.delivered < n.demand * 0.95 and ALARM or TEXT)
            if n.capacity > 0 then
                gauge(t, 15, y + 1, 18, n.stored / n.capacity, n.stored / n.capacity < 0.15 and WARN or TEXT)
                put(t, 36, y + 1, ("%.1f/%.1f kWh"):format(n.stored / 1000, n.capacity / 1000))
                local flow = n.charging - n.discharging
                put(t, 15, y + 2, flow > 1 and "CHARGING WITH " .. watts(flow) or flow < -1 and "DISCHARGING WITH " .. watts(-flow) or "STEADY", DIM)
                y = y + 2
            end
            y = y + 2
        end
        for _, d in ipairs(data.diodes) do
            if y > H - 3 then break end
            put(t, 2, y, "RESERVE TO VAULT", DIM)
            put(t, 20, y, d.power > 5 and watts(d.power) or "STAND-BY", d.power > 5 and WARN or TEXT)
            y = y + 1
        end
        for _, m in ipairs(data.meters) do
            if y > H - 3 then break end
            put(t, 2, y, clip(m.name ~= "" and m.name or "METER", 16), DIM)
            put(t, 20, y, ("%s, %.1f kWh"):format(watts(m.power), m.energy / 1000))
            y = y + 1
        end
        return {}
    end,
}

pages.reactor = {
    title = "FISSION REACTOR",
    there = function() return #data.reactors > 0 end,
    draw = function(t)
        local r = data.reactors[1]
        local text, colour = reactorText(r)
        local function line(y, name, value, c)
            put(t, 2, y, name, DIM)
            put(t, 15, y, clip(value, W - 15), c)
        end
        line(5, "STATE", text, colour)
        line(6, "POWER", "")
        gauge(t, 15, 6, 20, r.power / r.nominal)
        put(t, 38, 6, watts(r.power))
        line(7, "SETPOINT", watts(r.setpoint))
        line(8, "CONTROL RODS", ("%d %% IN"):format(math.floor(r.rods * 100 + 0.5)))
        line(9, "FUEL", ("%d \176C"):format(r.fuelTemperature), r.fuelTemperature > 1200 and ALARM or TEXT)
        line(10, "WATER", ("%d \176C, %d KG"):format(r.waterTemperature, r.water))
        line(11, "PRESSURE", ("%.1f BAR"):format(r.pressure))
        if r.scram then
            return { { "RESET", function()
                if command_(r.name, "reset") then say("REACTOR RESET; GIVE IT A POWER") end
            end } }
        end
        return {
            { "SCRAM", function() if command_(r.name, "scram") then say("CONTROL RODS DROPPED", ALARM) end end },
            { "SET POWER", function()
                local p = tonumber(prompt("KILOWATTS THERMAL", false, 8) or "")
                if p and p > 0 then command_(r.name, "setPower", p * 1000) end
            end },
        }
    end,
}

pages.water = {
    title = "WATER SUPPLY",
    there = function() return #data.water > 0 end,
    draw = function(t)
        for i, p in ipairs(data.water) do
            local y = 1 + i * 4
            put(t, 2, y, "CLEAN WATER", DIM)
            put(t, 15, y, ("%d BOTTLES"):format(p.tank))
            put(t, 2, y + 1, "PURIFIER", DIM)
            put(t, 15, y + 1, p.power < 0.5 and "NO POWER" or p.working and ("WORKING, %d %%"):format(p.progress * 100) or p.pumping and "PUMPING" or "STAND-BY", p.power < 0.5 and WARN or TEXT)
            put(t, 2, y + 2, "FILTERED OUT", DIM)
            put(t, 15, y + 2, ("%.1f RADS"):format(p.removedRads))
        end
        return {}
    end,
}

local station = 1
pages.radio = {
    title = "COMMUNICATIONS",
    there = function() return #data.radios > 0 end,
    draw = function(t)
        station = math.max(1, math.min(station, #data.radios))
        for i, r in ipairs(data.radios) do
            local y = 4 + i
            if y > 9 then break end
            put(t, 2, y, (i == station and "> " or "  ") .. clip(r.model, 19), i == station and TEXT or DIM)
            put(t, 24, y, frequency(r.frequency) .. " " .. r.mode, i == station and TEXT or DIM)
            right(t, W - 1, y, not r.powered and "NO POWER" or not r.on and "OFF" or r.onAir and "ON AIR" or "READY", not r.powered and WARN or r.onAir and r.on and ALARM or TEXT)
        end
        local r = data.radios[station]
        put(t, 2, 10, r.broadcast and "STATION" or "CALLSIGN", DIM)
        put(t, 15, 10, r.station ~= "" and clip(r.station, W - 16) or "-")
        if not r.broadcast then
            put(t, 2, 11, "MESSAGE", DIM)
            put(t, 15, 11, r.text ~= "" and clip(r.text, W - 16) or "-")
        end
        local actions = {}
        local function add(text, f) actions[#actions + 1] = { text, f } end
        if #data.radios > 1 then add("NEXT RADIO", function() station = station % #data.radios + 1 end) end
        add("TUNE", function()
            local f = tonumber((string.gsub(prompt("MHZ", false, 12) or "", ",", ".")))
            if f and f > 0 then command_(r.name, "setFrequency", f * 1e6) end
        end)
        add(r.on and "OFF" or "ON", function() command_(r.name, "setOn", not r.on) end)
        add(r.onAir and "STOP SENDING" or r.broadcast and "GO ON AIR" or "REPEAT MESSAGE", function() command_(r.name, "setOnAir", not r.onAir) end)
        if r.broadcast then
            add("RENAME", function()
                local n = prompt("STATION", false, 32)
                if n then command_(r.name, "setStation", n) end
            end)
        else
            add("MESSAGE", function()
                local n = prompt("MESSAGE", false, 200)
                if n then command_(r.name, "setMessage", n, 60) end
            end)
            add("MODE", function()
                local n = prompt("MODE (FM, USB, LSB, CW...)", false, 8)
                if n then command_(r.name, "setMode", n) end
            end)
            add("EMERGENCY CALL", function()
                local text = ("THIS IS VAULT %s. %s. WE ARE LISTENING ON THIS FREQUENCY."):format(number,
                    (data.outside or 0) >= setting("limit") and "RADIATION OUTSIDE, SEEK SHELTER" or "SURVIVORS ARE WELCOME")
                if command_(r.name, "setMessage", text, 60) and command_(r.name, "setOnAir", true) then
                    note("!", "EMERGENCY CALL ON " .. frequency(r.frequency))
                    say("EMERGENCY CALL EVERY MINUTE", WARN)
                end
            end)
        end
        return actions
    end,
}

pages.log = {
    title = "EVENT LOG",
    draw = function(t)
        local rows = H - 7
        scroll = math.max(0, math.min(scroll, #log - rows))
        if #log == 0 then put(t, 2, 5, "NOTHING HAS HAPPENED YET", DIM) end
        for i = 1, math.min(rows, #log) do
            local e = log[#log - i + 1 - scroll]
            put(t, 2, 4 + i, e[1], DIM)
            put(t, 16, 4 + i, clip(e[3], W - 16), e[2] == "!" and ALARM or TEXT)
        end
        return { { "CLEAR LOG", function()
            log = {}
            writeTable(LOG, log)
        end } }
    end,
}

pages.system = {
    title = "SYSTEM",
    draw = function(t)
        local names = peripheral.getNames()
        local function line(y, name, value)
            put(t, 2, y, name, DIM)
            put(t, 15, y, value)
        end
        line(5, "TERMINAL", ("%s (NO. %d)"):format(role:upper(), os.getComputerID()))
        line(6, "SOFTWARE", "VAULT CONTROL " .. VERSION)
        line(7, "NETWORK", modem and ("%d DEVICES"):format(#names) or "NO MODEM")
        line(8, "STATUS BOARD", board and ("%d MONITORS"):format(select("#", peripheral.find("monitor"))) or "ELSEWHERE")
        line(9, "SENSORS", ("%d RADIATION, %d MOTION"):format(#data.radiation, #data.motion))
        return {
            { "RENAME A SENSOR", function()
                local from = prompt("SENSOR", false, 24)
                if not from then return end
                for _, list in ipairs { data.radiation, data.motion, data.weather, data.seismic } do
                    for _, s in ipairs(list) do
                        if s.label:lower() == from:lower() or s.name == from then
                            local to = prompt("NEW NAME", false, 24)
                            if to then ask(s.name, "setLabel", to:upper()) end
                            return
                        end
                    end
                end
                say("NO SUCH SENSOR", WARN)
            end },
            { "EXIT TO SHELL", function() running = false end },
        }
    end,
}

local function there(name)
    local p = pages[name]
    return not p.there or p.there()
end

local function visible()
    local out = {}
    for _, name in ipairs(order) do
        -- outside, only what one needs there
        if not gate or name == "door" or name == "surface" then out[#out + 1] = name end
    end
    return out
end

local function draw()
    screen.setVisible(false)
    paint(screen, TEXT)
    screen.clear()
    screen.setCursorBlink(false)
    buttons = {}
    if page == "menu" or not there(page) then
        page = "menu"
        header(screen, W, ({ gate = "ENTRANCE", door = "DOOR CONTROL", overseer = "OVERSEER ACCESS" })[role] or role:upper() .. " TERMINAL")
        local list = visible()
        selected = math.max(1, math.min(selected, #list))
        for i, name in ipairs(list) do
            local here = there(name)
            local y = 4 + i
            local text = (" %s %s "):format(i == selected and ">" or " ", pages[name].title)
            put(screen, 2, y, text .. (" "):rep(28 - #text), i == selected and BACK or here and TEXT or DIM, i == selected and (here and TEXT or DIM) or BACK)
            if not here then put(screen, 31, y, "NOT INSTALLED", DIM) end
            buttons[#buttons + 1] = { 2, y, W - 1, function() selected = i if there(name) then page, selected, scroll = name, 1, 0 end end }
        end
        footer(screen, W, H, "ARROWS, ENTER")
    else
        header(screen, W, pages[page].title)
        local actions = pages[page].draw(screen)
        table.insert(actions, { "BACK", function() page, selected, scroll = "menu", 1, 0 end })
        selected = math.max(1, math.min(selected, #actions))
        -- along the bottom, wrapped
        local rows, x = { {} }, 2
        for i, a in ipairs(actions) do
            local text = "[" .. a[1] .. "]"
            if x + #text > W then rows[#rows + 1], x = {}, 2 end
            table.insert(rows[#rows], { x, text, i })
            x = x + #text + 1
        end
        for r, row in ipairs(rows) do
            local y = H - 2 - #rows + r
            put(screen, 1, y, (" "):rep(W))
            for _, b in ipairs(row) do
                local on = b[3] == selected
                put(screen, b[1], y, b[2], on and BACK or TEXT, on and TEXT or BACK)
                buttons[#buttons + 1] = { b[1], y, b[1] + #b[2] - 1, actions[b[3]][2] }
            end
        end
        footer(screen, W, H)
    end
    screen.setVisible(true)
end

local function boot()
    paint(screen, TEXT)
    screen.clear()
    local y = 2
    local function line(text, colour)
        put(screen, 2, y, text, colour)
        y = y + 1
        pause(0.15)
    end
    line("VAULT CONTROL SYSTEM " .. VERSION)
    line("UNDERGROUND SHELTER OPERATING SYSTEM", DIM)
    y = y + 1
    line("MEMORY CHECK ........ 64K OK")
    line("NETWORK ............. " .. (modem and "OK" or "NOT FOUND"), modem and TEXT or WARN)
    local waited = 0
    while not ready and waited < 20 do
        pause(0.25)
        waited = waited + 1
    end
    line("VAULT DOOR .......... " .. (data.door and "OK" or "NOT FOUND"), data.door and TEXT or WARN)
    line(("SENSORS ............. %d"):format(#data.radiation + #data.motion + #data.weather + #data.seismic))
    y = y + 1
    line("WELCOME TO VAULT " .. number .. ".")
    pause(1)
end

local function terminalLoop()
    phosphor(term.current())
    phosphor(screen)
    boot()
    while running do
        local ok, problem = pcall(draw)
        if not ok then
            page = "menu"
            say("ERROR: " .. tostring(problem):upper(), ALARM)
        end
        local event, a, b, c = os.pullEventRaw()
        local action
        if event == "terminate" and not gate then
            running = false
        elseif event == "term_resize" then
            W, H = term.getSize()
            screen.reposition(1, 1, W, H)
        elseif event == "mouse_click" then
            for _, z in ipairs(buttons) do
                if c == z[2] and b >= z[1] and b <= z[3] then action = z[4] end
            end
        elseif event == "mouse_scroll" then
            scroll = scroll + a
        elseif event == "key" then
            if a == keys.up or a == keys.left then
                selected = selected > 1 and selected - 1 or #buttons
            elseif a == keys.down or a == keys.right or a == keys.tab then
                selected = selected < #buttons and selected + 1 or 1
            elseif a == keys.pageDown then
                scroll = scroll + H - 9
            elseif a == keys.pageUp then
                scroll = scroll - H + 9
            elseif a == keys.backspace then
                page, selected, scroll = "menu", 1, 0
            elseif (a == keys.enter or a == keys.numPadEnter) and buttons[selected] then
                action = buttons[selected][4]
            end
        end
        if action then
            local fine, why = pcall(action)
            if not fine then say("ERROR: " .. tostring(why):upper(), ALARM) end
        end
    end
end

local loops = { measureLoop, networkLoop, blastLoop }
if board then loops[#loops + 1] = boardLoop end
if command == "board" then
    print("Showing the vault's status on the monitors. Ctrl+T ends it.")
    loops[#loops + 1] = function() repeat until os.pullEventRaw("terminate") == "terminate" end
else
    loops[#loops + 1] = terminalLoop
end
parallel.waitForAny(table.unpack(loops))

-- the colours and the screen the shell knows
local t = term.current()
for i = 0, 15 do
    t.setPaletteColour(2 ^ i, term.nativePaletteColour(2 ^ i))
end
term.setTextColour(colours.white)
term.setBackgroundColour(colours.black)
term.clear()
term.setCursorPos(1, 1)
