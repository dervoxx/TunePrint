const endpoint='/api/statsfm/connect';
const pendingKey='tp.statsfm.connect';
const popupKey='tp.statsfm.popup';
const signalKey=id=>'tp.statsfm.return.'+id;
const validSecret=value=>typeof value==='string' && value.length>0 && value.length<=2048 && !/[\s\u0000-\u001f]/.test(value);

export async function connectAvailable(){
    try{
        const response=await fetch(endpoint+'/config',{cache:'no-store',signal:AbortSignal.timeout(8000)});
        return response.ok && (await response.json()).available===true;
    }catch{return false;}
}

export function verifiedConnection(onChange,onAccount){
    let flow=null, popup=null, channel=null, timer, inFlight=false;
    let returnMessage='';
    const fragment=new URLSearchParams(location.hash.slice(1));
    const hasClaim=fragment.has('statsfm-claim');
    const claim=fragment.get('statsfm-claim');
    if(hasClaim)history.replaceState(history.state,'',location.pathname+location.search);
    try{flow=JSON.parse(sessionStorage.getItem(pendingKey));}catch{sessionStorage.removeItem(pendingKey);}
    const popupId=sessionStorage.getItem(popupKey);
    // A provider popup carries only its private channel name. The receipt stays in the initiating tab.
    if(hasClaim && popupId){
        sessionStorage.removeItem(popupKey);
        if(validSecret(claim)){
            if(typeof BroadcastChannel!=='undefined'){
                const sender=new BroadcastChannel(signalKey(popupId));
                sender.postMessage(claim);sender.close();
            }
            try{
                localStorage.setItem(signalKey(popupId),claim);
                localStorage.removeItem(signalKey(popupId));
            }catch{}
            returnMessage='Przekazano potwierdzenie. Możesz wrócić do karty TunePrint.';
            window.close();
        }
    }else if(hasClaim && flow && validSecret(claim)){
        flow.claim=claim;
        sessionStorage.setItem(pendingKey,JSON.stringify(flow));
    }else if(hasClaim){
        returnMessage='Rozpocznij logowanie w tej karcie TunePrint.';
    }
    function stop(){
        clearTimeout(timer);
        sessionStorage.removeItem(pendingKey);
        channel?.close();channel=null;
        try{popup?.close();}catch{}
        popup=null;flow=null;inFlight=false;
    }
    function fail(text){stop();onChange(text);}
    function revoke(receipt){
        if(validSecret(receipt))void fetch(endpoint+'/result',{method:'DELETE',
            headers:{Authorization:'Bearer '+receipt},cache:'no-store',keepalive:true}).catch(()=>{});
    }
    function accept(value){
        if(!flow || !validSecret(value) || flow.claim)return;
        flow.claim=value;
        sessionStorage.setItem(pendingKey,JSON.stringify(flow));
        void check();
    }
    window.addEventListener('storage',event=>{
        if(flow && event.key===signalKey(flow.channel))accept(event.newValue);
    });
    function listen(){
        if(typeof BroadcastChannel!=='undefined'){
            channel=new BroadcastChannel(signalKey(flow.channel));
            channel.onmessage=event=>{if(event.origin===location.origin)accept(event.data);};
        }
    }
    async function check(){
        clearTimeout(timer);
        const current=flow;
        if(!current || inFlight)return;
        if(Date.now()>=current.expires){fail('Logowanie wygasło. Spróbuj ponownie.');return;}
        if(current.claim && current.receipt){
            inFlight=true;
            try{
                const response=await fetch(endpoint+'/result',{headers:{Authorization:'Bearer '+current.receipt,
                    'X-StatsFM-Claim':current.claim},cache:'no-store',signal:AbortSignal.timeout(10000)});
                if(flow!==current)return;
                if(response.status===200){
                    const result=await response.json();
                    if(flow!==current)return;
                    if(!result.account?.token || !result.source){
                        fail('Nie udało się potwierdzić profilu.');return;
                    }
                    stop();
                    try{await onAccount(result);}catch{onChange('Nie udało się zapisać potwierdzonego profilu. Spróbuj ponownie.');}
                    return;
                }
                if(response.status===502){fail('stats.fm nie potwierdza logowania. Spróbuj ponownie.');return;}
                if(response.status===422){fail('Połącz Spotify w stats.fm i spróbuj ponownie.');return;}
                if(response.status===410){fail('Logowanie wygasło. Spróbuj ponownie.');return;}
                if(response.status!==202 && response.status<500 && response.status!==429){
                    fail('Nie udało się potwierdzić logowania. Rozpocznij je ponownie.');return;
                }
            }catch{ /* A background tab or an offline device can resume until the receipt expires. */ }
            finally{if(flow===current)inFlight=false;}
        }
        if(flow===current)timer=setTimeout(check,1500);
    }
    async function start(){
        if(flow)return;
        // Open synchronously while the click still grants popup permission. Phones use this tab.
        const mobile=matchMedia('(pointer:coarse) and (max-width:800px)').matches;
        if(!mobile){try{popup=window.open('about:blank','_blank','popup,width=500,height=720');}catch{popup=null;}}
        const current={channel:crypto.randomUUID(),expires:Date.now()+10*60*1000};
        flow=current;
        if(popup){
            try{popup.opener=null;popup.sessionStorage.setItem(popupKey,current.channel);}
            catch{popup.close();popup=null;}
        }
        onChange();
        try{
            const response=await fetch(endpoint+'/start',{method:'POST',cache:'no-store',signal:AbortSignal.timeout(15000)});
            if(!response.ok)throw Error();
            const result=await response.json(),url=new URL(result.authorizationUrl);
            if(url.protocol!=='https:' || url.username || url.password || !validSecret(result.receipt))throw Error();
            if(flow!==current){revoke(result.receipt);return;}
            current.receipt=result.receipt;
            sessionStorage.setItem(pendingKey,JSON.stringify(current));
            if(popup && !popup.closed){
                listen();popup.location.replace(url.href);void check();
            }else{location.assign(url.href);}
        }catch{if(flow===current)fail('Nie udało się rozpocząć logowania. Spróbuj ponownie.');}
    }
    return {
        get pending(){return !!flow;},
        start,
        cancel(){const receipt=flow?.receipt;stop();onChange();revoke(receipt);},
        resume(){
            if(returnMessage){onChange(returnMessage);return;}
            if(!flow)return;
            if(!validSecret(flow.receipt) || !flow.channel || !Number.isFinite(flow.expires)){stop();onChange();return;}
            listen();void check();
        }
    };
}
