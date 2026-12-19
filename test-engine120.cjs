const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const adapter=fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8');
function context(){const ctx=vm.createContext({window:{},setTimeout,clearTimeout,TextEncoder,TextDecoder});vm.runInContext(adapter,ctx);return ctx}
(async()=>{
const track={title:'Fixture',artist:'Test',source:'wy',duration:180};
let ctx=context();
await ctx.runSource(`lx.on('request',({info})=>'https://example.org/'+info.type);setTimeout(()=>lx.send('inited',{sources:{wy:{actions:['musicUrl'],qualitys:['128k']}}}),5)`,track,'洛雪');
assert.equal(ctx.window.out.url,'https://example.org/128k');
ctx=context();await ctx.runSource(`lx.on('request',()=>{throw Error('wrong dispatch')});lx.send('inited',{sources:{tx:{}}})`,track,'洛雪');assert.equal(ctx.window.out.reason,'unsupported_source');
ctx=context();const job=ctx.runSource(`const a=require('axios');module.exports={getMediaSource:async()=> (await a.post('https://example.org/fixture',{id:17})).data}`,track,'MusicFree');
const req=ctx.window.pump().batch[0];assert.equal(req.method,'POST');assert.equal(req.body,'{"id":17}');ctx.window.finish(req.id,{status:200,body:'{"url":"https://example.org/demo.mp3"}'});await job;assert.equal(ctx.window.out.url,'https://example.org/demo.mp3');
ctx=context();await ctx.runSource(`lx.send('inited',{});lx.on('request',()=>{lx.request('https://example.org/q',{},()=>{})();return 'https://example.org/r'})`,track,'洛雪');const state=ctx.window.pump();assert.equal(state.cancel[0],state.batch[0].id);
ctx=context();await ctx.runSource(`module.exports={getMediaSource:async()=>require('axios').get('https://example.org',{headers:{cookie:'x'}})}`,track,'MusicFree');assert(ctx.window.out.error);assert.equal(ctx.window.pending.length,0);
console.log('PASS 5 lifecycle, capability, POST, cancellation, header isolation fixtures');
})().catch(err=>{console.error(err);process.exitCode=1});
