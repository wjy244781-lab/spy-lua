// Shared by the IDE and the Node bridge. Keep byte limits in sync with Android.
export function validateName(name, suffix = '.lua') {
  if (typeof name !== 'string' || !name.endsWith(suffix) || name !== name.trim() ||
      name.startsWith('.') || /[\\/:*?"<>|\u0000-\u001f\u007f-\u009f]/.test(name) ||
      name.length > 80 || name.length <= suffix.length ||
      /^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])\./i.test(name)) {
    throw new Error(`请使用有效的 ${suffix} 文件名，最多 80 个字符，不含路径或特殊符号`)
  }
  return name
}

export function validateCode(code) {
  if (typeof code !== 'string' || code.includes('\0') || new TextEncoder().encode(code).length > 256 * 1024) {
    throw new Error('脚本必须是 UTF-8 文本且不能超过 256 KiB')
  }
  return code
}

export function validateImage(data) {
  if (typeof data !== 'string' || data.length < 60 || data.length > 2_000_000 || data.length % 4 !== 0 ||
      !data.startsWith('iVBORw0KGgoAAAANSUhEUg') || !/^[a-zA-Z0-9+/]*={0,2}$/.test(data)) {
    throw new Error('请使用小于 1.5 MB 的 PNG 图片，可尝试缩小选区')
  }
  const header = Uint8Array.from(atob(data.slice(0, 32)), char => char.charCodeAt(0))
  const png = new DataView(header.buffer)
  const width = png.getUint32(16), height = png.getUint32(20)
  if (!width || !height || width > 8192 || height > 8192 || width * height > 4_000_000) {
    throw new Error('图片尺寸无效或超过 400 万像素')
  }
  return data
}

export function validateAppConfig(config) {
  const { applicationId, name, versionCode, versionName, description, network = false } = config
  const fields = ['applicationId', 'name', 'versionCode', 'versionName', 'description', 'network']
  for (const field of Object.keys(config)) {
    if (!fields.includes(field)) throw new Error('app.json 未识别的字段 ' + field)
  }
  if (typeof applicationId !== 'string' || applicationId.length > 120 ||
      !/^[a-z][a-z0-9_]*(?:\.[a-z][a-z0-9_]*)+$/.test(applicationId) ||
      /^(?:android|dev\.spy\.lua)(?:\.|$)|\.(?:preview|debug)$/.test(applicationId) ||
      /^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])\./.test(applicationId)) {
    throw new Error('请使用独立的反向域名 applicationId，由小写英文、数字、下划线及点组成')
  }
  if (typeof name !== 'string' || name.trim() !== name || !/^[\p{L}\p{N}][\p{L}\p{N}\p{M} .·_()-]{0,39}$/u.test(name)) {
    throw new Error('名称应为 1–40 个字符，以文字或数字开头')
  }
  if (!Number.isSafeInteger(versionCode) || versionCode < 1 || versionCode > 2100000000 ||
      typeof versionName !== 'string' || !/^[0-9][0-9A-Za-z._+-]{0,47}$/.test(versionName)) {
    throw new Error('请填写有效的整数 versionCode 和数字开头的 versionName')
  }
  if (typeof description !== 'string' || !description.trim() || description.length > 600 ||
      description.includes('\0') || typeof network !== 'boolean') {
    throw new Error('请填写 1–600 字的 description 和布尔值 network')
  }
  return { applicationId, name, versionName, versionCode, description: description.trim(), network }
}

export function validatePhoneRequest(input) {
  // Pass only fields required for the selected operation. The browser cannot set the token.
  const op = input?.op
  switch (op) {
    case 'debug': {
      const name = validateName(input.name), code = validateCode(input.code)
      const breaks = input.breaks
      const lines = code.split('\n').length
      if (!code.trim() || !Array.isArray(breaks) || breaks.length < 1 || breaks.length > 64 ||
          new Set(breaks).size !== breaks.length ||
          !breaks.every(n => Number.isSafeInteger(n) && n >= 1 && n <= lines)) {
        throw new Error('请在当前脚本内设置 1 至 64 个不同的断点')
      }
      return { op, name, code, breaks: [...breaks].sort((a, b) => a - b) }
    }
    case 'syntax':
    case 'run':
    case 'save':
      return { op, name: validateName(input.name), code: validateCode(input.code) }
    case 'image':
      return { op, name: validateName(input.name, '.png'), data: validateImage(input.data) }
    case 'read':
      return { op, name: validateName(input.name) }
    case 'screen':
      return { op, lossless: input.lossless === true }
    case 'nodes':
    case 'list':
    case 'status':
    case 'stop':
    case 'pause':
    case 'resume':
    case 'step':
      return { op }
    default:
      throw new Error('不支持该操作')
  }
}
