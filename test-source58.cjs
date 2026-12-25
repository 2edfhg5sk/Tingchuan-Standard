const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict')
const source=fs.readFileSync('app/src/main/assets/music_source_preload.js','utf8')
const tick=()=>new Promise(r=>setImmediate(r))
;(async()=>{
 const received=[]
 const ctx=vm.createContext({__music_source_native_call__:(a,b)=>received.push([a,JSON.parse(b)])})
 vm.runInContext(source+'\nmusic_source_setup("{}");',ctx)
 vm.runInContext(`
 lx.send("inited",{sources:{WY:{type:"music",actions:["musicUrl"],qualitys:["HD"],gzQualityAliases:{HD:"320K"}}}})
 globalThis.aborts=0
 lx.on("request", ({info,action})=>{
   if(action==="cancelMusicUrl"){aborts++;return}
   if(info.type!=="HD"||!info.gzPlayback||!info.signal)throw Error("protocol")
   if(info.musicInfo.missing)throw Error("GZ_QUALITY_DIFFERENT: missing")
   info.signal.addEventListener("abort",()=>aborts++)
   return new Promise((resolve,reject)=>{
    lx.request("https://example.org/",{headers:{Range:"bytes=0-3"},binary:true},function(e,r,b){
      if(this!==lx||b[3]!==255||r.raw.length!==4||r.bytes!==4||r.headers["content-range"]!=="bytes 0-3/50")return reject(Error("shape"))
      resolve({url:"https://example.org/song",gzPlayback:{quality:"flac",expiresAt:2200000000}})
    })
   })
 })
 `,ctx)
 const send=(a,p)=>ctx.__music_source_handle__(a,JSON.stringify(p))
 const request=(id,extra={})=>send("resolve",{requestId:id,source:"wy",quality:"320k",musicInfo:extra})
 request("first")
 send("cancelResolve",{requestId:"first"})
 assert.equal(ctx.aborts,2)
 assert(received.some(([a])=>a==="httpCancel"))
 request("second")
 const h=received.filter(([a])=>a==="httpRequest").at(-1)[1]
 assert.equal(h.options.headers.Range,"bytes=0-3")
 send("httpResponse",{requestId:h.requestId,response:{binary:true,payload64:"SUQz/w==",headers:{"content-range":"bytes 0-3/50"}}})
 await tick()
 const result=received.filter(([a])=>a==="resolveResult").at(-1)[1]
 assert.equal(result.quality,"flac")
 assert.equal(result.expiresAt,2200000000000)
 request("third",{missing:true})
 assert.equal(received.filter(([a])=>a==="resolveResult").at(-1)[1].reason,"quality")
 console.log("OK raw bytes / callbacks / aliases / cancellation / nested expiry / missing tier")
})().catch(e=>{console.error(e);process.exitCode=1})
