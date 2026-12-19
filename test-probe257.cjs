const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{}});
vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
const url='https://media.example.org/sample.mp3';
async function run(code,kind='MusicFree',level=null,probe=null){
 await ctx.runSource(code,{source:'tx',duration:8,title:'Sample',artist:'Artist'},kind,level,probe);
 return JSON.parse(JSON.stringify(ctx.window.out));
}
(async()=>{
 const lx='lx.on("request",()=>({data:{},result:{body:{stream_url:"'+url+'"}}}));lx.send("inited",{sources:{tx:{actions:{musicUrl:true},qualitys:"128k, 320k"},wy:{actions:{musicUrl:false}}}})';
 const info=await run(lx,'洛雪',null,'all');
 assert.deepEqual(info.platforms,{tx:{play:['128k','320k'],save:null}});
 assert.equal((await run(lx,'洛雪','320k')).url,url);
 assert.equal((await run(lx,'洛雪','flac')).reason,'unsupported_source');
 const mf='exports.search=()=>[{songName:"Sample",artistName:"Artist",durationMs:8000}];exports.getMediaSource=()=>({response:{playURL:"'+url+'"}})';
 assert.equal((await run(mf)).url,url);
 assert.equal((await run(mf.replace('8000','18000'))).reason,'different recording');
 for(const [prop,reason] of [['trial:true','preview'],['headers:{cookie:"x"}','headers']])
   assert.equal((await run(mf.replace('response:{','response:{'+prop+','))).reason,reason);
 for(const key of ['X-Request-Key','X-Card-Key']){
   const result=await run('exports.getMediaSource=()=>require("axios").get("https://example.org",{headers:{"'+key+'":"placeholder"}})');
   assert.equal(result.reason,'source_config');assert.equal(ctx.window.pending.length,0);
 }
 console.log('PASS 9 probe compatibility and isolation assertions');
})().catch(e=>{console.error(e);process.exitCode=1});
