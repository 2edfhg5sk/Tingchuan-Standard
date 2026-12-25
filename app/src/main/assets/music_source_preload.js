'use strict'

globalThis.music_source_setup = metadataJson => {
  delete globalThis.music_source_setup
  const metadata = JSON.parse(metadataJson)
  let notifyReady = () => {}
  const readyPromise = new Promise(resolve => { notifyReady = resolve })
  globalThis.__music_source_load_promise__ = readyPromise
  const nativeCall = globalThis.__music_source_native_call__
  const nativeMd5 = globalThis.__music_source_md5__
  const bytesToBase64 = globalThis.__music_source_bytes_to_b64__
  const base64ToBytes = globalThis.__music_source_b64_to_bytes__
  const aesEncrypt = globalThis.__music_source_aes_encrypt__
  const rsaEncrypt = globalThis.__music_source_rsa_encrypt__
  const nativeSetTimeout = globalThis.__music_source_set_timeout__
  const nativeClearTimeout = globalThis.__music_source_clear_timeout__
  delete globalThis.__music_source_native_call__
  delete globalThis.__music_source_md5__
  delete globalThis.__music_source_bytes_to_b64__
  delete globalThis.__music_source_b64_to_bytes__
  delete globalThis.__music_source_aes_encrypt__
  delete globalThis.__music_source_rsa_encrypt__
  delete globalThis.__music_source_set_timeout__
  delete globalThis.__music_source_clear_timeout__

  const callNative = (action, data) => {
    const json = JSON.stringify(data == null ? {} : data)
    nativeCall(action, json)
  }

  // Keep script logs in the application's music-source log on every platform.
  const console = globalThis.console || (globalThis.console = {})
  for (const level of ['log', 'info', 'warn', 'error']) {
    console[level] = (...args) => {
      const message = args.map(value => {
        try { return String(value) } catch (_) { return '[object]' }
      }).join(' ').slice(0, 16384)
      callNative('log', { level, message })
    }
  }

  const utf8Bytes = value => {
    const text = String(value == null ? '' : value)
    const output = []
    for (let index = 0; index < text.length; index++) {
      let code = text.charCodeAt(index)
      if (code >= 0xD800 && code <= 0xDBFF && index + 1 < text.length) {
        const low = text.charCodeAt(index + 1)
        if (low >= 0xDC00 && low <= 0xDFFF) {
          code = 0x10000 + ((code - 0xD800) << 10) + (low - 0xDC00)
          index++
        }
      }
      if (code < 0x80) output.push(code)
      else if (code < 0x800) output.push(0xC0 | (code >> 6), 0x80 | (code & 63))
      else if (code < 0x10000) output.push(0xE0 | (code >> 12), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63))
      else output.push(0xF0 | (code >> 18), 0x80 | ((code >> 12) & 63), 0x80 | ((code >> 6) & 63), 0x80 | (code & 63))
    }
    return new Uint8Array(output)
  }
  const utf8String = bytes => {
    const input = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes || [])
    let output = ''
    let index = 0
    while (index < input.length) {
      const first = input[index++]
      if (first < 0x80) {
        output += String.fromCharCode(first)
      } else if (first >= 0xC0 && first < 0xE0 && index < input.length) {
        output += String.fromCharCode(((first & 31) << 6) | (input[index++] & 63))
      } else if (first >= 0xE0 && first < 0xF0 && index + 1 < input.length) {
        output += String.fromCharCode(((first & 15) << 12) | ((input[index++] & 63) << 6) | (input[index++] & 63))
      } else if (first >= 0xF0 && index + 2 < input.length) {
        let code = ((first & 7) << 18) | ((input[index++] & 63) << 12) | ((input[index++] & 63) << 6) | (input[index++] & 63)
        code -= 0x10000
        output += String.fromCharCode(0xD800 + (code >> 10), 0xDC00 + (code & 1023))
      } else {
        output += '�'
      }
    }
    return output
  }
  const toBytes = value => {
    if (typeof value === 'string') return utf8Bytes(value)
    if (Array.isArray(value)) return new Uint8Array(value)
    if (value instanceof ArrayBuffer) return new Uint8Array(value)
    if (ArrayBuffer.isView(value)) return new Uint8Array(value.buffer,value.byteOffset,value.byteLength)
    throw new Error('Unsupported buffer input')
  }
  const toBase64 = value => bytesToBase64(JSON.stringify(Array.from(toBytes(value))))
  const buffer = {
    from(value, encoding) {
      encoding = String(encoding || '').toLowerCase()
      if (encoding === 'base64') {
        const alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/'
        const encoded = String(value).replace(/[-_]/g,c=>c==='-'?'+':'/').replace(/[^A-Za-z0-9+/]/g,'')
        const out = new Uint8Array(Math.floor(encoded.length*3/4))
        let pos=0, bits=0, carry=0
        for (let i=0;i<encoded.length;i++) {
          carry=(carry<<6)|alphabet.indexOf(encoded[i])
          bits+=6
          if(bits>=8){bits-=8;out[pos++]=(carry>>>bits)&255}
        }
        return out
      }
      if (encoding === 'hex') {
        const pairs = value.match(/.{1,2}/g) || []
        return new Uint8Array(pairs.map(pair => parseInt(pair, 16)))
      }
      return toBytes(value)
    },
    bufToString(value, encoding) {
      const bytes = toBytes(value)
      if (encoding === 'base64') return toBase64(bytes)
      if (encoding === 'hex') {
        return Array.from(bytes).map(item => item.toString(16).padStart(2, '0')).join('')
      }
      if (encoding === 'binary') return bytes
      return utf8String(bytes)
    },
  }

  const timers = new Map()
  let nextTimerId = 1
  globalThis.setTimeout = (callback, delay = 0, ...args) => {
    if (typeof callback !== 'function') throw new Error('callback must be a function')
    const id = nextTimerId++
    timers.set(id, () => callback(...args))
    nativeSetTimeout(id, Math.max(0, Number(delay) || 0))
    return id
  }
  const intervals = new Map()
  globalThis.clearTimeout = globalThis.clearInterval = id => {
    const pending = intervals.get(id)
    intervals.delete(id)
    const timer = pending === undefined ? id : pending
    // Timeout delivery consumes the map entry before invoking user code.
    if (timers.delete(timer)) nativeClearTimeout(timer)
  }
  globalThis.setInterval = (callback, ms = 0, ...args) => {
    if (typeof callback !== 'function') throw new TypeError('callback must be a function')
    const id = nextTimerId++
    const schedule = () => intervals.set(id, setTimeout(tick, Math.max(1, Number(ms) || 0)))
    function tick() {
      if (!intervals.has(id)) return
      try { callback(...args) } finally { if (intervals.has(id)) schedule() }
    }
    schedule()
    return id
  }

  const httpCallbacks = new Map()
  let nextHttpId = 1
  let requestHandler = null
  let activeResolve = null
  const resolveQueue = []

  const normalizeRequestOptions = raw => {
    const options = Object.assign({}, raw || {})
    options.method = String(options.method || 'get').toLowerCase()
    options.timeout = Math.max(1000, Math.min(Number(options.timeout) || 15000, 60000))
    options.binary = options.binary === true || options.encoding === null || ['arraybuffer','buffer'].includes(String(options.responseType).toLowerCase())
    if (options.body instanceof ArrayBuffer || ArrayBuffer.isView(options.body)) {
      options.bodyBase64 = toBase64(options.body)
      delete options.body
    }
    return options
  }

  const request = (url, options, callback) => {
    if (typeof options === 'function') {
      callback = options
      options = {}
    }
    if (typeof callback !== 'function') callback = () => {}
    const requestId = String(nextHttpId++)
    const ownerRequestId = activeResolve ? activeResolve.requestId : null
    httpCallbacks.set(requestId, { callback, ownerRequestId })
    if (activeResolve) activeResolve.httpRequests.add(requestId)
    callNative('httpRequest', {
      requestId,
      ownerRequestId,
      url: String(url),
      options: normalizeRequestOptions(options),
    })
    return () => {
      if (!httpCallbacks.has(requestId)) return
      httpCallbacks.delete(requestId)
      callNative('httpCancel', { requestId })
    }
  }

  const extendedSources = new Set()
  class RequestSignal {
    constructor(){ this.aborted=false; this.listeners=new Set() }
    addEventListener(type,fn){ if(type==='abort') this.listeners.add(fn) }
    removeEventListener(type,fn){ if(type==='abort') this.listeners.delete(fn) }
    abort(){
      if (this.aborted) return
      this.aborted=true
      const event={type:'abort',target:this}
      for (const fn of [...this.listeners,this.onabort]) if(typeof fn==='function') {
        try{ fn.call(this,event) }catch(_){}
      }
      this.listeners.clear()
    }
  }
  const finishResolve = state => {
    if (activeResolve !== state) return
    for(const requestId of state.httpRequests) {
      if(httpCallbacks.delete(requestId)) callNative('httpCancel',{requestId})
    }
    activeResolve = null
    if (resolveQueue.length) runResolve(resolveQueue.shift())
  }
  const failResolve = (requestId, error) => {
    callNative('resolveResult', {
      requestId,
      status: false,
      reason: /^GZ_QUALITY_DIFFERENT:/.test(String(error?.message || error)) ? 'quality' : 'source',
      error: String(error?.message || error),
    })
  }
  const runResolve = payload => {
    if (activeResolve) {
      resolveQueue.push(payload)
      return
    }
    if (typeof requestHandler !== 'function') {
      failResolve(payload.requestId, 'Request event is not defined')
      return
    }
    activeResolve = {
      requestId: payload.requestId,
      httpRequests: new Set(),
      canceled: false,
      source: platformIds.get(payload.source) || payload.source,
      signal: new RequestSignal(),
      extended: extendedSources.has(payload.source),
    }
    const requestState = activeResolve
    let response
    try {
      response = requestHandler.call(globalThis.lx, {
        source: platformIds.get(payload.source) || payload.source,
        action: 'musicUrl',
        info: { type: (payload.musicInfo.isDownload && downloadCodes.get(payload.source+":"+payload.quality)) || nativeCodes.get(payload.source+":"+payload.quality) || payload.quality,
          signal: requestState.signal,
          ...(requestState.extended ? {gzPlayback:{version:1,requestId:payload.requestId,strictQuality:false}} : {}),
          isDownload: !!payload.musicInfo.isDownload, musicInfo: payload.musicInfo },
      })
    } catch (error) {
      failResolve(payload.requestId, error)
      finishResolve(requestState)
      return
    }
    Promise.resolve(response).then(result => {
      if (requestState.canceled) return
      const data = result && (result.url || result.musicUrl || result.playUrl ? result : result.data || result)
      const raw = typeof data === 'string' ? data : data && (data.url || data.musicUrl || data.playUrl)
      const url = typeof raw === 'string' ? raw.trim().replace(/^\/\//,'https://') : ''
      if (typeof url !== 'string' || !/^https?:\/\//i.test(url)) {
        throw new Error('音源返回了无效的播放地址')
      }
      const playback = data.gzPlayback || result.gzPlayback || {}
      const expiry = Number(playback.expiresAt ?? data.expiresAt ?? result.expiresAt)
      const expiresAt = Number.isFinite(expiry) && expiry > 0 ? (expiry < 1e12 ? expiry * 1000 : expiry) : null
      if (expiresAt && expiresAt <= Date.now()) throw new Error('音源返回的地址已过期')
      const reported = playback.quality ?? data.quality ?? result.quality ?? data.bitrate ?? result.bitrate
      const reportedCode = canonical(reported)
      const responsePayload = {
        requestId: payload.requestId,
        status: true,
        url,
        headers: data.headers || data.header || result.headers || result.header || {},
        expiresAt,
        quality: aliases.get(payload.source+':'+reportedCode) || (supportedQualities.has(reportedCode) ? reportedCode : ''),
      }
      const fileName = result && typeof result === 'object' &&
        typeof result.fileName === 'string' ? result.fileName.trim() : ''
      if (fileName && !/^(null|undefined)$/i.test(fileName)) responsePayload.fileName = fileName
      callNative('resolveResult', responsePayload)
    }).catch(error => {
      if (!requestState.canceled) failResolve(payload.requestId, error)
    }).finally(()=>finishResolve(requestState))
  }

  const supportedSources = new Set(['kw', 'kg', 'tx', 'wy', 'mg', 'qs'])
  const supportedQualities = new Set([
    '128k', '192k', '320k', 'ape', 'wav', 'flac', 'flac24bit',
    'hires', 'atmos', 'atmos_plus', 'master',
  ])
  const aliases = new Map()
  const nativeCodes = new Map()
  const downloadCodes = new Map()
  const platformIds = new Map()
  const canonical = value => {
    const q = String(value).trim().toLowerCase().replace(/[- ]/g,'').replace(/^(128|192|320)000$/, '$1k')
    return ({'128':'128k','192':'192k','320':'320k','128kbps':'128k','192kbps':'192k','320kbps':'320k',
      'hq':'320k','sq':'flac','hr':'hires','exhigh':'320k','higher':'192k','jymaster':'master','dolby':'atmos','lossless':'flac','standard':'128k','high':'320k','super':'flac','flac24':'flac24bit','24bit':'flac24bit',
      'atmosplus':'atmos_plus','hi_res':'hires'})[q] || q
  }
  const normalizeInit = raw => {
    const sources = {}
    const input = raw && raw.sources
    if (!input || typeof input !== 'object') throw new Error('Missing source capabilities')
    for (const [rawId, value] of Object.entries(input)) {
      const code = rawId.toLowerCase()
      platformIds.set(code,rawId)
      if (!supportedSources.has(code) || !value || String(value.type).toLowerCase() !== 'music') continue
      const actions = Array.isArray(value.actions)
        ? value.actions.filter(action => String(action).toLowerCase() === 'musicurl').map(()=>'musicUrl')
        : []
      if (value.gzQualityAliases || value.gzQualityLabels || value.gzPlayback) extendedSources.add(code)
      const labels = {}
      for (const [key, target] of Object.entries(value.qualityAliases || value.gzQualityAliases || {})) {
        const q = canonical(target)
        if (supportedQualities.has(q)) aliases.set(code+':'+canonical(key), q)
      }
      for (const [key, label] of Object.entries(value.qualityLabels || value.gzQualityLabels || {})) {
        const q = aliases.get(code+':'+canonical(key)) || canonical(key)
        if (supportedQualities.has(q) && typeof label==='string') labels[q]=label.trim().slice(0,48)
      }
      const normalize = (list, codes=nativeCodes) => {
        if (typeof list==='string') list=list.split(/[,;|，]+/)
        if (list && !Array.isArray(list) && typeof list==='object') list=Object.keys(list).filter(k=>list[k]!==false)
        if(!Array.isArray(list)) return []
        const result=[]
        for (const item of list) {
          const original = typeof item==='object' && item ? item.type || item.quality || item.code : item
          const q = aliases.get(code+':'+canonical(original)) || canonical(original)
          if (!supportedQualities.has(q) || result.includes(q)) continue
          result.push(q)
          codes.set(code+':'+q,original)
        }
        return result
      }
      const save = value.downloadQualitys ?? value.downloadQualities ?? value.downloadQuality ?? value.downloadLevels ?? value.download ?? value.save
      const downloads = save===false ? [] : save && (typeof save==='object'||typeof save==='string') ? normalize(save.qualitys ?? save.qualities ?? save,downloadCodes) : undefined
      const qualitys = normalize(value.qualitys || value.qualities || value.quality)
      if (actions.length) sources[code] = { type:'music', actions, qualitys, downloads, labels }
    }
    return { sources }
  }

  globalThis.lx = {
    EVENT_NAMES: { request: 'request', inited: 'inited', updateAlert: 'updateAlert', showConfigView: 'showConfigView' },
    request,
    on(eventName, handler) {
      if (eventName === 'showConfigView') {
        // UI configuration is not available in the headless source runtime; LX
        // scripts commonly register this optional handler without requiring it.
        return Promise.resolve()
      }
      if (eventName !== 'request' || typeof handler !== 'function') {
        return Promise.reject(new Error('Unsupported event'))
      }
      requestHandler = handler
      return Promise.resolve()
    },
    send(eventName, data) {
      if (eventName === 'showConfigView') return Promise.resolve()
      if (eventName === 'inited') {
        try {
          callNative('init', { status: true, info: normalizeInit(data) })
          notifyReady(true)
          return Promise.resolve()
        } catch (error) {
          callNative('init', { status: false, error: error.message })
          notifyReady(true)
          return Promise.reject(error)
        }
      }
      if (eventName === 'updateAlert') {
        if (!data || typeof data.updateUrl !== 'string') return Promise.resolve()
        callNative('updateAlert', {
          sourceId: metadata.id,
          sourceKey: metadata.sourceKey,
          log: typeof data.log === 'string' ? data.log.slice(0, 16384) : '',
          updateUrl: data.updateUrl,
        })
        return Promise.resolve()
      }
      return Promise.reject(new Error('Unsupported event'))
    },
    utils: {
      buffer,
      crypto: {
        md5(value) { return nativeMd5(String(value)) },
        randomBytes(size) {
          const output = new Uint8Array(size)
          for (let index = 0; index < size; index++) output[index] = Math.floor(Math.random() * 256)
          return output
        },
        aesEncrypt(value, mode, key, iv) {
          const transformation = mode === 'aes-128-cbc'
            ? 'AES/CBC/PKCS7Padding'
            : 'AES'
          const result = aesEncrypt(toBase64(value), toBase64(key), iv ? toBase64(iv) : '', transformation)
          return buffer.from(result, 'base64')
        },
        rsaEncrypt(value, key) {
          const result = rsaEncrypt(toBase64(value), String(key), 'RSA/ECB/NoPadding')
          return buffer.from(result, 'base64')
        },
      },
    },
    currentScriptInfo: metadata,
    version: '2.0.0',
    env: 'mobile',
  }

  // Web/Node compatibility helpers for existing LX source scripts.
  // All of them are backed only by the same bounded native bridge and timers.
  try { if (typeof globalThis.global === 'undefined') globalThis.global = globalThis } catch (_) {}
  try { if (typeof globalThis.self === 'undefined') globalThis.self = globalThis } catch (_) {}
  try { if (typeof globalThis.window === 'undefined') globalThis.window = globalThis } catch (_) {}
  if (typeof globalThis.queueMicrotask !== 'function') {
    globalThis.queueMicrotask = callback => { Promise.resolve().then(callback) }
  }
  if (!globalThis.performance) globalThis.performance = { now: () => Date.now() }
  if (typeof globalThis.TextEncoder === 'undefined') {
    globalThis.TextEncoder = function () { this.encoding = 'utf-8' }
    globalThis.TextEncoder.prototype.encode = value => utf8Bytes(String(value == null ? '' : value))
  }
  if (typeof globalThis.TextDecoder === 'undefined') {
    globalThis.TextDecoder = function () { this.encoding = 'utf-8' }
    globalThis.TextDecoder.prototype.decode = value => {
      if (value == null) return ''
      const bytes = value instanceof Uint8Array ? value : new Uint8Array(value.buffer || value)
      return utf8String(bytes)
    }
  }
  if (typeof globalThis.btoa !== 'function') {
    globalThis.btoa = value => {
      const text = String(value == null ? '' : value)
      const bytes = new Uint8Array(text.length)
      for (let index = 0; index < text.length; index++) bytes[index] = text.charCodeAt(index) & 255
      return bytesToBase64(JSON.stringify(Array.from(bytes)))
    }
  }
  if (typeof globalThis.atob !== 'function') {
    globalThis.atob = value => {
      const bytes = JSON.parse(base64ToBytes(String(value == null ? '' : value)))
      let output = ''
      for (const byte of bytes) output += String.fromCharCode(byte & 255)
      return output
    }
  }
  const binaryBytes = value => {
    const text = String(value == null ? '' : value)
    const bytes = new Uint8Array(text.length)
    for (let index = 0; index < text.length; index++) bytes[index] = text.charCodeAt(index) & 255
    return bytes
  }
  class SourceBuffer extends Uint8Array {
    static isBuffer(value) { return value instanceof Uint8Array }
    static alloc(size, fill) {
      const output = new SourceBuffer(Math.max(0, Number(size) || 0))
      if (fill !== undefined) output.fill(typeof fill === 'number' ? fill : (String(fill).charCodeAt(0) || 0))
      return output
    }
    static from(value, encoding) {
      if (typeof value === 'string') {
        const normalized = String(encoding || 'utf-8').toLowerCase()
        if (normalized === 'base64' || normalized === 'hex') return new SourceBuffer(buffer.from(value, normalized))
        if (normalized === 'binary' || normalized === 'latin1') return new SourceBuffer(binaryBytes(value))
        return new SourceBuffer(utf8Bytes(value))
      }
      if (value instanceof ArrayBuffer) return new SourceBuffer(new Uint8Array(value))
      if (ArrayBuffer.isView(value) || Array.isArray(value)) return new SourceBuffer(toBytes(value))
      return new SourceBuffer(0)
    }
    static concat(items) {
      const list = Array.from(items || [], item => toBytes(item))
      const total = list.reduce((sum, item) => sum + item.length, 0)
      const output = new SourceBuffer(total)
      let offset = 0
      for (const item of list) { output.set(item, offset); offset += item.length }
      return output
    }
    toString(encoding) {
      const normalized = String(encoding || 'utf-8').toLowerCase()
      return buffer.bufToString(new Uint8Array(this.buffer, this.byteOffset, this.length), normalized === 'utf8' ? 'utf-8' : normalized)
    }
  }
  if (typeof globalThis.Buffer === 'undefined') globalThis.Buffer = SourceBuffer

  function SourceURLSearchParams(init) {
    this._pairs = []
    if (init == null) return
    if (typeof init === 'string') {
      const raw = init.replace(/^\?/, '')
      if (!raw) return
      raw.split('&').forEach(part => {
        if (!part) return
        const index = part.indexOf('=')
        let key = index < 0 ? part : part.slice(0, index)
        let value = index < 0 ? '' : part.slice(index + 1)
        try { key = decodeURIComponent(key.replace(/\+/g, ' ')); value = decodeURIComponent(value.replace(/\+/g, ' ')) } catch (_) {}
        this._pairs.push([key, value])
      })
    } else if (Array.isArray(init)) {
      init.forEach(pair => { if (pair && pair.length >= 2) this._pairs.push([String(pair[0]), String(pair[1])]) })
    } else if (typeof init === 'object') {
      Object.keys(init).forEach(key => this._pairs.push([String(key), String(init[key])]))
    }
  }
  SourceURLSearchParams.prototype.append = function (key, value) { this._pairs.push([String(key), String(value)]) }
  SourceURLSearchParams.prototype.delete = function (key) { this._pairs = this._pairs.filter(pair => pair[0] !== String(key)) }
  SourceURLSearchParams.prototype.get = function (key) { const found = this._pairs.find(pair => pair[0] === String(key)); return found ? found[1] : null }
  SourceURLSearchParams.prototype.getAll = function (key) { return this._pairs.filter(pair => pair[0] === String(key)).map(pair => pair[1]) }
  SourceURLSearchParams.prototype.has = function (key) { return this._pairs.some(pair => pair[0] === String(key)) }
  SourceURLSearchParams.prototype.set = function (key, value) {
    key = String(key); let found = false
    this._pairs = this._pairs.filter(pair => {
      if (pair[0] === key) {
        if (!found) { pair[1] = String(value); found = true; return true }
        return false
      }
      return true
    })
    if (!found) this._pairs.push([key, String(value)])
  }
  SourceURLSearchParams.prototype.toString = function () {
    return this._pairs.map(pair => encodeURIComponent(pair[0]) + '=' + encodeURIComponent(pair[1])).join('&')
  }
  SourceURLSearchParams.prototype.forEach = function (callback, thisArg) {
    this._pairs.forEach(pair => callback.call(thisArg, pair[1], pair[0], this))
  }
  SourceURLSearchParams.prototype.entries = function () { return this._pairs.map(pair => [pair[0], pair[1]])[Symbol.iterator]() }
  SourceURLSearchParams.prototype.keys = function () { return this._pairs.map(pair => pair[0])[Symbol.iterator]() }
  SourceURLSearchParams.prototype.values = function () { return this._pairs.map(pair => pair[1])[Symbol.iterator]() }
  if (typeof Symbol !== 'undefined') SourceURLSearchParams.prototype[Symbol.iterator] = SourceURLSearchParams.prototype.entries
  if (typeof globalThis.URLSearchParams === 'undefined') globalThis.URLSearchParams = SourceURLSearchParams

  function SourceURL(input, base) {
    if (!(this instanceof SourceURL)) throw new TypeError('URL constructor requires new')
    input = String(input == null ? '' : input)
    let resolved = input
    if (base != null && !/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(input)) {
      const baseText = base instanceof SourceURL ? base.href : String(base)
      const match = /^([a-zA-Z][a-zA-Z0-9+.-]*:\/\/[^\/?#]*)([^?#]*)/.exec(baseText)
      if (!match) throw new TypeError('Invalid base URL')
      const origin = match[1], basePath = match[2] || '/'
      if (input.startsWith('//')) resolved = baseText.split(':')[0] + ':' + input
      else if (input.startsWith('/')) resolved = origin + input
      else if (input.startsWith('#')) resolved = baseText.split('#')[0] + input
      else if (input.startsWith('?')) resolved = baseText.split(/[?#]/)[0] + input
      else resolved = origin + basePath.slice(0, basePath.lastIndexOf('/') + 1) + input
    }
    if (!/^[a-zA-Z][a-zA-Z0-9+.-]*:/.test(resolved)) throw new TypeError('Invalid URL')
    const parts = /^([a-zA-Z][a-zA-Z0-9+.-]*:)(?:\/\/([^\/?#]*))?([^?#]*)(\?[^#]*)?(#.*)?$/.exec(resolved)
    if (!parts) throw new TypeError('Invalid URL')
    this.protocol = parts[1].toLowerCase()
    this.host = parts[2] || ''
    this.username = ''; this.password = ''
    const at = this.host.lastIndexOf('@')
    if (at >= 0) {
      const auth = this.host.slice(0, at); this.host = this.host.slice(at + 1)
      const colon = auth.indexOf(':')
      if (colon >= 0) { this.username = auth.slice(0, colon); this.password = auth.slice(colon + 1) } else this.username = auth
    }
    const hostParts = /^(\[[^\]]+\]|[^:]+)(?::(\d+))?$/.exec(this.host)
    this.hostname = hostParts ? hostParts[1] : this.host
    this.port = hostParts && hostParts[2] ? hostParts[2] : ''
    const path = parts[3] || '/'
    const segments = []
    path.split('/').forEach(segment => {
      if (segment === '..') segments.pop()
      else if (segment !== '.' && segment !== '') segments.push(segment)
    })
    this.pathname = '/' + segments.join('/')
    this.search = parts[4] || ''
    this.hash = parts[5] || ''
    this.searchParams = new SourceURLSearchParams(this.search)
    this.origin = (this.protocol === 'http:' || this.protocol === 'https:') ? this.protocol + '//' + this.host : 'null'
  }
  Object.defineProperty(SourceURL.prototype, 'href', {
    get: function () {
      const query = this.searchParams.toString()
      const search = query ? '?' + query : ''
      const auth = this.username ? this.username + (this.password ? ':' + this.password : '') + '@' : ''
      return this.protocol + '//' + auth + this.host + this.pathname + search + this.hash
    },
  })
  SourceURL.prototype.toString = function () { return this.href }
  SourceURL.prototype.toJSON = function () { return this.href }
  if (typeof globalThis.URL === 'undefined') globalThis.URL = SourceURL

  try {
    if (typeof globalThis.crypto === 'undefined') {
      globalThis.crypto = {
        getRandomValues(array) {
          if (!array || typeof array.length !== 'number') return array
          for (let index = 0; index < array.length; index++) array[index] = Math.floor(Math.random() * 256)
          return array
        },
      }
    }
  } catch (_) {}
  try {
    if (typeof globalThis.document === 'undefined') {
      globalThis.document = {
        currentScript: null,
        addEventListener() {}, removeEventListener() {},
        querySelector() { return null }, querySelectorAll() { return [] },
        getElementsByTagName() { return [] }, getElementById() { return null },
        createElement() { return { style: {}, setAttribute() {}, appendChild() {}, addEventListener() {} } },
      }
    }
  } catch (_) {}
  if (typeof globalThis.fetch !== 'function') {
    globalThis.fetch = (input, init) => {
      const config = init || {}
      const url = typeof input === 'string' ? input : (input && input.url) || String(input)
      return new Promise((resolve, reject) => {
        request(url, {
          method: config.method || 'GET',
          headers: config.headers || {},
          body: config.body,
          timeout: 15000,
        }, (error, response, body) => {
          if (error) return reject(error)
          const status = response && response.statusCode ? response.statusCode : 0
          const data = response && response.body !== undefined ? response.body : body
          const text = response.raw ? utf8String(response.raw) : typeof data === 'string' ? data : (data == null ? '' : JSON.stringify(data))
          resolve({
            ok: status >= 200 && status < 300,
            status,
            statusText: (response && response.statusMessage) || '',
            headers: { get: key => response && response.headers ? response.headers[String(key).toLowerCase()] || null : null },
            text: () => Promise.resolve(text),
            json: () => Promise.resolve().then(() => JSON.parse(text)),
            arrayBuffer: () => Promise.resolve(response.raw ? response.raw.buffer : new Uint8Array(utf8Bytes(text)).buffer),
          })
        })
      })
    }
  }

  globalThis.__music_source_handle__ = (action, dataJson) => {
    if (action === 'resolve') {
      runResolve(JSON.parse(dataJson))
      return
    }
    if (action === 'cancelResolve') {
      const {requestId}=JSON.parse(dataJson)
      const state=activeResolve
      if (!state || state.requestId!==requestId) return
      state.canceled=true
      state.signal.abort()
      if(state.extended) {
        try { Promise.resolve(requestHandler.call(globalThis.lx,{source:state.source,action:'cancelMusicUrl',info:{requestId}})).catch(()=>{}) }catch(_){}
      }
      finishResolve(state)
      return
    }
    if (action === 'httpResponse') {
      const payload = JSON.parse(dataJson)
      const target = httpCallbacks.get(payload.requestId)
      if (!target) return
      httpCallbacks.delete(payload.requestId)
      if (activeResolve) activeResolve.httpRequests.delete(payload.requestId)
      if (payload.error) {
        target.callback.call(globalThis.lx,new Error(payload.error), null, null)
      } else {
        const response = payload.response || {}
        if (typeof response.payload64 === 'string') {
          const raw=SourceBuffer.from(response.payload64,'base64')
          delete response.payload64
          response.raw=raw
          response.bytes=raw.length
          response.body=response.binary?raw:utf8String(raw)
          if(!response.binary) {
            try { response.body=JSON.parse(response.body) } catch (_) {}
          }
        } else if (response.binary && typeof response.body === 'string') {
          response.body = SourceBuffer.from(response.body, 'base64')
        }
        target.callback.call(globalThis.lx,null, response, response.body)
      }
      return
    }
    if (action === 'timeout') {
      const id = Number(dataJson)
      const callback = timers.get(id)
      if (callback) {
        timers.delete(id)
        try { callback() } catch (e) { console.error('timer callback', e && e.stack || e) }
      }
    }
  }
}
