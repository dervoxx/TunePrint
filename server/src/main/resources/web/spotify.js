const clientId = document.querySelector('meta[name="spotify-client"]').content;
const redirect = location.origin + '/spotify/callback';
const encode = bytes => btoa(String.fromCharCode(...bytes)).replaceAll('+','-').replaceAll('/','_').replaceAll('=','');

export const periods = {LONG:'All-time (ranking Spotify)', MEDIUM:'Ostatnie 6 miesięcy', SHORT:'Ostatni miesiąc'};
export async function login(switchAccount=false) {
    if (!clientId) throw Error('Serwer nie ma skonfigurowanego Spotify Client ID.');
    const verifier = encode(crypto.getRandomValues(new Uint8Array(48)));
    const state = 'web-' + crypto.randomUUID();
    const challenge = encode(new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(verifier))));
    for (const key of Object.keys(localStorage).filter(key=>key.startsWith('tp.flow.web-'))) {
        if (JSON.parse(localStorage.getItem(key))?.expires <= Date.now()) localStorage.removeItem(key);
    }
    localStorage.setItem('tp.flow.'+state,JSON.stringify({state,verifier,expires:Date.now()+600000}));
    const args = new URLSearchParams({client_id:clientId,redirect_uri:redirect,response_type:'code',
        scope:'user-top-read',state,code_challenge:challenge,code_challenge_method:'S256'});
    if (switchAccount) args.set('show_dialog','true');
    location.assign('https://accounts.spotify.com/authorize?' + args);
}
async function spotifyJson(url, options) {
    const response = await fetch(url, {...options,signal:AbortSignal.timeout(25000)});
    if (response.status === 403) throw Error('Brak dostępu do Spotify. Sprawdź konto na liście testerów TunePrint.');
    if (response.status === 429) throw Error('Spotify ograniczyło liczbę zapytań. Spróbuj ponownie później.');
    if (!response.ok) throw Error('Spotify nie zwróciło danych (HTTP ' + response.status + ').');
    return response.json();
}
export async function importCallback(params, match, startAccount, pagesForAccount=()=>({})) {
    const key = 'tp.flow.'+params.get('state');
    const flow = JSON.parse(localStorage.getItem(key) || 'null');
    localStorage.removeItem(key);
    if (!flow || flow.expires < Date.now() || flow.state !== params.get('state')) throw Error('Logowanie nie zostało ukończone. Zaloguj się ponownie.');
    if(!params.get('code'))throw Error('Logowanie nie zostało ukończone. Zaloguj się ponownie.');
    const auth = await spotifyJson('https://accounts.spotify.com/api/token', {method:'POST',
        body:new URLSearchParams({grant_type:'authorization_code',client_id:clientId,redirect_uri:redirect,
            code_verifier:flow.verifier,code:params.get('code')})});
    const profile = await startAccount(auth.access_token);
    if (!profile?.token) throw Error("Brak sesji konta.");
    const pages=pagesForAccount();
    let failure;
    const collected = new Map();
    for (const [period,range] of Object.entries({LONG:'long_term', MEDIUM:'medium_term', SHORT:'short_term'})) {
        let offset = 0, found = 0;
        const seen = new Set();
        const matched = new Set();
        try {
            while (found < 50) {
                const pageKey=period+'/'+offset;
                const page = pages[pageKey] ?? await spotifyJson('https://api.spotify.com/v1/me/top/tracks?' +
                    new URLSearchParams({time_range:range,limit:50,offset}), {headers:{Authorization:'Bearer ' + auth.access_token}});
                pages[pageKey] ??= {items:page.items.map(({id,name,artists})=>({id,name,artists:artists?.map(({name})=>({name}))})),
                    total:page.total,next:!!page.next};
                const batch = [];
                for (const t of page.items) {
                    if (!t.id || !t.name || !t.artists?.length || seen.has(t.id)) continue;
                    seen.add(t.id);
                    batch.push({id:t.id,title:t.name,artists:t.artists.map(a=>a.name),periods:[period]});
                }
                if (batch.length) {
                    const {keys,incomplete} = await match(batch,period,found);
                    if(incomplete)failure=Error("Część nagrań jest chwilowo niedostępna.");
                    for (const track of batch) {
                        if(found>=50)break;
                        const key = keys[track.id];
                        if (!key || matched.has(key)) continue;
                        matched.add(key);
                        const old = collected.get(key);
                        if (old) old.periods.push(period); else collected.set(key,{...track,recordingKey:key});
                        found++;
                    }
                }
                offset += page.items.length;
                if (!page.next || !page.items.length || offset >= page.total) break;
            }
        } catch (error) { failure = error; }
    }
    if (!collected.size && failure) throw failure;
    if (!collected.size) throw Error('Żaden z utworów w rankingach nie ma dostępnego fragmentu.');
    return {profile,tracks:[...collected.values()],partial:!!failure};
}
