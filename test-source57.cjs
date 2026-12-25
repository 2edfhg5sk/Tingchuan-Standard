const fs=require('node:fs'),vm=require('node:vm'),assert=require('node:assert/strict')
const read=name=>fs.readFileSync('app/src/main/assets/'+name+'.js','utf8')
async function test(code) {
 const events={}
 const ctx=vm.createContext({__music_source_native_call__:(a,b)=>events[a]=JSON.parse(b)})
 vm.runInContext(read('music_source_preload')+'\nmusic_source_setup("{}");\n'+read('musicfree_bridge')+'\n'+code,ctx)
 const args={requestId:'a',quality:'320k',source:'wy',musicInfo:{name:'晴天',singer:'周杰伦',duration:269}}
 ctx.__music_source_handle__('resolve',JSON.stringify(args))
 await new Promise(r=>setImmediate(r))
 assert.equal(events.resolveResult.status,true,JSON.stringify(events.resolveResult))
 return events
}
;(async()=>{
 const lx=await test(`lx.on('request',({source,info})=>({data:{url:'https://example.org/'+source+'/'+info.type,headers:{Referer:'music'},quality:'FLAC'}}))
 lx.send('inited',{sources:{WY:{type:'music',actions:['musicUrl'],qualities:['320K','128K','FlAc'],downloadQualities:['FLAC']}}})`)
 assert.deepEqual(lx.init.info.sources.wy.downloads,['flac'])
 assert.deepEqual(lx.init.info.sources.wy.qualitys,['320k','128k','flac'])
 assert.equal(lx.resolveResult.url,'https://example.org/WY/320K')
 assert.equal(lx.resolveResult.headers.Referer,'music')
 const mf=await test(`musicFreeLoad((module,exports,require)=>{module.exports={platform:'demo',search:async()=>({data:[{artist:'周杰伦',title:'晴天',id:123,duration:269}]}),getMediaSource:async (track,q)=>({url:'https://example.org/'+track.id+'/'+q})}})`)
 assert.equal(mf.resolveResult.url,'https://example.org/123/high')
 const alias=await test(`lx.on('request',({info})=>({url:'https://example.org/'+info.type,expiresAt:2200000000}))
 lx.send('inited',{sources:{WY:{type:'Music',actions:['musicUrl'],gzQualityAliases:{HDX:'320K'},gzQualityLabels:{HDX:'高清'},qualities:{HDX:true},downloadQuality:'192K,FLAC'}}})`)
 assert.equal(alias.resolveResult.url,'https://example.org/HDX')
 assert.equal(alias.resolveResult.quality,'')
 assert.equal(alias.resolveResult.expiresAt,2200000000000)
 assert.deepEqual(alias.init.info.sources.wy.downloads,['192k','flac'])
 assert.equal(alias.init.info.sources.wy.labels['320k'],'高清')
 console.log('LX + MusicFree OK')
})().catch(e=>{console.error(e);process.exitCode=1})

