-- Only this bundled prelude receives the binary host bridge and the text loader.
local host, compile = _host, load
_host, load, dofile, loadfile, collectgarbage, warn, string.dump = nil, nil, nil, nil, nil, nil, nil
local pack, unpack, concat, unpackTable = string.pack, string.unpack, table.concat, table.unpack
local null = setmetatable({}, {__tostring = function() return "null" end})
local objects = setmetatable({}, {__mode = "k"})
local function write(v, out, depth)
    local kind = type(v)
    if v == null then
        out[#out + 1] = "N"
    elseif kind == "boolean" then
        out[#out + 1] = v and "T" or "F"
    elseif kind == "string" then
        out[#out + 1] = "S" .. pack(">s4", v)
    elseif kind == "number" then
        if math.type(v) == "integer" then
            out[#out + 1] = "I" .. pack(">i8", v)
        else
            out[#out + 1] = "D" .. pack(">d", v)
        end
    elseif kind == "table" and depth < 18 then
        local count, keys, top = 0, 0, 0
        for key in next, v do
            count = count + 1
            if type(key) == "string" then keys = keys + 1
            elseif math.type(key) == "integer" and key >= 1 then top = math.max(top, key)
            else error("表键必须为字符串或连续正整数", 3) end
        end
        assert(count <= 1024, "表长度超过 1024")
        if keys > 0 or (count == 0 and objects[v]) then
            assert(keys == count, "对象和数组不能混合")
            out[#out + 1] = "O" .. pack(">I4", count)
            for key, value in next, v do
                write(key, out, depth + 1)
                write(value, out, depth + 1)
            end
        else
            assert(count == top, "数组下标不连续，空值请用 json.null")
            out[#out + 1] = "A" .. pack(">I4", count)
            for i = 1, count do write(v[i], out, depth + 1) end
        end
    else
        error("参数类型无效或嵌套过深", 3)
    end
end

local function read(data, index)
    local tag = data:sub(index, index)
    index = index + 1
    if tag == "N" then return null, index end
    if tag == "S" then return unpack(">s4", data, index) end
    if tag == "I" then return unpack(">i8", data, index) end
    if tag == "D" then return unpack(">d", data, index) end
    if tag == "T" or tag == "F" then return tag == "T", index end
    if tag == "A" or tag == "O" then
        local count, pos = unpack(">I4", data, index)
        local result = {}
        if tag == "O" then objects[result] = true end
        for i = 1, count do
            local key = i
            if tag == "O" then key, pos = read(data, pos) end
            result[key], pos = read(data, pos)
        end
        return result, pos
    end
    error("无效响应")
end

local function call(op, ...)
    local parts = {pack(">s4", op)}
    write({...}, parts, 0)
    local data = host(concat(parts))
    local result = read(data, 1)
    if type(result) == "string" then error(result, 2) end
    return unpackTable(result)
end

local functions = [[
    tap swipe longPress multitouch back home recents runApp currentPackage
    existsText clickText waitText existsId clickId waitId existsDesc clickDesc waitDesc
    inputText setScreenSize getScreenSize getColor getPixel compareColor findColor
    findMultiColor findImage ocr clickOcr sleep
]]
for op in functions:gmatch("%S+") do
    _G[op] = function(...) return call(op, ...) end
end
for _, op in ipairs(call("exports")) do
    local group, name = op:match("^(%a+)%.(%w+)$")
    if group then
        _G[group] = _G[group] or {}
        _G[group][name] = function(...) return call(op, ...) end
    else
        _G[op] = function(...) return call(op, ...) end
    end
end
json.null = null
function json.object(t)
    t = t or {}
    assert(type(t) == "table")
    objects[t] = true
    return t
end

function log(...)
    local rows = {}
    for i = 1, select("#", ...) do rows[i] = tostring(select(i, ...)) end
    call("log", concat(rows, "\t"))
end
print = log
mSleep, nLog, toast = sleep, log, system.toast
function isColor(x, y, color, similarity)
    return compareColor(x, y, color, similarity or 90)
end
function multiColor(points, similarity)
    assert(type(points) == "table" and #points > 0, "请提供比色点")
    local positions = {}
    for i, point in ipairs(points) do positions[i] = {point[1], point[2]} end
    local values = getColors(positions)
    local level = similarity or 90
    assert(level >= 0 and level <= 100, "相似度范围为 0 到 100")
    local tolerance = math.floor((1 - (level > 1 and level / 100 or level)) * 255 + 1e-9)
    for i, color in ipairs(values) do
        local expected = math.tointeger(points[i][3])
        assert(expected and expected >= 0 and expected <= 0xffffff, "颜色需为 RGB 整数")
        for shift = 0, 16, 8 do
            if math.abs(((color >> shift) & 255) - ((expected >> shift) & 255)) > tolerance then return false end
        end
    end
    return true
end

function showConfig(fields, options)
    assert(type(fields) == "table" and #fields >= 1 and #fields <= 12, "请配置 1 到 12 个参数")
    if options ~= nil then
        assert(type(options) == "table", "showConfig 的第二个参数应为选项表")
        if next(options) == nil then options = nil end
    end
    local result = call("config", {"form", fields, options})
    return result
end

dialog = dialog or {}
local function prompt(kind, message, title, initial)
    assert(type(message) == "string", "dialog." .. kind .. " 的消息应为字符串")
    if title == nil then title = "" end
    local result = call("config", {kind, message, title, initial})
    return result
end
function dialog.alert(message, title)
    return prompt("alert", message, title) == true
end
function dialog.confirm(message, title)
    return prompt("confirm", message, title) == true
end
function dialog.input(message, initial, title)
    return prompt("input", message, title, initial)
end

local loaded, pending = {}, {}
function require(name)
    assert(type(name) == "string", "模块名必须是字符串")
    if loaded[name] ~= nil then return loaded[name] end
    assert(not pending[name], "循环引用模块 " .. name)
    local src, file = call("module", name)
    local fn = assert(compile(src, "@" .. file, "t"))
    pending[name] = true
    local ok, result = pcall(fn, name)
    pending[name] = nil
    if not ok then error(result, 2) end
    if result == nil then result = true end
    loaded[name] = result
    return result
end
