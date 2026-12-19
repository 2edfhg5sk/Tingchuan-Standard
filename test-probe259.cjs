const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{}});
vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
const url='https://media.example.org/sample.mp3';
async function run(code,kind='MusicFree',level=null,probe=null){
 await ctx.runSource(code,{source:'tx',duration:8,title:'Sample',artist:'Artist'},kind,level,probe);
 return JSON.parse(JSON.stringify(ctx.window.out));
}
(async()=>{
 const code='lx.on("request",()=>({data:{songUrl:"'+url+'"}}));lx.send("inited",{sources:{tx:{actions:["musicUrl"],qualitys:"128k,320k",downloadQualitys:"128k"}}})';
 assert.deepEqual((await run(code,'洛雪',null,'all')).platforms.tx.save,['128k']);
 assert.equal((await run(code,'洛雪','128k')).url,url);
 assert.equal((await run(code.replace("songUrl:","preview:true,songUrl:"),'洛雪','128k')).reason,'preview');
 for(const msg of ['未找到音源','track not found','无此歌曲','歌曲不存在！']){
   assert.equal((await run('exports.getMediaSource=()=>{throw '+JSON.stringify(msg)+'}')).reason,'empty');
 }
 for(const msg of ['HTTP 401','未找到音源：授权失败','请求超时','账号异常']){
   assert.notEqual((await run('exports.getMediaSource=()=>{throw Error('+JSON.stringify(msg)+')}')).reason,'empty');
 }
 console.log('PASS 11 adapter assertions');
})().catch(e=>{console.error(e);process.exitCode=1});
