import assert from 'node:assert/strict';
import test from 'node:test';
import {importRankings, publicHandle} from '../../main/resources/web/statsfm.js';

test('accepts public usernames and stats.fm links',()=>{
    for(const value of ['listener','@listener','https://stats.fm/listener','https://www.stats.fm/@listener/?share=1'])
        assert.equal(publicHandle(value),'listener');
    for(const value of ['','..','https://example.com/listener','https://stats.fm:8080/listener'])
        assert.throws(()=>publicHandle(value));
});

test('continues after unmatched tracks and counts unique Apple recordings separately per period',async t=>{
    const checkpoint={user:'listener',pages:{},matches:{}};
    const fetched=[];
    t.mock.method(globalThis,'fetch',async (url,options)=>{
        const query=new URL(url,'https://example.test').searchParams;
        assert.equal(query.get('user'),'listener');
        assert.equal(options.headers.Authorization,'Bearer test-token');
        const offset=Number(query.get('offset'));
        fetched.push([query.get('period'),offset]);
        const tracks=Array.from({length:offset===0?50:12},(_,n)=>({
            id:'statsfm-'+(offset+n),title:String(offset+n),artists:['A']
        }));
        return Response.json({tracks,nextOffset:offset===0?50:null});
    });
    const lookup=async tracks=>({recordingKeys:Object.fromEntries(tracks.filter(t=>Number(t.title)>2)
        .map(t=>[t.id,'apple-'+(t.title==='10'?'9':t.title)]))});
    const result=await importRankings(checkpoint,'test-token',lookup,()=>{},()=>{});
    assert.equal(result.partial,false);
    assert.equal(result.tracks.length,50);
    assert.equal(new Set(result.tracks.map(t=>t.recordingKey)).size,50);
    assert.ok(result.tracks.every(t=>t.periods.join(',')==='LONG,MEDIUM,SHORT'));
    assert.deepEqual(fetched,[['LONG',0],['LONG',50],['MEDIUM',0],['MEDIUM',50],['SHORT',0],['SHORT',50]]);
    const resumed=await importRankings(checkpoint,'test-token',()=>assert.fail('already matched'),()=>{},()=>{});
    assert.deepEqual(resumed,result);
    assert.equal(fetched.length,6);
});
