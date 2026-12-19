const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{}});vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
(async()=>{
const song={title:'Name',artist:'Artist',duration:180};
for(const [kind,js] of [['洛雪',`lx.on(lx.EVENT_NAMES.request,()=>new Promise((resolve,reject)=>lx.request('https://example.org/test',{method:'GET'},(err,resp,body)=>err?reject(err):resolve(body.url))))`],['MusicFree',`const axios=require('axios');module.exports={getMediaSource:async()=> (await axios.get('https://example.org/test')).data}`]]){
const call=ctx.runSource(js,song,kind);const req=ctx.window.pending.shift();assert.equal(req.url,'https://example.org/test');ctx.window.finish(req.id,{status:200,body:JSON.stringify({url:'https://example.org/music.flac'})});await call;assert.equal(ctx.window.out.url,'https://example.org/music.flac')}
console.log('PASS 2 host-scoped GET queue fixtures');})();
