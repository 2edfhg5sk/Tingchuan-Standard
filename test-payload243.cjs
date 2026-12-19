const vm=require('node:vm'),fs=require('node:fs'),assert=require('node:assert/strict');
const adapter=fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8');
const ctx=vm.createContext({window:{},URL,TextEncoder,TextDecoder,btoa,atob});
vm.runInContext(adapter,ctx);
const url='https://example.org/song';
async function run(payload){
  await ctx.runSource('exports.getMediaSource=()=>('+JSON.stringify(payload)+')',{source:'tx'},'MusicFree');
  return ctx.window.out;
}
(async()=>{
  for(const sample of [{result:{play_url:url}},JSON.stringify({data:[{audioUrl:url}]}),{data:{music_url:url,trial:'0'},preview:'false'},[{src:url}],{url,headers:{dummy:''}}])
    assert.equal((await run(sample)).url,url);
  for(const sample of [{isPreview:'1',result:{url}},{result:[{url,is_trial:'true'}]},{data:JSON.stringify({preview:true,url})}])
    assert.equal((await run(sample)).reason,'preview');
  assert.equal((await run({result:{url,header:{Cookie:'x'}}})).reason,'headers');
  assert.equal((await run([{url},{url}])).reason,'empty');
  console.log('PASS 10 nested audio, trial flags, ambiguous results and header isolation');
})().catch(e=>{console.error(e);process.exitCode=1});
