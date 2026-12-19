const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const ctx=vm.createContext({window:{}});
vm.runInContext(fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8'),ctx);
const url='https://media.example.org/song.mp3';
async function run(js,kind='MusicFree',quality='',probe=false){
 ctx.calls=[];
 await ctx.runSource(js,{source:'tx',title:'Spring',artist:'Singer',duration:192,playOrder:kind==='MusicFree'?['high','standard']:['320k','128k']},kind,quality,probe);
 return JSON.parse(JSON.stringify(ctx.window.out));
}
const cases=[];
function check(name,fn){cases.push([name,fn])}
for (const kind of ['MusicFree','洛雪']){
 function code(body){return kind==='MusicFree'?
  'exports.supportedQualities=["high","standard"];exports.getMediaSource=async(s,q)=>{calls.push(q);'+body+'}':
  'lx.on("request",async ({info:{type:q}})=>{calls.push(q);'+body+'});lx.send("inited",{sources:{tx:{qualitys:["320k","128k"]}}})'}
 const hi=kind==='MusicFree'?'high':'320k';
 for(const empty of ['return {url:""}','throw Error("quality unavailable")','return {data:{playUrl:null}}']){
  const js=code('if(calls.length===1){'+empty+'}return "'+url+'"');
  check(kind+' auto '+empty,async()=>{assert.equal((await run(js,kind)).url,url);assert.equal(ctx.calls.length,2)});
  check(kind+' manual '+empty,async()=>{assert.equal((await run(js,kind,hi)).reason,'empty');assert.equal(ctx.calls.length,1)});
 }
 for (const [body,reason] of [['return {code:403,data:null}','denied'],['return {status:429,data:{}}','rate_limit'],['throw Error("HTTP 401")','denied'],['return {url:"",isTrial:true}','preview'],['return {header:{Cookie:"placeholder"}}','headers'],['return {message:"no response"}','invalid_response'],['return ["one","two"]','empty'],['return "HTTP 403"','denied'],['return {data:{status:401,playUrl:""}}','denied'],['return {data:{isPreview:true,url:""}}','preview']]){
  check(kind+' terminal '+body,async()=>{assert.equal((await run(code(body),kind)).reason,reason);assert.equal(ctx.calls.length,1)});
 }
}
check('MF clock and nested rows',async()=>{
 const js='exports.search=()=>({data:{music:{list:[{name:"Spring",singer:"Singer",duration:"00:03:12"}]}}});exports.getMediaSource=()=>"'+url+'"';
 assert.equal((await run(js)).url,url);
 assert.equal((await run(js.replace("03:12","03:40"))).reason,'different recording');
});
check('LX init failure',async()=>assert.equal((await run('throw new TypeError("no bridge")','洛雪','','all')).reason,'init_api'));
check('LX reported inactive',async()=>assert.equal((await run('lx.send("inited",{status:false,sources:{tx:{}}})','洛雪','','all')).reason,'init'));
(async()=>{let fails=0;for(const [name,fn] of cases)try{await fn()}catch(err){console.error('FAIL',name,err.actual,err.expected);fails++}
 console.log('passed',cases.length-fails,'failed',fails);process.exitCode=Number(fails>0)})();
