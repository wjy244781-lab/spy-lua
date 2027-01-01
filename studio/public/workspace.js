import { validateAppConfig, validateCode, validateImage, validateName } from './rules.js'
import { examples } from './catalog.js'

const DB = 'spy-studio'
const STORE = 'scripts'
const MAX_IMAGES = 16

export function normalizeProject({ name, code, images = [], app }) {
  validateName(name)
  validateCode(code)
  if (!Array.isArray(images) || images.length > MAX_IMAGES) throw new Error('每个脚本最多添加 16 张模板')
  const names = new Set()
  const templates = images.map(({ name, data }) => {
    validateName(name, '.png')
    if (names.has(name.toLowerCase())) throw new Error('模板文件名重复')
    names.add(name.toLowerCase())
    return { name, data: validateImage(data) }
  })
  const result = { name, code: code.replace(/\r\n?/g, '\n'), images: templates }
  if (app !== undefined) result.app = validateAppConfig(app)
  return result
}

export function availableName(name, items) {
  const occupied = new Set(items.map(item => item.name.toLowerCase()))
  const suffix = name.slice(-4)
  const stem = name.slice(0, -4)
  for (let i = 2; occupied.has(name.toLowerCase()); i++) {
    const end = `-${i}${suffix}`
    name = stem.slice(0, 80 - end.length) + end
  }
  return name
}

function transaction(db, mode, run) {
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORE, mode)
    let result
    tx.oncomplete = () => resolve(result)
    tx.onabort = () => reject(tx.error || new Error('本地工作区写入失败'))
    run(tx.objectStore(STORE), data => { result = data }, error => {
      reject(error)
      tx.abort()
    })
  })
}

export async function openWorkspace() {
  const db = await new Promise((resolve, reject) => {
    const request = indexedDB.open(DB, 1)
    request.onupgradeneeded = () => {
      const store = request.result.createObjectStore(STORE, { keyPath: 'id' })
      store.createIndex('names', 'normalized', { unique: true })
      const project = normalizeProject(examples[0])
      store.add({ ...project, id: crypto.randomUUID(), normalized: project.name.toLowerCase(), revision: 1 })
    }
    request.onerror = () => reject(new Error('浏览器存储不可用，请启用 IndexedDB 并刷新'))
    request.onsuccess = () => resolve(request.result)
  })
  db.onversionchange = () => db.close()
  return {
    list: () => transaction(db, 'readonly', (store, done) => {
      const rows = []
      const request = store.index('names').openCursor()
      request.onsuccess = () => {
        const cursor = request.result
        if (!cursor) return done(rows)
        const { id, name } = cursor.value
        rows.push({ id, name })
        cursor.continue()
      }
    }),
    get: id => transaction(db, 'readonly', (store, done, fail) => {
      store.get(id).onsuccess = event => {
        const current = event.target.result
        if (!current) return fail(new Error('该脚本已在其他窗口删除，请刷新'))
        done(current)
      }
    }),
    async save(input, remove = false) {
      const project = normalizeProject(input)
      const { id = crypto.randomUUID(), revision = 0 } = input
      const normalized = project.name.toLowerCase()
      return transaction(db, 'readwrite', (store, done, fail) => {
        store.get(id).onsuccess = event => {
          const current = event.target.result
          if ((current?.revision ?? 0) !== revision) return fail(new Error('脚本已在其他窗口更改，请导出当前内容再刷新'))
          if (remove) return store.delete(id)
          store.index('names').getKey(normalized).onsuccess = event => {
            if (event.target.result && event.target.result !== id) return fail(new Error('已有同名脚本'))
            const next = { ...project, id, revision: revision + 1, normalized }
            store.put(next)
            done(next)
          }
        }
      })
    }
  }
}
