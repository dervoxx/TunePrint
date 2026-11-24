# Import z profilu stats.fm

Gdy serwer udostępnia opcję **Połącz ze stats.fm**, otwórz ją i zatwierdź
połączenie u dostawcy. Po powrocie TunePrint rozpoznaje konto, wczytuje ranking
i dobiera fragmenty Apple Music. Do tego połączenia używa identyfikatora
otrzymanego od dostawcy. Konto połączone w ten sposób pobiera własny ranking.

### Konfiguracja połączenia przez operatora

Przycisk wymaga rejestracji TunePrint jako klienta OAuth przez dostawcę stats.fm.
Publiczne API rankingów nie dostarcza takiej rejestracji. Adres powrotu to
`https://tuneprint.mliczek.com/api/statsfm/connect/callback`. Na serwerze ustaw
`STATSFM_OAUTH_CLIENT_ID`, `STATSFM_OAUTH_AUTHORIZE_URL`, `STATSFM_OAUTH_TOKEN_URL`
i `STATSFM_OAUTH_USERINFO_URL` według danych dostawcy. Jeśli wymaga sekretu
lub zakresu, ustaw też `STATSFM_OAUTH_CLIENT_SECRET` lub `STATSFM_OAUTH_SCOPE`.
Nie wpisuj tu adresów do logowania Spotify używanych przez samą aplikację stats.fm.

Serwer używa Authorization Code z PKCE S256. Endpoint profilu ma zwrócić
niezmienny identyfikator właściciela tokenu jako `id` albo `item.id`.
Ten sam identyfikator musi wskazywać jego ranking pod `/users/{id}/top/tracks`.
Dane profilu muszą też potwierdzać aktywne powiązanie ze Spotify w polu
`spotifyAuth.platformUserId`. Brak potwierdzenia zatrzymuje logowanie.
Potwierdzenie tworzy osobne konto gry. Konta o podobnej nazwie pozostają osobne.

### Dostępność rankingu

Połącz Spotify w stats.fm i udostępnij swoje rankingi. Do importu potrzebny jest publicznie dostępny ranking. Możesz sprawdzić ustawienia na [stats.fm](https://stats.fm/).

Gra pobiera do 50 różnych utworów z dostępnym fragmentem Apple Music dla każdego okresu. Długi okres odpowiada historii dostępnej dla profilu w stats.fm. Nowy lub prywatny profil może nie udostępniać rankingu. [Okresy rankingu stats.fm](https://support-new.stats.fm/hc/en-us/articles/59061649002265-Top-tracks-artists-and-albums)
