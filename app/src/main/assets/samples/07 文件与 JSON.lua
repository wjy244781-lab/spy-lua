-- 写入私有工作区。在工具 → 文件中查看记录
local path = "设备记录.jsonl"
local record = {
    time = clock.format(),
    battery = device.battery().percent,
    free = device.storage().availableBytes,
    network = device.network().type
}
file.append(path, json.encode(record) .. "\n")
log("记录已追加", path, file.stat(path).size, "字节")
for _, item in ipairs(file.list()) do
    log(item.name, item.isDir and "目录" or "文件")
end
