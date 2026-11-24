import assert from 'node:assert/strict';
import test from 'node:test';
import {verifiedConnection} from '../../main/resources/web/statsfm-connect.js';

function browser(t,{receipt,claim,status=204}){
    const pending='tp.statsfm.connect',store=new Map(),requests=[];
    if(receipt)store.set(pending,JSON.stringify({receipt,channel:'device',expires:Date.now()+60000}));
    const location={hash:claim?'#statsfm-claim='+claim:'',pathname:'/',search:''};
    const globals={
        location,history:{replaceState(){location.hash='';}},window:{addEventListener(){}},
        sessionStorage:{getItem:key=>store.get(key)??null,setItem:(key,value)=>store.set(key,value),removeItem:key=>store.delete(key)},
        BroadcastChannel:undefined
    };
    for(const [key,value] of Object.entries(globals)){
        const old=Object.getOwnPropertyDescriptor(globalThis,key);
        Object.defineProperty(globalThis,key,{configurable:true,value});
        t.after(()=>{if(old)Object.defineProperty(globalThis,key,old);else delete globalThis[key];});
    }
    t.mock.method(globalThis,'fetch',async (url,options)=>{
        requests.push({url,...options});
        return new Response(null,{status});
    });
    return {location,requests,store};
}

test('a callback opened without the initiating receipt is scrubbed and cannot redeem',t=>{
    const {location,requests}=browser(t,{claim:'only-claim'});
    const connection=verifiedConnection(()=>{},assert.fail);
    connection.resume();
    assert.equal(location.hash,'');
    assert.equal(connection.pending,false);
    assert.equal(requests.length,0);
});

test('receipt without callback waits and cancellation immediately revokes it',t=>{
    const {requests,store}=browser(t,{receipt:'only-receipt'});
    const connection=verifiedConnection(()=>{},assert.fail);
    connection.resume();
    assert.equal(requests.length,0);
    connection.cancel();
    assert.equal(connection.pending,false);
    assert.equal(store.size,0);
    assert.equal(requests.length,1);
    assert.equal(requests[0].method,'DELETE');
    assert.equal(requests[0].headers.Authorization,'Bearer only-receipt');
});

test('a terminal provider error clears the paired proof and receipt',async t=>{
    const {requests,store}=browser(t,{receipt:'device-receipt',claim:'return-claim',status:502});
    let report;
    const result=new Promise(resolve=>{report=resolve;});
    const connection=verifiedConnection(report,assert.fail);
    connection.resume();
    assert.match(await result,/stats.fm/);
    assert.equal(requests.length,1);
    assert.deepEqual(requests[0].headers,{Authorization:'Bearer device-receipt','X-StatsFM-Claim':'return-claim'});
    assert.equal(connection.pending,false);
    assert.equal(store.size,0);
});

test('missing Spotify link tells the player where to connect it without accepting the session',async t=>{
    const {store}=browser(t,{receipt:'device-receipt',claim:'return-claim',status:422});
    let report;
    const result=new Promise(resolve=>{report=resolve;});
    const connection=verifiedConnection(report,assert.fail);
    connection.resume();
    assert.equal(await result,'Połącz Spotify w stats.fm i spróbuj ponownie.');
    assert.equal(connection.pending,false);
    assert.equal(store.size,0);
});
