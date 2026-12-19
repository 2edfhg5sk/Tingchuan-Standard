const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{}});
vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
const lx=`lx.on(lx.EVENT_NAMES.request,({info})=>'https://example.org/'+info.type);lx.send(lx.EVENT_NAMES.inited,{sources:{qs:{actions:['musicUrl'],qualitys:['128k','320k','flac']}}})`;
const mf=`module.exports={supportedQualities:['standard','high','super'],getMediaSource:(t,q)=>({url:'https://example.org/'+q})}`;
(async()=>{
 for(const [pref,x,y] of [['standard','128k','standard'],['exhigh','320k','high'],['lossless','flac','super']]){
  for(const [code,kind,want] of [[lx,'洛雪',x],[mf,'MusicFree',y]]){
   await ctx.runSource(code,{source:'qs',preferred:pref},kind,'',false);
   assert.equal(ctx.window.out.url,'https://example.org/'+want);
  }
 }
 await ctx.runSource(lx,{source:'qs',preferred:'lossless'},'洛雪','128k',false);
 assert.equal(ctx.window.out.url,'https://example.org/128k');
 console.log('Soda preference and explicit quality: 7 passed');
})().catch(e=>{console.error(e);process.exitCode=1})
