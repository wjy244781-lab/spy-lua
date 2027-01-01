-- 仅在你确认后访问示例站点，无需开启无障碍服务
local url = dialog.input("输入 HTTPS 网址", "https://example.com/", "网络请求")
if not url or url == "" then return end
local ok, result = pcall(http.get, url, {timeout=10000})
if not ok then
    log("请求未完成", result)
    return
end
log("HTTP", result.status, "字节数", result.size)
log("内容类型", result.headers["content-type"] or "未知")
if result.status >= 300 and result.status < 400 then
    log("此站点要求重定向。请检查目标网址后再次请求。")
end
