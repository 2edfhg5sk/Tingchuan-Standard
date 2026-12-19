const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict');
const adapter=fs.readFileSync('app/src/main/assets/fusion-adapter.js','utf8');
const meta={ver:'2.0.0','source-ver':'1.0.0',tag:'aabb','User-Agent':'fixture'};
let n=0;
async function check(allow,headers,expected,method='GET',kind='洛雪',url='http://source.example.org/item'){
 const context=vm.createContext({window:{}});
 vm.runInContext(adapter,context);
 const args='('+JSON.stringify(url)+','+JSON.stringify({headers,method})+')';
 const code=kind==='洛雪'?'lx.on("request",async()=> (await lx.request'+args+').body);lx.send("inited",{sources:{kw:{qualitys:["128k"]}}})':'exports.getMediaSource=async()=> (await require("axios").get'+args+').data';
 const task=context.runSource(code,{source:'kw'},kind,kind==='洛雪'?'128k':'standard',false,allow);
 const batch=context.window.pump().batch;
 if(expected==='ok'){
   assert.equal(batch.length,1);
   assert.equal(batch[0].url,url);
   assert.equal(batch[0].method,'GET');
   assert.equal(batch[0].body,'');
   if(headers.tag)assert.equal(batch[0].headers.tag,headers.tag);
   context.window.finish(batch[0].id,{status:200,body:'{"url":"https://media.example.org/track"}'});
 }else assert.equal(batch.length,0);
 await task;
 if(expected==='ok')assert.equal(context.window.out.url,'https://media.example.org/track');
 else assert.equal(context.window.out.reason,expected);
 n++;
}
(async()=>{
 await check(false,meta,'source_http');
 await check('true',meta,'source_http');
 await check(true,meta,'ok');
 await check(true,{},'ok','GET','MusicFree');
 await check(false,{},'source_http','GET','MusicFree');
 await check(true,{},'source_http_method','POST');
 await check(false,meta,'ok','GET','洛雪','https://source.example.org/item');
 for(const k of ['X-Card-Key','X-Request-Key','Cookie','Authorization','X-API-Key','x-Token','x-client','X-License'])
   await check(true,{...meta,[k]:'fixture'},'source_http_auth');
 for(const value of ['abc','听川 🌊','', 'line1\nline2']){
   const c=vm.createContext({window:{}});
   vm.runInContext(adapter,c);
   const code='lx.on("request",()=> "https://media.example.org/"+lx.utils.crypto.md5('+JSON.stringify(value)+')+"/"+lx.utils.crypto.md5(lx.currentScriptInfo.rawScript));lx.send("inited",{sources:{kw:{qualitys:["128k"]}}})';
   await c.runSource(code,{source:'kw'},'洛雪','128k',false,false);
   const hash=v=>require('node:crypto').createHash('md5').update(v).digest('hex');
   assert.equal(c.window.out.url,'https://media.example.org/'+hash(value)+'/'+hash(code));
   n++;
 }
 console.log('PASS '+n+' HTTP and LX contracts');
})().catch(e=>{console.error(e);process.exitCode=1});


