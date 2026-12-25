// CommonJS adapter for MusicFree media plugins. Only the host's LX network bridge is exposed.
globalThis.musicFreeLoad = factory => {
  const module = {exports:{}}
  const axios = (url, options={}) => new Promise((resolve,reject) => {
    const cfg = typeof url === 'string' ? {...options,url} : url
    const query = Object.entries(cfg.params || {}).map(([k,v]) => encodeURIComponent(k)+'='+encodeURIComponent(v)).join('&')
    const target = cfg.url + (query ? (cfg.url.includes('?')?'&':'?') + query : '')
    const json = cfg.data && typeof cfg.data === 'object' && !(cfg.data instanceof ArrayBuffer) && !ArrayBuffer.isView(cfg.data)
    lx.request(target, {method:cfg.method || 'get',headers:{...(json?{'Content-Type':'application/json'}:{}),...cfg.headers},
      body:json?JSON.stringify(cfg.data):cfg.data,timeout:cfg.timeout,responseType:cfg.responseType}, (err,res,data) => {
        if (err) return reject(err)
        const result = {data,status:res.statusCode,headers:res.headers}
        if (result.status >= 400) return reject(Object.assign(new Error('HTTP '+result.status), {response:result}))
        resolve(result)
      })
  })
  axios.get=(url,config)=>axios(url,config)
  axios.post=(url,data,config)=>axios(url,{...config,data,method:'post'})
  axios.default=axios
  axios.request=axios
  axios.create=(defaults={})=>{
    const api=(url,opts={})=>{
      const cfg=typeof url==='string'?{...opts,url}:url
      return axios({...defaults,...cfg,headers:{...defaults.headers,...cfg.headers},
        url:defaults.baseURL&&!/^https?:/.test(cfg.url)?defaults.baseURL.replace(/\/$/,'')+'/'+cfg.url.replace(/^\//,''):cfg.url})
    }
    api.request=api
    api.get=(url,opts)=>api(url,opts)
    api.post=(url,data,opts)=>api(url,{...opts,method:'post',data})
    return api
  }
  factory(module,module.exports,name=>{
    if(name==='axios') return axios
    if(name==='crypto-js') return globalThis.CryptoJS
    if(name==='qs' || name==='querystring') return {
      stringify:obj=>Object.entries(obj).map(([k,v])=>encodeURIComponent(k)+'='+encodeURIComponent(v)).join('&'),
      parse:s=>Object.fromEntries(String(s).split('&').map(pair=>pair.split('=').map(decodeURIComponent)))
    }
    if(name==='@react-native-async-storage/async-storage') throw new Error('插件需要独立存储')
    throw new Error('MusicFree 暂未内置依赖 '+name)
  })
  const plugin=module.exports.default || module.exports
  if(typeof plugin.getMediaSource!=='function') throw new Error('插件缺少 getMediaSource')
  const levels={standard:'128k',high:'320k',super:'flac',low:'128k'}
  const declared=Array.isArray(plugin.supportedQuality)?plugin.supportedQuality:['standard','high','super']
  const qualities=declared.map(q=>levels[String(q).toLowerCase()]||q)
  const saves=plugin.downloadQualities ?? plugin.downloadQualitys ?? plugin.supportedDownloadQuality
  const downloadQualitys=Array.isArray(saves)?saves.map(q=>levels[String(q).toLowerCase()]||q):saves
  const sources={}
  for(const source of ['tx','wy','kg','kw','mg','qs']) sources[source]={type:'music',actions:['musicUrl'],qualitys:qualities,downloadQualitys}
  const clean=x=>String(x||'').normalize('NFKC').toLowerCase().replace(/[\s.,，·-]/g,'')
  lx.on('request',async ({info})=>{
    const m=info.musicInfo
    let track={...m,id:m.id||m.songmid||m.mid||m.songid,platform:plugin.platform,title:m.name,artist:m.singer,album:m.albumName}
    if(typeof plugin.search==='function') {
      const result=await plugin.search(m.name+' '+m.singer,1,'music')
      const rows=Array.isArray(result)?result:result && result.data
      const artist=clean(m.singer)
      const hit=(rows||[]).find(x=>clean(x.title)===clean(m.name) &&
        (!artist || (clean(x.artist) && (clean(x.artist).includes(artist)||artist.includes(clean(x.artist))))) &&
        (!x.duration || !m.duration || Math.abs(Number(x.duration)-Number(m.duration))<=5))
      if(!hit) throw new Error('MusicFree 未匹配同名同歌手录音')
      track=hit
    }
    const list=info.isDownload&&Array.isArray(saves)?saves:declared
    const quality=list.find(q=>(levels[String(q).toLowerCase()]||q)===info.type) || info.type
    return plugin.getMediaSource(track,quality)
  })
  lx.send('inited',{sources})
}
