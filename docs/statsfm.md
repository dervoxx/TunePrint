# Konto gracza i źródło muzyki

1. Zaloguj się przez Google lub Discord. Wyniki rozgrywek są przypisane do identyfikatora konta u wybranego dostawcy.
2. Wybierz **Połącz Spotify** lub wpisz nazwę albo link do publicznego profilu stats.fm. Link **Sprawdź nazwę swojego profilu** otwiera [ustawienia profilu](https://stats.fm/settings/profile).
3. TunePrint wczyta rankingi z trzech okresów i dobierze do 50 różnych nagrań z fragmentami Apple Music na każdy okres.

## Konfiguracja serwera

W konsoli każdego dostawcy zarejestruj aplikację WWW i jej dokładny adres powrotu. Ustaw zmienne w środowisku procesu serwera.

| Dostawca | Zmienne | Adres powrotu |
|---|---|---|
| Google | GOOGLE_CLIENT_ID, GOOGLE_CLIENT_SECRET | https://tuneprint.mliczek.com/api/login/google/callback |
| Discord | DISCORD_CLIENT_ID, DISCORD_CLIENT_SECRET | https://tuneprint.mliczek.com/api/login/discord/callback |
| Spotify | SPOTIFY_CLIENT_ID (PKCE) | https://tuneprint.mliczek.com/api/login/spotify/callback |

Spotify wymaga dostępu do zakresu user-top-read. Jeśli konto nie ma dostępu do aplikacji Spotify, gracz może wskazać publiczny ranking stats.fm. Baza kont serwera zawiera tokeny odświeżania połączonych kont Spotify, więc ogranicz dostęp do niej i jej kopii zapasowych.
