const el = id => document.getElementById(id);
const [state, retry] = location.hash.slice(1).split('!');
async function call(path) {
    const response = await fetch('/api/statsfm/connect/' + path, {
        method: 'POST', cache: 'no-store', headers: {Authorization: 'Bearer ' + state},
        signal: AbortSignal.timeout(15000)
    });
    if (!response.ok) throw Error({
        400: 'Sprawdź nazwę profilu stats.fm.',
        404: 'Nie znaleziono publicznego profilu stats.fm.',
        410: 'Logowanie wygasło. Rozpocznij ponownie w TunePrint.',
        429: 'Za dużo prób. Spróbuj ponownie za chwilę.'
    }[response.status] || 'Nie udało się połączyć. Spróbuj ponownie.');
    return response.json();
}
async function act(button, action) {
    const buttons = [...document.querySelectorAll('button')];
    buttons.forEach(b => b.disabled = true);
    el('message').textContent = 'Łączenie…';
    try { await action(); }
    catch (error) { el('message').textContent = error.message; button.focus(); }
    finally { buttons.forEach(b => b.disabled = false); }
}
for (const key of ['google','discord','spotify']) {
    el(key).onclick = () => act(el(key), async () => {
        location.assign((await call('authorize/' + key)).url);
    });
}
el('lookup').onsubmit = event => {
    event.preventDefault();
    act(el('import'), async () => {
        const {returnPath} = await call('source?user=' + encodeURIComponent(el('handle').value));
        el('lookup').hidden = true;
        el('message').textContent = 'Wybrano profil muzyczny.';
        el('done').href = returnPath;
        el('done').hidden = false;
        el('done').focus();
        if (returnPath.startsWith('/#')) location.replace(returnPath);
    });
};
try {
    const options = await call('options');
    el(options.signedIn ? 'lookup' : 'identity').hidden = false;
    for (const key of ['google','discord','spotify']) el(key).hidden = !options[key];
    if (retry) el('message').textContent = 'Nie ukończono połączenia. Spróbuj ponownie lub wybierz inną opcję.';
    else if (!options.signedIn && !options.google && !options.discord) el('message').textContent = 'Logowanie jest chwilowo niedostępne.';
} catch (error) { el('message').textContent = error.message; }
