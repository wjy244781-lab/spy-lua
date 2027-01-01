-- 无需无障碍权限。工具 → 脚本数据库可查看或删除本示例库。
local name = "demo_notes"
local result = db.transaction(name, {
    {sql = "CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY, title TEXT NOT NULL, created TEXT)"},
    {sql = "INSERT INTO notes(title, created) VALUES (?, ?)", args = {"今天的记录", clock.format()}}
})
log("新增记录编号", result[2].rowid)
local rows, more = db.query(name, "SELECT id, title, created FROM notes WHERE id > ? ORDER BY id DESC", {0}, 5)
for _, row in ipairs(rows) do
    log(row.id, row.title, row.created)
end
if more then log("只展示最近 5 条") end
for _, item in ipairs(db.list()) do
    log(item.name, item.size, "字节")
end
