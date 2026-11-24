import {importRankings, publicHandle, periods} from './statsfm.js?v=__WEB_VERSION__';
import {RoundAudio} from './round-audio.js?v=__WEB_VERSION__';

const view = document.querySelector('#view');
const notice = document.querySelector('#notice');
const unmute = document.querySelector('#unmute');
const modes = {OWNERS:'Czyj to utwór?',TITLE:'Jaki to tytuł?',ARTIST:'Kto wykonuje ten utwór?'};
const safe = value => String(value ?? '').replace(/[&<>"']/g, c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'})[c]);
function icon(name){
    return `<svg class="tabler-icon" aria-hidden="true" focusable="false" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><use href="/tabler.svg?v=__WEB_VERSION__#${name}"/></svg>`;
}
function dialogHead(id,title){
    return `<header class="dialog-head"><h2 id="${id}">${title}</h2><button type="button" class="icon-button" data-dismiss-dialog aria-label="Zamknij">${icon('x')}</button></header>`;
}
function outsideDialog(dialog,event){
    const {left,top,right,bottom}=dialog.getBoundingClientRect();
    return event.clientX<left || event.clientX>right || event.clientY<top || event.clientY>bottom;
}
let pressedBackdrop=null;
document.addEventListener('pointerdown',e=>{
    const dialog=e.target.closest('dialog.game-dialog[open]');
    pressedBackdrop=dialog && e.target===dialog && outsideDialog(dialog,e)?dialog:null;
});
document.addEventListener('pointercancel',()=>{pressedBackdrop=null;});
document.addEventListener('click',e=>{
    const dialog=e.target.closest('dialog.game-dialog[open]'),startedOutside=pressedBackdrop===dialog;
    pressedBackdrop=null;
    if(!dialog)return;
    if(e.target.closest('[data-dismiss-dialog]') || (startedOutside && e.target===dialog && outsideDialog(dialog,e)))dialog.close();
});
document.addEventListener('keydown',e=>{
    const dialog=e.target.closest('dialog.game-dialog[open]');
    if(!dialog || e.key!=='Tab')return;
    const items=[...dialog.querySelectorAll('button:not(:disabled), a[href], input:not(:disabled), select:not(:disabled), [tabindex="0"]')]
        .filter(el=>el.getClientRects().length);
    if(!items.length)return;
    if(e.shiftKey && document.activeElement===items[0]){e.preventDefault();items.at(-1).focus();}
    else if(!e.shiftKey && document.activeElement===items.at(-1)){e.preventDefault();items[0].focus();}
});
const btn = (id,label,primary=false,disabled=false) => `<button id="${id}" class="${primary?'primary':''}" ${disabled?'disabled':''}>${safe(label)}</button>`;
const read = (key,fallback) => JSON.parse(sessionStorage.getItem(key) || 'null') ?? fallback;
const storedIdentity=read('tp.identity',null);
let tracks = (storedIdentity?.tracks ?? read('tracks',[])).map(track=>({...track,periods:track.periods ?? ['MEDIUM']})), membership = read('room',null), room = null, rooms = null;
if(tracks.some(track=>!track.recordingKey))tracks=[];
const excludedTracks = new Set(storedIdentity?.excluded ?? read('excludedTracks',[]));
const filterNames = {LONG:'All-time', MEDIUM:'6 miesięcy', SHORT:'Miesiąc'};
let libraryPeriod = '';
const tileCheck=`<span class="tile-check" aria-hidden="true">${icon('check')}</span>`;
function selectedTracks(){return tracks.filter(track=>!excludedTracks.has(track.recordingKey || track.id));}
function canEnter(){return !!account?.token && !!nickname.trim() && selectedTracks().length>0;}
function refreshLibrary(){
    const count=selectedTracks().length;
    for(const el of view.querySelectorAll('[data-count]'))el.textContent=count+' z '+tracks.length;
    for(const button of view.querySelectorAll('.home-actions button')) button.disabled=!canEnter();
    for(const button of view.querySelectorAll('[data-period]')) button.setAttribute('aria-pressed',String(libraryPeriod===button.dataset.period));
    const visible=tracks.filter(track=>!libraryPeriod || track.periods.includes(libraryPeriod));
    for(const row of view.querySelectorAll('.track[data-periods]')) row.hidden=!!libraryPeriod && !row.dataset.periods.split(' ').includes(libraryPeriod);
    view.querySelector('#filter-empty').hidden=visible.length!==0;
}
let account=storedIdentity?.account ?? read('tp.account',null);
let source=storedIdentity?.source || '';
let retryCheckpoint=storedIdentity?.retry?.user ? storedIdentity.retry : null;
let editingSource=false, register=false;
let profileRequest=0;
function clearIdentity(){
    profileRequest++;
    nickname='';sessionStorage.removeItem('tp.nick');localStorage.removeItem('nick');
    account=null; tracks=[]; excludedTracks.clear(); libraryPeriod='';
    source=''; retryCheckpoint=null; editingSource=false;
    for(const key of ['tp.identity','tp.account','tracks','excludedTracks','tp.partial','tp.importRetry'])sessionStorage.removeItem(key);
}
async function accountRequest(path,method,token){
    const response=await fetch(path,{method,headers:{Authorization:'Bearer '+token},cache:'no-store',signal:AbortSignal.timeout(20000)});
    if(!response.ok){
        const error=Error(response.status===401?'Zaloguj się ponownie, żeby otworzyć konto.':'Nie udało się pobrać danych konta. Spróbuj ponownie.');
        error.status=response.status;throw error;
    }
    return response.json();
}
function saveIdentity(){
    const identity={account,tracks,excluded:[...excludedTracks],nickname,source,retry:retryCheckpoint};
    try{sessionStorage.setItem('tp.identity',JSON.stringify(identity));}
    catch(error){
        if(error.name!=='QuotaExceededError' || !retryCheckpoint)throw error;
        identity.retry={user:retryCheckpoint.user,pages:{},matches:{}};
        sessionStorage.setItem('tp.identity',JSON.stringify(identity));
    }
}
function storeAccount(profile,token){
    account={...profile,token:profile.token || token};
    saveIdentity();
}
function accountIdentity(){
    const name=account?.name || (account?'Gracz TunePrint':'Zaloguj się');
    let photo='';
    try{const url=new URL(account?.imageUrl); if(url.protocol==='https:')photo=`<img src="${safe(url.href)}" alt="" referrerpolicy="no-referrer">`;}catch{}
    return `<span class="account-photo">${avatar(name)}${photo}</span><span class="profile-label"><small>Konto TunePrint</small><strong>${safe(name)}</strong></span>`;
}
function accountBody(){
    if(!account)return '';
    const stats=account.stats || {};
    const hitPercent=stats.rounds?Math.round(100*(stats.guessed || 0)/stats.rounds):0;
    return `<div class="account-identity">${accountIdentity()}</div><dl class="account-stats">${[
        ['device-gamepad-2','Gry',stats.games],['trophy','Wygrane',stats.wins],['check','Odgadnięte',stats.guessed],
        ['list-numbers','Rundy',stats.rounds],['target','Trafność',hitPercent+'%']
    ].map(([symbol,label,value])=>`<div><dt>${icon(symbol)}${label}</dt><dd>${safe(value ?? 0)}</dd></div>`).join('')}</dl>
        <div class="account-actions">${btn('edit-source',source?'Zmień profil stats.fm':'Importuj ze stats.fm')}${btn('signout','Wyloguj się')}</div>`;
}
function accountPanel(){
    return `<button id="open-account" data-open-dialog="profile-modal" aria-haspopup="dialog" class="home-card account-panel">${accountIdentity()}${icon('chevron-right')}</button>
        <dialog id="profile-modal" class="game-dialog" aria-labelledby="profile-title">${dialogHead('profile-title','Twoje konto')}<div class="dialog-body">${accountBody()}</div></dialog>`;
}
function updateAccountPanel(){
    const trigger=view.querySelector('#open-account'),body=view.querySelector('#profile-modal .dialog-body');
    if(!trigger || !body)return;
    const focused=body.contains(document.activeElement)?document.activeElement.id:null;
    trigger.innerHTML=accountIdentity()+icon('chevron-right');
    body.innerHTML=accountBody();
    if(focused)(document.getElementById(focused) || body.closest('dialog').querySelector('[data-dismiss-dialog]')).focus({preventScroll:true});
}
view.addEventListener('error',e=>{if(e.target.matches?.('.account-photo img'))e.target.remove();},true);
async function refreshAccount(){
    if(!account)return;
    const token=account.token,version=++profileRequest;
    try{
        const profile=await accountRequest('/api/account','GET',token);
        if(version!==profileRequest || account?.token!==token)return;
        storeAccount(profile,token);
        updateAccountPanel();
    }catch(error){
        if(version!==profileRequest)return;
        if(error.status===401){clearIdentity();render();}
        message(error.message);
    }
}
let settingsDialog;
let nickname = storedIdentity?.nickname ?? sessionStorage.getItem('tp.nick') ?? (account ? localStorage.getItem('nick') : '') ?? '', joinCode = '', importing = null;
let socket, connecting, pending, countdownEnd = 0, stateKey = '', audioKey = '', roundKey = '';
let answer = '', owners = new Set(), reconnectTimer, submitting = false;
const playback = new RoundAudio();
const podiumHost = document.createElement('div');
podiumHost.id = 'compose-podium';
podiumHost.inert = true;
window.tunePrintPodiumHost = podiumHost;
let podiumLoading = false;
let currentPodium = [];
new ResizeObserver(()=>{
    if (!window.tunePrintPodium) return;
    if (podiumHost.isConnected) window.dispatchEvent(new Event('resize'));
    else window.tunePrintPodium([], new Int32Array(), false);
}).observe(podiumHost);

function mountSharedPodium(parent, ranking) {
    parent.append(podiumHost);
    currentPodium = ranking.filter(p=>p.place<=3);
    function update(){
        window.tunePrintPodium?.(currentPodium.map(p=>p.name), Int32Array.from(currentPodium,p=>p.points), Int32Array.from(currentPodium,p=>p.place),
            !matchMedia('(prefers-reduced-motion: reduce)').matches);
    }
    if (!podiumLoading) {
        podiumLoading = true;
        window.addEventListener('tuneprint-podium-ready', update, {once:true});
        const script = document.createElement('script');
        script.src = './compose/tuneprint-podium.js?v=__WEB_VERSION__';
        document.head.append(script);
    }
    update();
}
const audio = playback.media;
let visualFrame = 0, deadlineTimer, metadataTimer;
const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
reducedMotion.addEventListener('change', () => {
    cancelAnimationFrame(visualFrame);
    paintWave();
});
function paintWave(){
    if (reducedMotion.matches || room?.phase !== 'ROUND' || audio.paused) return;
    playback.draw();
    visualFrame=requestAnimationFrame(paintWave);
}
audio.addEventListener('playing',()=>{cancelAnimationFrame(visualFrame);paintWave();});
function unlockAudio(){
    playback.enable().catch(()=>{if(canPlay())unmute.hidden=false;});
}
view.addEventListener('click',unlockAudio,{capture:true});
function message(text='') {
    const target = settingsDialog?.open ? settingsDialog.querySelector('.settings-message') : notice;
    target.textContent=text;
    target.hidden=!text;
    if (settingsDialog?.open && text) syncSettings();
}
const leaveDialog=document.getElementById('leave-dialog');
function askToLeave(){
    if(!membership || leaveDialog.open)return;
    leaveDialog.returnValue='stay';
    leaveDialog.showModal();
}
leaveDialog.addEventListener('close',async()=>{
    if(leaveDialog.returnValue==='leave' && membership){
        try{await request({type:'leave'},'left');}catch(error){message(error.message);}
    } else if(room && document.activeElement===document.body)view.querySelector('#leave')?.focus();
});
function roomHistory(){
    if(history.state?.screen==='room')return;
    if(history.state?.screen==='directory')history.replaceState({screen:'room'},'');
    else history.pushState({screen:'room'},'');
}
function openDirectory(){
    if(history.state?.screen!=='directory')history.pushState({screen:'directory'},'');
    if(rooms===null){rooms=[];render();}
    return request({type:'list'},'rooms');
}
window.addEventListener('popstate',()=>{
    if(membership){
        roomHistory();
        if(settingsDialog?.open)settingsDialog.close();
        else askToLeave();
    }else if(history.state?.screen==='directory'){
        openDirectory().catch(error=>message(error.message));
    }else{rooms=null;render();}
});
function forgetRoom() {
    if(leaveDialog.open)leaveDialog.close('stay');
    if(history.state?.screen==='room')history.back();
    sessionStorage.removeItem('guess');
    sessionStorage.removeItem('room'); membership=null; room=null; rooms=null; stateKey=''; roundKey='';
    stopAudio(); render(); void refreshAccount();
}
function connect() {
    if (socket?.readyState===WebSocket.OPEN) return Promise.resolve(socket);
    if (connecting) return connecting;
    const ws=new WebSocket((location.protocol==='https:'?'wss://':'ws://')+location.host+'/game');
    socket=ws;
    connecting=new Promise((resolve,reject)=>{
        ws.onopen=()=>{connecting=null;resolve(ws)};
        ws.onerror=()=>reject(Error('Nie udało się połączyć z serwerem gry.'));
    });
    ws.onmessage=e=>{
        const ev=JSON.parse(e.data);
        if(ev.type==='error'){
            if(pending) pending.fail(Error(ev.message));
            else message(ev.message);
            return;
        }
        if(ev.type==='catalogProgress' && importing){Object.assign(importing,ev.progress);render();}
        if(ev.type==='state'){
            if(ev.token){
                membership={token:ev.token,code:ev.state.code,id:ev.playerId};
                sessionStorage.setItem('room',JSON.stringify(membership));
            }
            roomHistory();
            applyRoom(ev.state);
        }
        if(ev.type==='left') forgetRoom();
        if(ev.type==='rooms' && history.state?.screen==='directory'){
            rooms=ev.rooms || [];render();
        }
        if(pending?.type===ev.type) pending.ok(ev);
    };
    ws.onclose=()=>{
        if(socket!==ws)return;
        socket=null;connecting=null;pending?.fail(Error('Połączenie zostało przerwane.'));
        if(membership){stopAudio();message('Wznawianie połączenia…');clearTimeout(reconnectTimer);reconnectTimer=setTimeout(resume,1200);}
    };
    return connecting;
}
async function request(command,type) {
    const ws=await connect();
    if(pending) throw Error('Poczekaj na odpowiedź serwera.');
    return new Promise((resolve,reject)=>{
        const timer=setTimeout(()=>{ws.close();finish(reject,Error('Upłynął czas oczekiwania na serwer.'));},180000);
        function finish(callback,value){clearTimeout(timer);pending=null;callback(value);}
        pending={type,ok:v=>finish(resolve,v),fail:e=>finish(reject,e)};
        try{ws.send(JSON.stringify(command));}catch(e){pending.fail(e);}
    });
}
function send(command) {
    if(socket?.readyState===WebSocket.OPEN)socket.send(JSON.stringify(command));
    else message('Oczekiwanie na połączenie z pokojem.');
}
async function resume(){
    if(!membership)return;
    try{
        const saved=read('guess',null);
        const key=roundKey || (saved?.room===membership.code && saved.player===membership.id ? saved.key : null);
        await request({type:'resume',token:membership.token,code:membership.code},'state');
        if(key && room?.audioKey===key && room.phase==='ROUND' && !room.answeredIds.includes(membership.id)) guess('draft');
        message();
    }
    catch(e){if(/sesja wygasła|znaleziono pokoju/i.test(e.message))forgetRoom();message(e.message);}
}
function canPlay(){
    return audioKey && room?.phase==='ROUND' && performance.now()<countdownEnd;
}
function stopAudio(){
    clearTimeout(deadlineTimer);
    clearTimeout(metadataTimer);
    cancelAnimationFrame(visualFrame);
    audioKey='';
    audio.onloadedmetadata=null;
    audio.onerror=null;
    audio.onstalled=null;
    audio.pause();
    audio.removeAttribute('src');
    audio.load();
    unmute.hidden=true;
}
function awaitMetadata(){
    clearTimeout(metadataTimer);
    metadataTimer=setTimeout(()=>{if(canPlay() && audio.readyState<1)unmute.hidden=false;},3000);
}
function syncPlay(){
    if(!canPlay())return;
    const key=audioKey;
    unlockAudio();
    if(audio.error || audio.readyState<1){
        unmute.hidden=false;
        return;
    }
    const elapsed=Math.max(0,room.roundDurationMs/1000-(countdownEnd-performance.now())/1000);
    try {
        audio.currentTime=Number.isFinite(audio.duration) && audio.duration>0 ? elapsed%audio.duration : elapsed;
        audio.play().then(()=>{
            if(key===audioKey && canPlay())unmute.hidden=!playback.context || playback.context.state==='running';
        }).catch(()=>{if(key===audioKey && canPlay())unmute.hidden=false;});
    } catch { unmute.hidden=false; }
}
unmute.onclick=()=>{
    if(!canPlay())return;
    unlockAudio();
    if(audio.error || audio.readyState<3){audio.load();awaitMetadata();}
    else syncPlay();
};
function applyRoom(next){
    next.period ??= 'MEDIUM';
    const previous=room;room=next;
    countdownEnd=performance.now()+next.remainingMs;
    if(next.phase==='COUNTDOWN' || next.phase==='ROUND'){
        if(audioKey!==next.audioKey){
            stopAudio();
            let url;
            try { url=new URL(next.previewUrl); } catch { /* No playable preview. */ }
            if(url?.protocol==='https:' && /(^|\.)(itunes\.apple\.com|mzstatic\.com)$/.test(url.hostname)){
                audioKey=next.audioKey;audio.src=url.href;audio.preload='auto';audio.loop=false;
                audio.onloadedmetadata=()=>{clearTimeout(metadataTimer);audio.loop=audio.duration>0 && audio.duration<next.roundDurationMs/1000;syncPlay();};
                audio.onerror=()=>{if(canPlay())unmute.hidden=false;};
                audio.onstalled=()=>{if(canPlay() && audio.readyState<3)unmute.hidden=false;};
                audio.load();
            }
        }
        clearTimeout(deadlineTimer);
        if(next.phase==='ROUND'){
            if(next.remainingMs<=0)stopAudio();
            else {
                deadlineTimer=setTimeout(stopAudio, Math.max(0,countdownEnd-performance.now()));
                if(audio.error && canPlay())unmute.hidden=false;
                else if(audio.readyState<1 && previous?.phase!=='ROUND')awaitMetadata();
            }
        }
        if(next.phase==='ROUND' && (previous?.phase!=='ROUND'||previous.audioKey!==next.audioKey) && audio.readyState>=1) syncPlay();
    }else if(audioKey)stopAudio();
    const sameRound = previous?.phase==='ROUND' && next.phase==='ROUND' && roundKey===next.audioKey;
    if(roundKey!==next.audioKey && next.audioKey){
        const draft=read('guess',null);
        const restore=draft?.room===next.code && draft.key===next.audioKey && draft.player===membership?.id;
        owners=new Set(restore?draft.owners:[]); answer=restore?draft.text:''; roundKey=next.audioKey;
    }
    const signature=JSON.stringify({...next,remainingMs:0});
    if(signature!==stateKey){
        const focused = sameRound && document.activeElement?.id==='answer' ? document.activeElement : null;
        const caret = focused && [focused.selectionStart,focused.selectionEnd];
        const ownerFocus=sameRound && document.activeElement?.matches('.owner-tile input')?document.activeElement.value:null;
        const stayingInLobby=previous?.phase==='LOBBY' && next.phase==='LOBBY';
        const controlFocus=previous?.phase===next.phase && (next.phase!=='ROUND' || sameRound) && view.contains(document.activeElement) ? document.activeElement.id : '';
        const rosterScroll=stayingInLobby ? view.querySelector('.lobby-roster .grid')?.scrollTop : 0;
        stateKey=signature;
        render();
        if(rosterScroll)view.querySelector('.lobby-roster .grid').scrollTop=rosterScroll;
        if(controlFocus)document.getElementById(controlFocus)?.focus({preventScroll:true});
        const field=document.getElementById('answer');
        if(ownerFocus) Array.from(view.querySelectorAll('.owner-tile input:enabled')).find(el=>el.value===ownerFocus)?.focus({preventScroll:true});
        if(caret && field && !field.disabled){
            field.focus({preventScroll:true});
            field.setSelectionRange(...caret);
        }
    }
    tick();
}
function tick(){
    const el=document.querySelector('.clock');
    const ms=Math.max(0,countdownEnd-performance.now());
    const submit = document.querySelector('#guess button');
    if(submit){
        submit.disabled=!canSubmitAnswer();
        const locked=!canEditAnswer();
        for(const input of view.querySelectorAll('.owner-tile input'))if(input.disabled!==locked)input.disabled=locked;
    }
    if(el)el.textContent=Math.ceil(ms/1000)+(room?.phase==='COUNTDOWN'?'':' s');
    if(document.getElementById('round-time')){document.getElementById('round-time').value=ms;document.getElementById('points').textContent=Math.round(room.basePoints+room.speedBonus*ms/room.roundDurationMs)+' pkt';}
}
setInterval(tick,200);
function radioGroup(field,label,values,current){
    return `<fieldset><legend>${label}</legend>${Object.entries(values).map(([v,l])=>
        `<label class="settings-option"><input type="radio" name="${field}" data-setting="${field}" value="${safe(v)}" ${v===current?'checked':''}>
            <span class="option-name">${safe(l)}</span><span class="choice-indicator" aria-hidden="true">${icon('check')}</span></label>`).join('')}</fieldset>`;
}
function stepper(field, label){
    return `<div class="stepper"><span>${label}</span><div>
        <button type="button" data-step="${field}" data-direction="down" aria-label="Zmniejsz: ${label}">${icon('minus')}</button>
        <output aria-label="${label}" data-value="${field}"></output>
        <button type="button" data-step="${field}" data-direction="up" aria-label="Zwiększ: ${label}">${icon('plus')}</button>
    </div></div>`;
}

function syncSettings(){
    if (!settingsDialog?.open) return;
    if (room?.phase!=='LOBBY' || membership?.id!==room.hostId) {settingsDialog.close();return;}
    for(const el of settingsDialog.querySelectorAll('[data-setting]')){
        const field=el.dataset.setting;
        el.checked=el.type==='checkbox' ? room.mode==='OWNERS' && room[field] : el.value===room[field];
    }
    const hint=settingsDialog.querySelector('.owner-hint');
    hint.querySelector('input').disabled=room.mode!=='OWNERS';
    for(const el of settingsDialog.querySelectorAll('[data-step]')){
        const field=el.dataset.step, up=el.dataset.direction==='up';
        const min=field==='capacity'?Math.max(3,room.players.length):1;
        const max=field==='capacity'?8:room.maxRounds;
        el.value=room[field]+(up?1:-1);
        el.disabled=up?room[field]>=max:room[field]<=min;
    }
    for(const out of settingsDialog.querySelectorAll('[data-value]'))out.value=room[out.dataset.value];
}

function openSettings(){
    if (settingsDialog?.open || room?.phase!=='LOBBY' || membership?.id!==room.hostId) return;
    const dialog=document.createElement('dialog');
    settingsDialog=dialog;
    dialog.id='lobby-settings';
    dialog.className='game-dialog';
    dialog.setAttribute('aria-labelledby','settings-title');
    dialog.innerHTML=`${dialogHead('settings-title','Ustawienia gry')}
        <div class="dialog-body"><div class="settings-groups">
            ${radioGroup('period','Okres słuchania',{...periods,LONG:'All-time'},room.period)}
            ${radioGroup('mode','Tryb gry',modes,room.mode)}</div>
            ${stepper('roundCount','Rundy')}${stepper('capacity','Limit graczy')}
            <label class="owner-hint"><span>Pokaż liczbę playlist<small>W trybie „Czyj to utwór?”</small></span>
                <input type="checkbox" role="switch" data-setting="showOwnerCount">
                <span class="settings-switch" aria-hidden="true"></span></label>
            <p class="settings-message" role="status" hidden></p>
        </div><footer class="settings-footer"><button type="button" class="primary" data-dismiss-dialog>Gotowe</button></footer>`;
    dialog.onchange=e=>{
        const el=e.target;
        if(el.dataset.setting){
            message();
            send({type:'configure',[el.dataset.setting]:el.type==='checkbox'?el.checked:el.value});
        }
    };
    dialog.onclick=e=>{
        const step=e.target.closest('[data-step]');
        if(step){
            message();
            send({type:'configure',[step.dataset.step]:Number(step.value)});
        }
    };
    dialog.onclose=()=>{
        dialog.remove();
        if(settingsDialog===dialog)settingsDialog=null;
        view.querySelector('#settings')?.focus({preventScroll:true});
    };
    document.body.append(dialog);
    dialog.showModal();
    syncSettings();
}
const graphemes = new Intl.Segmenter(undefined, {granularity:'grapheme'});
function avatar(name){return `<span class="avatar" aria-hidden="true">${safe(graphemes.segment(name.trim()).containing(0)?.segment.toUpperCase())}</span>`;}
function brandPanel(home = false) {
    return `<div class="brand-art ${home ? 'home-brand' : 'gate-brand'}"><div class="soundprint" aria-hidden="true"></div>
        <div class="brand-copy"><h1 class="wordmark">TunePrint</h1>${home ? '<p>Gra ze znajomymi</p>' : ''}</div></div>`;
}
function render(){
    syncSettings();
    document.body.classList.toggle('playing',!!room);
    document.body.dataset.screen=room?.phase || (importing || editingSource || !account?.token || !tracks.length ? 'AUTH' : 'HOME');
    if(room){renderRoom();return;}
    if(importing || !account?.token || !tracks.length || editingSource){
        let content;
        if(importing){
            const {period,before=0,total,checked=0,found=0}=importing;
            content=`<h2>Import utworów</h2><p>${safe(periods[period] || 'Rankingi stats.fm')}</p>
                <progress aria-label="Postęp sprawdzania fragmentów" ${total?`max="${total}" value="${checked}"`:''}></progress>
                <p>${total?`Apple Music · sprawdzono ${checked} z ${total}`:'Pobieranie rankingu stats.fm…'}<br>
                    Fragmenty z tego okresu: ${Math.min(50,before+found)}/50</p>`;
        }else if(!account?.token){
            content=`<h2>${register?'Załóż konto TunePrint':'Zaloguj się do TunePrint'}</h2>
                <form id="account-form" class="auth-form">
                    <label>Nazwa użytkownika<input name="name" autocomplete="username" autocapitalize="none" minlength="3" maxlength="32" required></label>
                    <label>Hasło<input name="password" type="password" autocomplete="${register?'new-password':'current-password'}" minlength="8" maxlength="128" required></label>
                    <button class="primary" type="submit">${register?'Utwórz konto':'Zaloguj się'}</button>
                </form>${btn('auth-mode',register?'Mam już konto':'Załóż konto')}`;
        }else{
            content=`<h2>Twoje utwory ze stats.fm</h2><form id="source-form" class="auth-form">
                <label>Publiczny profil stats.fm<input name="source" autocapitalize="none" autocomplete="off" spellcheck="false"
                    placeholder="@nazwa lub link do profilu" value="${safe(retryCheckpoint?.user || source)}" required></label>
                <button class="primary" type="submit">Wczytaj utwory</button></form>
                ${tracks.length?btn('cancel-source','Wróć'):btn('signout','Wyloguj się')}`;
        }
        view.innerHTML=`<div class="gate">${brandPanel()}<section class="gate-content">${content}</section></div>`;
        return;
    }
    if(rooms!==null){
        view.innerHTML=`<h1 class="join-title">Dołącz do pokoju</h1>
            <div class="room-directory"><div class="directory-top"><h2>Otwarte pokoje</h2>${btn('list','Odśwież listę')}</div>
                ${rooms.length?rooms.map(r=>`<button class="room-card" ${canEnter()?'':'disabled'} data-join="${safe(r.code)}"><strong>${safe(r.hostName)}</strong><span>${safe(r.code)} · Rundy: ${r.roundCount}</span></button>`).join(''):'<p>Brak otwartych pokoi.</p>'}
            </div>
            <div class="join-entry"><label><span>Kod pokoju</span><input id="code" inputmode="numeric" maxlength="6" value="${safe(joinCode)}"></label>
                <div class="actions">${btn('join','Dołącz',true,!canEnter() || !/^\d{6}$/.test(joinCode.trim()))}${btn('back','Wróć')}</div></div>`;
        return;
    }
    view.innerHTML=`${brandPanel(true)}
        <label class="home-nick"><span>Twój nick</span><input id="nick" maxlength="20" autocomplete="nickname" value="${safe(nickname)}"></label>
        <button class="home-card home-library" id="open-library" data-open-dialog="library-modal" aria-haspopup="dialog">
            <span class="library-card-heading">${icon('music')} Twoje utwory do gry ${icon('chevron-right')}</span>
            <strong class="library-total" data-count aria-live="polite"></strong>
            <span class="library-sample">${tracks.slice(0,3).map(t=>safe(t.title)).join(' · ')}</span></button>
        <dialog id="library-modal" class="game-dialog" aria-labelledby="library-title">${dialogHead('library-title','Twoje utwory do gry')}
        <div class="catalog"><div class="catalog-caption"><span>${source?safe('stats.fm · '+source):'Biblioteka'}</span><span>Wybrane <strong data-count></strong></span></div>
        <div class="period-filters" role="group" aria-label="Pokaż utwory z okresu">${Object.entries(filterNames).map(([p,label])=>`<button type="button" data-period="${p}" aria-pressed="${libraryPeriod===p}">${label}</button>`).join('')}</div>
        <div class="catalog-list"><p id="filter-empty" hidden>Brak utworów w tym okresie.</p>
        ${tracks.map(t=>`<div class="selection-tile track" data-periods="${safe(t.periods.join(' '))}"><label class="tile-toggle">
            <input type="checkbox" data-track="${safe(t.recordingKey || t.id)}" ${excludedTracks.has(t.recordingKey || t.id)?'':'checked'}>
            <span class="track-meta"><strong>${safe(t.title)}</strong><span>${safe(t.artists.join(', '))}</span><small>${t.periods.map(p=>safe(filterNames[p])).join(' · ')}</small></span>
            ${tileCheck}</label>${/^[A-Za-z0-9]{22}$/.test(t.id)?`<a class="spotify-link" aria-label="Otwórz w Spotify: ${safe(t.title)} — ${safe(t.artists.join(', '))}" target="_blank" rel="noopener noreferrer" href="https://open.spotify.com/track/${t.id}">Otwórz w Spotify ${icon('external-link')}</a>`:''}</div>`).join('')}</div></div></dialog>
        <div class="actions home-actions">${btn('create','Utwórz pokój',true,!canEnter())}${btn('list','Dołącz do pokoju',false,!canEnter())}</div>
        ${retryCheckpoint?btn('retry-import','Ponów import'):''}${accountPanel()}`;
    refreshLibrary();
}
function renderRoom(){
    const me=membership?.id, host=me===room.hostId;
    const name=id=>room.players.find(p=>p.id===id)?.name || 'Gracz';
    const ranking=room.ranking.map(r=>({...r,name:name(r.playerId)}));
    const list=rows=>rows.map(r=>{
        const place=r.place;
        return `<div class="row"><strong>${place}. ${safe(r.name)}</strong><span>${r.points} pkt</span></div>`;
    }).join('');
    const leave=btn('leave','Opuść pokój');
    if(room.phase==='LOBBY'){
        view.innerHTML=`<h1 class="lobby-title">Lobby</h1>
        <div class="lobby-info"><div class="code-card"><small>Kod pokoju</small><strong id="room-code" aria-label="Kod pokoju">${safe(room.code)}</strong><button class="text-btn" id="copy">${icon(navigator.share?'share':'copy')} ${navigator.share?'Udostępnij kod':'Kopiuj kod'}</button></div>
            <dl class="room-rules"><div><dt>Tryb gry</dt><dd>${safe(modes[room.mode])}</dd></div>
                <div><dt>Okres słuchania</dt><dd>${safe(periods[room.period || 'MEDIUM'])}</dd></div>
                <div><dt>Rundy</dt><dd>${room.roundCount} × ${room.roundDurationMs/1000} s</dd></div>
                <div><dt>Liczba playlist</dt><dd>${room.mode==='OWNERS' && room.showOwnerCount?'Widoczna':'Ukryta'}</dd></div></dl>
            ${host?`<button id="settings" aria-haspopup="dialog">${icon('settings')} Ustawienia gry</button>`:''}
        </div>
        <div class="lobby-roster"><p class="center roster-count">Gracze ${room.players.length}/${room.capacity}</p><div class="grid">${Array.from({length:room.capacity},(_,i)=>{
            const p=room.players[i];return `<div class="slot ${p?'':'waiting'}">${p?avatar(p.name):'<span class="avatar">'+icon('dots')+'</span>'}<strong>${safe(p?.name || 'Czekamy')}</strong></div>`;
        }).join('')}</div>
        <div class="actions">${btn('start',host?(room.canStart?'Rozpocznij grę':room.startBlocker):'Czekamy na gospodarza',true,!host||!room.canStart)}${leave}</div></div>`;return;
    }
    const roundLabel = `Runda ${room.roundNumber} z ${room.roundCount}`;
    if(room.phase==='COUNTDOWN'){
        view.innerHTML = `<div class="match-countdown"><p class="center">${roundLabel}</p><strong class="clock"></strong>${leave}</div>`;
        return;
    }
    if(room.phase==='ROUND'){
        const locked=room.answeredIds.includes(me);
        const choices = room.mode==='OWNERS'
            ? `<div class="owner-choices" role="group" aria-label="Wybierz właścicieli utworu">${room.players.map(p=>`<label class="selection-tile owner-tile tile-toggle"><input type="checkbox" value="${safe(p.id)}" ${owners.has(p.id)?'checked':''} ${locked?'disabled':''}>${avatar(p.name)}<strong>${safe(p.name)}</strong>${tileCheck}</label>`).join('')}</div>`
            : `<label><span>Twoja odpowiedź</span><input id="answer" maxlength="200" value="${safe(answer)}" autocomplete="off" ${locked?'disabled':''}></label>`;
        view.innerHTML = `<section class="match-listening">
            <p class="center match-round-label">${roundLabel}</p><h1>${safe(modes[room.mode])}</h1>
            <div class="round-time"><span id="points"></span><strong class="clock"></strong></div>
            <progress id="round-time" aria-label="Pozostały czas rundy" max="${room.roundDurationMs}"></progress>
            <div class="audio-preview"><div class="wave" aria-hidden="true"><canvas></canvas></div></div>
            <label class="round-volume" for="volume"><span>Głośność <output id="volume-value">${playback.volume}%</output></span>
                <input id="volume" type="range" min="0" max="100" step="1" value="${playback.volume}"></label>
        </section><section class="match-answer">
            ${room.ownerCountHint!=null?`<p>Liczba właścicieli: ${room.ownerCountHint}</p>`:''}
            <form id="guess">${choices}<button id="submit-answer" class="primary" ${canSubmitAnswer()?'':'disabled'}>${locked?'Zatwierdzono':'Zatwierdź'}</button></form>
            <div class="match-responses">
                <p>Odpowiedzi graczy <strong>${room.answeredIds.length}/${room.players.length}</strong></p>
                <div>${room.players.map(p=>`<span class="response-player ${room.answeredIds.includes(p.id)?'answered':''}">${safe(p.name)}<span class="response-symbol" role="img" aria-label="${room.answeredIds.includes(p.id)?'Odpowiedziano':'Oczekiwanie na odpowiedź'}">${icon(room.answeredIds.includes(p.id)?'check':'dots')}</span></span>`).join('')}</div>
            </div>
            ${leave}
        </section>`;
        const wave = view.querySelector('.wave');
        wave.after(unmute);
        return;
    }
    const r=room.result, final=room.phase==='FINISHED';
    const podium=[2,1,3].map(place=>{
        const winners=ranking.filter(p=>p.place===place);
        return winners.length ? `<div class="place p${place}" style="--delay:${(3-place)*.55}s"><strong>${winners.map(p=>safe(p.name)).join('<br>')}<br>${winners[0].points} pkt</strong><b>${place}</b></div>` : '';
    }).join('');
    const songCard=r?`<section class="track-card">${final?'<p>Ostatni utwór</p>':''}<h2>${safe(r.title)}</h2><p>${safe(r.artist)}</p><p>Na liście: ${r.ownerIds.map(id=>safe(name(id))).join(', ')}</p></section>`:'';
    const actions = `<div class="actions">${final?(host?btn('replay','Zagraj ponownie',true):''):btn('ready',room.readyIds.includes(me)?'Gotowy':'Dalej',true,room.readyIds.includes(me))}${leave}</div>`;
    if(final){
        view.innerHTML = `<section class="match-podium"><h1>Podium</h1><div class="podium">${podium}</div></section>
            <section class="match-summary">${list(ranking.filter(p=>p.place>3))}${songCard}${actions}</section>`;
        mountSharedPodium(view.querySelector('.podium'), ranking);
    }else{
        view.innerHTML = `<section class="match-result"><p class="center match-round-label">${roundLabel}</p><h1>Wyniki rundy</h1>${songCard}</section>
            <section class="match-summary"><div class="match-scores">${resultRows(room, ranking, name)}</div>
            <p class="center">Gotowi ${room.readyIds.length}/${room.players.length} · <span class="clock"></span></p>${actions}</section>`;
    }
}
function resultRows(state,ranking,name){
    const result=state.result;
    if(!result)return '';
    const byPlayer=new Map((result.answers||[]).map(a=>[a.playerId,a]));
    const owners=new Set(result.ownerIds);
    return ranking.map(player=>{
        const a=byPlayer.get(player.playerId);
        const answered=a?.elapsedMs!=null;
        const award=a?.points ?? 0;
        let summary='Brak odpowiedzi', selection='';
        if(answered && state.mode==='OWNERS'){
            const ids=a.ownerIds || [], hits=ids.filter(id=>owners.has(id)).length;
            const misses=ids.length-hits;
            summary=hits+'/'+owners.size+' trafień';
            if(misses)summary+=' · '+misses+' '+(misses===1?'błąd':misses<=4?'błędy':'błędów');
            selection=ids.map(name).join(', ');
        }else if(answered){
            summary=a.correct?'Poprawna odpowiedź':'Błędna odpowiedź';
            selection=a.text || '';
        }
        const place=player.place;
        const outcome=!answered?'skipped':a.correct?'correct':a.accuracy>0?'partial':'wrong';
        return `<article class="score-entry">
            <small>${place}.</small><div><strong>${safe(player.name)}</strong><p class="grade-${outcome}">${safe(summary)}</p>
            ${selection?`<p>${safe(selection)}</p>`:''}<small class="grade-partial score-readiness" aria-hidden="${!state.readyIds.includes(player.playerId)}">Gotowy</small></div>
            <div class="score-total"><strong>${icon('trophy')} ${player.points} pkt</strong><small class="${award?'grade-correct':''}">+${award}</small></div>
        </article>`;
    }).join('');
}
function canEditAnswer(){
    return room?.phase==='ROUND' && !room.answeredIds.includes(membership?.id) && performance.now()<countdownEnd &&
        socket?.readyState===WebSocket.OPEN;
}
function canSubmitAnswer(){
    return canEditAnswer() && (room.mode==='OWNERS'?owners.size>0:answer.trim().length>0);
}
function guess(type){
    if(type==='answer' && !canSubmitAnswer())return;
    sessionStorage.setItem('guess',JSON.stringify({room:room.code,key:roundKey,player:membership.id,text:answer,owners:[...owners]}));
    const submit=document.querySelector('#guess button');
    if(submit)submit.disabled=!canSubmitAnswer();
    const data={type,roundNumber:room.roundNumber};
    if(room.mode==='OWNERS')data.ownerIds=[...owners];
    else data[room.mode==='TITLE'?'title':'artist']=answer;
    send(data);
}
view.oninput=e=>{
    if(e.target.id==='volume'){
        playback.setVolume(Number(e.target.value));
        document.getElementById('volume-value').textContent=playback.volume+'%';
        return;
    }
    if(e.target.id==='nick'){nickname=e.target.value;saveIdentity();for(const b of view.querySelectorAll('.home-actions button'))b.disabled=!canEnter();}
    if(e.target.id==='code'){joinCode=e.target.value;view.querySelector('#join').disabled=!canEnter() || !/^\d{6}$/.test(joinCode.trim());}
    if(e.target.id==='answer'){answer=e.target.value;guess('draft');}
};
view.onchange=e=>{
    const el=e.target;
    if(el.dataset.track){
        if(el.checked) excludedTracks.delete(el.dataset.track); else excludedTracks.add(el.dataset.track);
        saveIdentity();
        refreshLibrary();
        return;
    }
    if(el.closest('#guess') && el.type==='checkbox'){if(el.checked)owners.add(el.value);else owners.delete(el.value);guess('draft');}
};
view.onsubmit=async e=>{
    e.preventDefault();
    const form=e.target;
    if(form.id==='guess'){guess('answer');return;}
    if(submitting)return;
    const data=new FormData(form);
    const submit=form.querySelector('[type=submit]');
    try{
        submitting=true;submit.disabled=true;submit.setAttribute('aria-busy','true');message();
        if(form.id==='source-form'){await loadTracks(publicHandle(data.get('source')));return;}
        if(form.id!=='account-form')return;
        const name=data.get('name').trim().normalize('NFKC');
        if(!/^[\p{L}\p{N}._-]{3,32}$/u.test(name))throw Error('Nazwa musi mieć od 3 do 32 liter, cyfr lub znaków . _ -');
        if(!data.get('password').trim())throw Error('Hasło nie może składać się wyłącznie ze spacji.');
        const response=await fetch('/api/account/'+(register?'register':'signin'),{
            method:'POST',headers:{'Content-Type':'application/json'},cache:'no-store',signal:AbortSignal.timeout(20000),
            body:JSON.stringify({name,password:data.get('password')})
        });
        if(!response.ok)throw Error(({401:'Nieprawidłowa nazwa lub hasło.',409:'Ta nazwa jest już zajęta.',
            429:'Zbyt wiele prób. Spróbuj później.'})[response.status] || 'Nie udało się zalogować do konta TunePrint.');
        const profile=await response.json();
        if(!profile.token)throw Error('Nie otrzymano sesji TunePrint.');
        clearIdentity();register=false;nickname=profile.name.slice(0,20);storeAccount(profile,profile.token);render();
        view.querySelector('[name=source]')?.focus();
    }catch(error){message(error.message);}finally{
        submitting=false;
        if(submit?.isConnected){submit.disabled=false;submit.removeAttribute('aria-busy');}
    }
};
view.onclick=async e=>{
    const trigger=e.target.closest('[data-open-dialog]');
    if(trigger){
        const dialog=document.getElementById(trigger.dataset.openDialog);
        dialog.showModal();
        dialog.addEventListener('close',()=>{document.getElementById(trigger.id)?.focus({preventScroll:true});},{once:true});
        if(dialog.id==='profile-modal')void refreshAccount();
        return;
    }
    const el=e.target.closest('button');if(!el || submitting || el.closest('#guess') || el.form?.classList.contains('auth-form'))return;
    message();
    const waiting = ['create','join','list','retry-import','copy'].includes(el.id) || el.hasAttribute('data-join');
    if(waiting) { el.disabled=true; el.setAttribute('aria-busy','true'); }
    try{
        submitting=true;
        if(el.id==='auth-mode'){register=!register;render();view.querySelector('[name=name]').focus();return;}
        if(el.id==='signout'){clearIdentity();rooms=null;register=false;render();return;}
        if(el.id==='edit-source'){editingSource=true;render();view.querySelector('[name=source]').focus();return;}
        if(el.id==='cancel-source'){editingSource=false;render();return;}
        if(el.id==='retry-import'){await loadTracks(retryCheckpoint.user);return;}
        if(el.id==='back'){history.back();return;}
        if(el.dataset.period){libraryPeriod=libraryPeriod===el.dataset.period?'':el.dataset.period;refreshLibrary();return;}
        if(el.id==='list'){await openDirectory();return;}
        if(el.id==='create'||el.id==='join'||el.dataset.join){
            if(!account?.token)throw Error('Zaloguj się do TunePrint.');
            if(!nickname.trim())throw Error('Podaj nick.');
            const pool=selectedTracks();
            if(!pool.length)throw Error('Wybierz co najmniej jeden utwór do gry.');
            const create=el.id==='create', code=el.dataset.join || joinCode.trim();
            if(!create && !/^\d{6}$/.test(code))throw Error('Wpisz sześciocyfrowy kod pokoju.');
            await request({type:create?'create':'join',name:nickname.trim(),tracks:pool,accountToken:account.token,...(create?{}:{code})},'state');return;
        }
        if(el.id==='settings'){openSettings();return;}
        if(el.id==='copy'){
            if(navigator.share){
                try{await navigator.share({text:'Dołącz do mojego pokoju w TunePrint. Kod: '+room.code});}
                catch(error){if(error.name!=='AbortError')throw error;}
            }else{
                await navigator.clipboard.writeText(room.code);message('Skopiowano kod pokoju.');
            }
            return;
        }
        if(el.id==='leave'){askToLeave();return;}
        if(['ready','replay','start'].includes(el.id))send({type:el.id,roundNumber:room.roundNumber});
    }catch(error){message(error.message);}finally{
        submitting=false;
        if(waiting && el.isConnected){
            el.removeAttribute('aria-busy');
            el.disabled = ['create','list'].includes(el.id) && rooms===null ? !canEnter() :
                el.id==='join' ? !canEnter() || !/^\d{6}$/.test(joinCode.trim()) :
                el.hasAttribute('data-join') && !canEnter();
        }
    }
};
async function loadTracks(user){
    const token=account?.token;
    if(!token)throw Error('Zaloguj się do TunePrint.');
    const checkpoint=retryCheckpoint?.user===user ? retryCheckpoint : {user,pages:{},matches:{}};
    retryCheckpoint=checkpoint;saveIdentity();
    function progress(state){importing=state;render();}
    try{
        const result=await importRankings(checkpoint,token,
            batch=>request({type:'import',tracks:batch,accountToken:token,reportProgress:true},'catalog'),progress,saveIdentity);
        if(token!==account?.token)return;
        if(source!==user)excludedTracks.clear();
        tracks=result.tracks;source=user;retryCheckpoint=result.partial?checkpoint:null;editingSource=false;libraryPeriod='';
        saveIdentity();
        if(result.partial)message('Import częściowy. Ponów import, aby uzupełnić rankingi.');
    }catch(error){
        if(error.status===401){clearIdentity();}else if(token===account?.token){editingSource=true;}
        throw error;
    }finally{importing=null;render();}
}
render();
if(membership)resume();
else if(history.state?.screen==='directory' && account?.token && tracks.length)openDirectory().catch(error=>message(error.message));
else if(account?.token)void refreshAccount();
