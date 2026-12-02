// 乐屿 LX 脚本运行时 shim：实现 globalThis.lx 的 mobile 子集。
// 网络完成事件、计时器与 Promise 由 Kotlin 侧任务泵驱动。
(() => {
  'use strict'

  const native = globalThis.__lxNative
  const handlers = Object.create(null)
  let invokeResult = undefined
  let invokeGeneration = 0
  const scopes = native.scope
  let requestScope = ''
  const httpCallbacks = new Map()
  let httpSequence = 0

  const inScope = (scope, callback, args) => {
    if (scope && scope !== requestScope) return
    const previous = scopes.enter(scope)
    try {
      return callback(...args)
    } finally {
      scopes.enter(previous)
    }
  }

  // 原生 Promise/await、计时器与内置 SDK 的 HTTP 共用同一个所有者。
  const nativeHttp = native.http
  native.http = (payload) => nativeHttp.call(native, payload, scopes.current())

  // 控制台与定时器：QuickJS 无宿主事件循环，定时器由 Kotlin 泵每轮调用 __lxTick 触发。
  if (typeof globalThis.console === 'undefined') {
    globalThis.console = {
      log: (...args) => native.log(args.map((item) => stringifyArg(item)).join(' ')),
      warn: (...args) => native.log('[warn] ' + args.map((item) => stringifyArg(item)).join(' ')),
      error: (...args) => native.log('[error] ' + args.map((item) => stringifyArg(item)).join(' ')),
      info: (...args) => native.log(args.map((item) => stringifyArg(item)).join(' ')),
      debug: () => {},
    }
  }

  function stringifyArg(value) {
    if (typeof value === 'string') return value
    try {
      return JSON.stringify(value)
    } catch (error) {
      return String(value)
    }
  }

  const timers = new Map()
  let timerSeq = 0
  const addTimer = (handler, timeout, args, repeat) => {
    const id = ++timerSeq
    timers.set(id, { id, at: Date.now() + (Number(timeout) || 0), handler, args, repeat, scope: scopes.current() })
    return id
  }
  globalThis.setTimeout = (handler, timeout, ...args) => {
    return addTimer(handler, timeout, args, 0)
  }
  globalThis.setInterval = (handler, timeout, ...args) => {
    return addTimer(handler, timeout, args, Math.max(Number(timeout) || 0, 16))
  }
  const clearTimer = (id) => { timers.delete(id) }
  globalThis.clearTimeout = clearTimer
  globalThis.clearInterval = clearTimer

  globalThis.__lxBeginRequest = (id) => {
    if (requestScope) throw new Error('脚本请求尚未结束')
    scopes.begin(id)
    requestScope = id
  }

  globalThis.__lxEndRequest = (id) => {
    const scope = requestScope
    if (scope && scope !== id) return
    httpCallbacks.clear()
    if (!scope) return
    scopes.end(id)
    for (const [timerId, timer] of timers) {
      if (timer.scope === scope) timers.delete(timerId)
    }
    requestScope = ''
    ++invokeGeneration
    invokeResult = undefined
  }

  globalThis.__lxTick = () => {
    const completion = native.takeHttpResponse()
    if (completion) {
      const raw = JSON.parse(completion)
      const pending = httpCallbacks.get(raw.requestId)
      if (pending) {
        httpCallbacks.delete(raw.requestId)
        inScope(pending.scope, pending.deliver, [raw])
      }
      return -2
    }
    const now = Date.now()
    let fired = false
    let earliest = Infinity
    // 回调可以取消自身/其它定时器；快照避免下标移动漏跑相邻回调。
    for (const timer of [...timers.values()]) {
      if (!timers.has(timer.id)) continue
      if (timer.at > now) {
        earliest = Math.min(earliest, timer.at)
        continue
      }
      fired = true
      if (timer.repeat > 0) timer.at = now + timer.repeat
      else timers.delete(timer.id)
      try {
        inScope(timer.scope, timer.handler, timer.args)
      } catch (error) {
        globalThis.console.error('定时器回调异常: ' + String((error && error.message) || error))
      }
    }
    // -2 表示有事件已分发，需要先排空其微任务。-1 表示没有计时器。
    return fired ? -2 : earliest === Infinity ? -1 : Math.min(2147483647, Math.ceil(earliest - now))
  }

  globalThis.__lxHasPendingHttp = () => httpCallbacks.size > 0

  const B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'

  const B64_VALUES = new Uint8Array(128)
  for (let i = 0; i < B64.length; ++i) B64_VALUES[B64.charCodeAt(i)] = i

  function bytesToBase64(bytes) {
    let out = ''
    for (let i = 0; i < bytes.length; i += 3) {
      const b0 = bytes[i]
      const b1 = i + 1 < bytes.length ? bytes[i + 1] : undefined
      const b2 = i + 2 < bytes.length ? bytes[i + 2] : undefined
      out += B64[b0 >> 2]
      out += B64[((b0 & 3) << 4) | ((b1 ?? 0) >> 4)]
      out += b1 === undefined ? '=' : B64[((b1 & 15) << 2) | ((b2 ?? 0) >> 6)]
      out += b2 === undefined ? '=' : B64[b2 & 63]
    }
    return out
  }

  function base64ToBytes(text) {
    const clean = String(text).replace(/[^A-Za-z0-9+/=]/g, '')
    const padding = clean.indexOf('=')
    const length = padding < 0 ? clean.length : padding
    const bytes = new LxBuffer(Math.floor(length * 3 / 4))
    let offset = 0
    for (let i = 0; offset < bytes.length; i += 4) {
      const value = (B64_VALUES[clean.charCodeAt(i)] << 18) | (B64_VALUES[clean.charCodeAt(i + 1)] << 12) |
        (B64_VALUES[clean.charCodeAt(i + 2)] << 6) | B64_VALUES[clean.charCodeAt(i + 3)]
      bytes[offset++] = value >> 16
      if (offset < bytes.length) bytes[offset++] = value >> 8
      if (offset < bytes.length) bytes[offset++] = value
    }
    return bytes
  }

  function utf8Encode(text) {
    const bytes = []
    for (let i = 0; i < text.length; i++) {
      let code = text.charCodeAt(i)
      if (code >= 0xd800 && code <= 0xdbff && i + 1 < text.length) {
        const next = text.charCodeAt(i + 1)
        if (next >= 0xdc00 && next <= 0xdfff) {
          code = 0x10000 + ((code - 0xd800) << 10) + (next - 0xdc00)
          i++
        }
      }
      if (code < 0x80) bytes.push(code)
      else if (code < 0x800) bytes.push(0xc0 | (code >> 6), 0x80 | (code & 0x3f))
      else if (code < 0x10000) bytes.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f))
      else bytes.push(0xf0 | (code >> 18), 0x80 | ((code >> 12) & 0x3f), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f))
    }
    return Uint8Array.from(bytes)
  }

  function utf8Decode(bytes) {
    let out = ''
    for (let i = 0; i < bytes.length; ) {
      const b0 = bytes[i++]
      let code
      if (b0 < 0x80) code = b0
      else if ((b0 & 0xe0) === 0xc0) code = ((b0 & 0x1f) << 6) | (bytes[i++] & 0x3f)
      else if ((b0 & 0xf0) === 0xe0) code = ((b0 & 0x0f) << 12) | ((bytes[i++] & 0x3f) << 6) | (bytes[i++] & 0x3f)
      else code = ((b0 & 0x07) << 18) | ((bytes[i++] & 0x3f) << 12) | ((bytes[i++] & 0x3f) << 6) | (bytes[i++] & 0x3f)
      if (code > 0xffff) {
        code -= 0x10000
        out += String.fromCharCode(0xd800 + (code >> 10), 0xdc00 + (code & 0x3ff))
      } else out += String.fromCharCode(code)
    }
    return out
  }

  class LxBuffer extends Uint8Array {
    static from(value, encoding) {
      if (typeof value === 'string') {
        if (encoding === 'base64') return base64ToBytes(value)
        if (encoding === 'hex') {
          const clean = value.replace(/[^0-9a-f]/gi, '')
          const bytes = new Uint8Array(Math.floor(clean.length / 2))
          for (let i = 0; i < bytes.length; i++) bytes[i] = parseInt(clean.substr(i * 2, 2), 16)
          return new LxBuffer(bytes)
        }
        return new LxBuffer(utf8Encode(value))
      }
      if (value instanceof ArrayBuffer) return new LxBuffer(new Uint8Array(value))
      if (ArrayBuffer.isView(value)) {
        return new LxBuffer(new Uint8Array(value.buffer, value.byteOffset, value.byteLength))
      }
      if (Array.isArray(value)) return new LxBuffer(Uint8Array.from(value))
      return new LxBuffer(0)
    }

    static fromArrayBuffer(buffer) {
      return LxBuffer.from(buffer)
    }

    static toArrayBuffer(buffer) {
      const view = LxBuffer.from(buffer)
      return view.buffer.slice(view.byteOffset, view.byteOffset + view.byteLength)
    }

    static concat(items, totalLength) {
      const views = items.map((item) => LxBuffer.from(item))
      const size = totalLength ?? views.reduce((sum, view) => sum + view.length, 0)
      const out = new Uint8Array(size)
      let offset = 0
      for (const view of views) {
        out.set(view, offset)
        offset += view.length
      }
      return new LxBuffer(out)
    }

    toString(encoding = 'utf8') {
      if (encoding === 'base64') return bytesToBase64(this)
      if (encoding === 'hex') {
        return Array.from(this)
          .map((byte) => byte.toString(16).padStart(2, '0'))
          .join('')
      }
      return utf8Decode(this)
    }

    toArrayBuffer() {
      return this.buffer.slice(this.byteOffset, this.byteOffset + this.byteLength)
    }

    slice(start, end) {
      return new LxBuffer(Uint8Array.prototype.slice.call(this, start, end))
    }
  }

  const toBase64 = (value) => bytesToBase64(LxBuffer.from(value))

  // 与 LX 移动版一致的默认请求头（脚本可覆盖）
  const defaultRequestHeaders = {
    'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; WOW64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/69.0.3497.100 Safari/537.36',
    Accept: 'application/json',
  }

  function request(url, options, callback) {
    const task = new Promise((resolve, reject) => {
      const opts = options || {}
      const payload = requestPayload(url, opts)
      const id = String(++httpSequence)
      const scope = scopes.current()
      const failure = native.startHttp(JSON.stringify(payload), scope, id)
      if (failure) throw new Error(JSON.parse(failure).error)
      httpCallbacks.set(id, {
        scope,
        deliver(raw) {
          try {
            if (raw.error) throw new Error(raw.error)
            resolve(requestResponse(raw, payload, opts.binary))
          } catch (error) {
            reject(error)
          }
        },
      })
    })
    if (typeof callback !== 'function') return task
    task.then(
      (response) => callback(null, response, response.body),
      (error) => callback(error, null, null),
    )
  }

  function requestPayload(url, opts) {
    const payload = {
      url: String(url),
      method: (opts.method || 'get').toUpperCase(),
      headers: Object.assign({}, defaultRequestHeaders, opts.headers || {}),
      timeout: opts.timeout || 15000,
      responseType: opts.responseType || '',
      textResponse: opts.binary !== true && opts.responseType !== 'arraybuffer',
      maxResponseBytes: opts.maxResponseBytes,
    }
    if (opts.body != null) {
      // 与 LX 宿主一致：对象/数组 body 自动 JSON 序列化后再发送。
      const body = opts.body
      const jsonBody = typeof body === 'object' && !(body instanceof ArrayBuffer) && !ArrayBuffer.isView(body)
      payload.body = toBase64(jsonBody ? JSON.stringify(body) : body)
    }
    if (opts.form) payload.form = opts.form
    return payload
  }

  function requestResponse(raw, payload, binary) {
    const hasText = typeof raw.text === 'string'
    const response = {
      statusCode: raw.statusCode,
      statusMessage: raw.statusMessage || '',
      headers: raw.headers || {},
      url: raw.finalUrl || payload.url,
      raw: hasText ? undefined : base64ToBytes(raw.raw || ''),
    }
    if (hasText) {
      let rawBuffer
      Object.defineProperty(response, 'raw', {
        enumerable: true,
        configurable: true,
        get() { return rawBuffer ?? (rawBuffer = LxBuffer.from(raw.text)) },
        set(value) { Object.defineProperty(this, 'raw', { value, enumerable: true, writable: true, configurable: true }) },
      })
    }
    if (binary === true) response.body = response.raw
    else if (payload.responseType === 'arraybuffer') response.body = response.raw.toArrayBuffer()
    else {
      const text = hasText ? raw.text : response.raw.toString()
      response.body = text
      if (payload.responseType !== 'text') {
        try {
          response.body = JSON.parse(text)
        } catch (error) { /* LX retains non-JSON responses as text. */ }
      }
    }
    return response
  }

  const md5 = (text) => native.hash('md5', bytesToBase64(utf8Encode(String(text))))

  const utils = {
    buffer: {
      from: LxBuffer.from,
      bufToString(value, format = 'utf8') {
        const buffer = value instanceof LxBuffer ? value : LxBuffer.from(value)
        return buffer.toString(String(format).toLowerCase())
      },
      fromArrayBuffer: LxBuffer.fromArrayBuffer,
      toArrayBuffer: LxBuffer.toArrayBuffer,
      concat: LxBuffer.concat,
      isBuffer: (value) => value instanceof LxBuffer || value instanceof Uint8Array,
    },
    str2b64: (text) => bytesToBase64(utf8Encode(String(text))),
    b642str: (text) => utf8Decode(base64ToBytes(text)),
    buf2b64: (value) => toBase64(value),
    b642buf: base64ToBytes,
    md5,
    sha1: (text) => native.hash('sha1', bytesToBase64(utf8Encode(String(text)))),
    sha256: (text) => native.hash('sha256', bytesToBase64(utf8Encode(String(text)))),
    rand: (min, max, length, type = 'string') => {
      const size = Math.max(1, Math.min(4096, Number(length) || 16))
      if (type === 'hex') return base64ToBytes(native.randomBase64(size)).toString('hex')
      if (type === 'base64') return native.randomBase64(size)
      const lower = Math.min(Number(min) || 0, Number(max) || 0)
      const upper = Math.max(Number(min) || 0, Number(max) || 0)
      const span = Math.max(1, upper - lower + 1)
      const bytes = base64ToBytes(native.randomBase64(size * 2))
      let out = ''
      for (let i = 0; i < size; i++) {
        out += String.fromCharCode(lower + ((bytes[i] * 256 + (bytes[i + size] || 0)) % span))
      }
      return out
    },
    zlib: {
      inflate: (value) => base64ToBytes(native.zlibInflate(toBase64(value))),
      deflate: (value) => base64ToBytes(native.zlibDeflate(toBase64(value))),
    },
    crypto: {
      md5,
      randomBytes: (length) => base64ToBytes(native.randomBase64(Math.max(1, Number(length) || 16))),
      aesEncrypt: (value, mode, key, iv) =>
        base64ToBytes(native.aes('encrypt', mode, toBase64(key), iv ? toBase64(iv) : '', toBase64(value))),
      aesDecrypt: (value, mode, key, iv) =>
        base64ToBytes(native.aes('decrypt', mode, toBase64(key), iv ? toBase64(iv) : '', toBase64(value))),
      rsaEncrypt: (value, keyPem, padding) =>
        base64ToBytes(native.rsaEncrypt(toBase64(value), String(keyPem), padding || 'RSA/ECB/NoPadding')),
    },
  }

  globalThis.lx = {
    version: '2.0.0',
    env: 'mobile',
    // 脚本元信息：引擎在加载每个脚本前会写入真实值（@name/@version 等）
    currentScriptInfo: { name: '', description: '', version: '', author: '', homepage: '' },
    EVENT_NAMES: { request: 'request', inited: 'inited', updateAlert: 'updateAlert' },
    on(eventName, handler) {
      handlers[eventName] = handler
    },
    send(eventName, data) {
      if (eventName === 'inited') globalThis.__lxInited = data
      if (eventName === 'updateAlert') console.log('[lx]', (data && data.message) || '')
    },
    request,
    utils,
  }

  // 只检查事件是否注册；导入检查不调用请求处理器，也不解析音频地址。
  globalThis.__lxHasRequestHandler = () => typeof handlers.request === 'function'

  // 单曲不可用和脚本/网络故障分开传递；旧脚本不带 code 时保持原错误行为。
  const requestFailure = (error) => JSON.stringify({
    ok: false,
    error: String((error && error.message) || error),
    errorCode: error && typeof error.code === 'string' ? error.code : undefined,
  })

  globalThis.__lxInvoke = (payloadJson) => {
    // 同一引擎超时后会被下一档/下一首复用；旧Promise晚到不能冒充新请求的结果。
    const generation = ++invokeGeneration
    invokeResult = undefined
    try {
      const handler = handlers.request
      if (typeof handler !== 'function') {
        invokeResult = JSON.stringify({ ok: false, error: '脚本未注册 request 事件' })
        return
      }
      const payload = JSON.parse(payloadJson)
      Promise.resolve(handler(payload)).then(
        (data) => {
          if (generation !== invokeGeneration) return
          invokeResult = JSON.stringify({ ok: true, data: data === undefined ? null : data })
        },
        (error) => {
          if (generation !== invokeGeneration) return
          invokeResult = requestFailure(error)
        },
      )
    } catch (error) {
      invokeResult = requestFailure(error)
    }
  }

  globalThis.__lxTakeResult = () => {
    const value = invokeResult
    invokeResult = undefined
    return value === undefined ? '' : value
  }

  globalThis.__lxInited = null
})()
