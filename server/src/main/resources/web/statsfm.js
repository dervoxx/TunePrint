export const periods={LONG:'All-time',MEDIUM:'Ostatnie 6 miesięcy',SHORT:'Ostatni miesiąc'};

export function publicHandle(input){
    let value=input.trim();
    if (/^(?:https?:\/\/|(?:www\.)?stats\.fm\/)/i.test(value)) {
        const url=new URL(value.includes('://')?value:'https://'+value);
        const parts=url.pathname.split('/').filter(Boolean);
        if (url.protocol!=='https:' || !['stats.fm','www.stats.fm'].includes(url.hostname.toLowerCase()) || url.username || url.password || url.port ||
            !(parts.length===1 || parts.length===2 && ['user','users'].includes(parts[0]))) {
            throw Error('Podaj nazwę lub link do publicznego profilu stats.fm.');
        }
        value=decodeURIComponent(parts.at(-1));
    }
    value=value.replace(/^@/,'');
    if(!/^[A-Za-z0-9_.-]{1,100}$/.test(value) || value==='.' || value==='..')throw Error('Podaj nazwę lub link do publicznego profilu stats.fm.');
    return value;
}

async function tracksPage(user,period,offset,token){
    const query=new URLSearchParams({user,period,offset:String(offset)});
    const response=await fetch('/api/statsfm/tracks?'+query,{
        headers:{Authorization:'Bearer '+token},cache:'no-store',signal:AbortSignal.timeout(30000)
    });
    if(!response.ok){
        const messages={400:'Sprawdź nazwę profilu stats.fm.',401:'Sesja TunePrint wygasła. Zaloguj się ponownie.',
            403:'Ten profil stats.fm ma prywatne statystyki.',404:'Profil stats.fm nie istnieje lub ma prywatny ranking.',
            429:'stats.fm ograniczyło liczbę zapytań. Spróbuj później.'};
        const error=Error(messages[response.status] || 'Nie udało się pobrać rankingu stats.fm. Spróbuj ponownie.');
        error.status=response.status;throw error;
    }
    const page=await response.json();
    if(!Array.isArray(page.tracks) || (page.nextOffset!=null &&
        (!Number.isSafeInteger(page.nextOffset) || page.nextOffset<=offset)))throw Error('Niepoprawna strona rankingu stats.fm.');
    return page;
}

export async function importRankings(checkpoint,token,match,progress,persist){
    const catalog=new Map();
    let failure;
    for(const period of Object.keys(periods)){
        let offset=0;
        const seen=new Set(),matched=new Set();
        try{
            while(matched.size<50){
                progress({period,before:matched.size});
                const key=period+'/'+offset;
                const page=checkpoint.pages[key] ??= await tracksPage(checkpoint.user,period,offset,token);
                for(let start=0;start<page.tracks.length && matched.size<50;start+=50){
                    const batch=page.tracks.slice(start,start+50).filter(track=>{
                        if(!track.id || !track.title || !track.artists?.length || seen.has(track.id))return false;
                        seen.add(track.id);return true;
                    }).map(({id,title,artists})=>({id,title,artists,periods:[period]}));
                    let pending=batch.filter(track=>!Object.hasOwn(checkpoint.matches,track.id));
                    for(let attempt=1;pending.length && attempt<=3;attempt++){
                        progress({period,before:matched.size,checked:0,total:pending.length,found:0});
                        try{
                            const event=await match(pending);
                            const unavailable=new Set(event.unavailableIds || []);
                            for(const track of pending)if(!unavailable.has(track.id))
                                checkpoint.matches[track.id]=event.recordingKeys?.[track.id] || null;
                            pending=pending.filter(track=>unavailable.has(track.id));
                        }catch(error){if(attempt===3)failure=error;}
                        if(pending.length && attempt<3)await new Promise(done=>setTimeout(done,attempt*1000));
                    }
                    if(pending.length)failure ??= Error('Część fragmentów Apple Music jest chwilowo niedostępna.');
                    for(const track of batch){
                        const recording=checkpoint.matches[track.id];
                        if(!recording || matched.has(recording))continue;
                        matched.add(recording);
                        const existing=catalog.get(recording);
                        if(existing)existing.periods.push(period);
                        else catalog.set(recording,{...track,recordingKey:recording});
                        if(matched.size===50)break;
                    }
                    persist();
                }
                if(page.nextOffset==null)break;
                offset=page.nextOffset;
            }
        }catch(error){
            if(error.status===401)throw error;
            failure=error;
            if([400,403,404,429].includes(error.status))break;
        }
    }
    if(!catalog.size)throw failure || Error('W rankingach tego profilu nie znaleziono utworów z fragmentem w Apple Music.');
    return {tracks:[...catalog.values()],partial:!!failure};
}
