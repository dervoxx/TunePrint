# Serwer gry

Pod ścieżką `/` Ktor udostępnia klienta WWW z paczki serwera. Przy budowaniu
korzysta z tego samego `spotifyClientId` i adresu powrotu Spotify co Android.
Do logowania w przeglądarce użyj `https://tuneprint.mliczek.com/`.

W katalogu projektu uruchom `./gradlew :server:run` (Windows: `.\gradlew.bat :server:run`).
Serwer nasłuchuje pod `ws://localhost:8080/game`. Port można zmienić zmienną
`PORT`.

Paczkę do uruchomienia na innym komputerze tworzy `./gradlew :server:distZip`.
Do pakowania ustaw publiczny identyfikator aplikacji Spotify przez `SPOTIFY_CLIENT_ID`
lub właściwość Gradle `spotifyClientId`. W GitHub Actions użyj zmiennej repozytorium
`SPOTIFY_CLIENT_ID`. Workflow buduje ZIP z konfiguracją Spotify, gdy zmienna
jest ustawiona. APK debug i raporty testów zapisuje pod SHA commita.
Rozpakuj `server/build/distributions/server.zip` i uruchom `server/bin/server.bat`
na Windows albo `server/bin/server` na Linuxie z Javą 17 lub nowszą.

## Przebieg połączenia

- Jedna ramka tekstowa zawiera jedno polecenie JSON. Typy wiadomości definiuje
  [Protocol.kt](../shared/src/main/kotlin/pl/tuneprint/net/Protocol.kt).
  `list` zwraca wolne pokoje. `create` i `join` wymagają ważnego tokenu konta TunePrint (`accountToken`), nazwy i pola
  `tracks` z metadanymi Spotify. Dołączenie wymaga również sześciocyfrowego kodu.
  Serwer przeszukuje polski katalog Apple Music i pobiera adres podglądu ze strony nagrania dla kolejnych pozycji z rankingów gracza.
  Przy starcie losuje z połączonej puli jeden różny utwór na każdą ustawioną rundę. Potrzebne jest co najmniej
  jedno dopasowanie. Opcjonalnie `import` przyjmuje tę samą listę i zwraca
  zdarzenie `catalog` z mapą identyfikatorów Spotify na nagrania Apple (`recordingKeys`) oraz listą pozycji do ponowienia (`unavailableIds`).
- Pierwszy komunikat `state` zawiera prywatny `token` i `playerId` obok stanu
  pokoju. Po utracie połączenia klient ma 120 s na `resume` z tym tokenem.
  Wznowienie zastępuje poprzednie połączenie. `leave` natychmiast unieważnia
  token. Po odejściu gospodarza jego rolę przejmuje kolejny uczestnik.
- Gospodarz wybiera w lobby tryb, limit miejsc (3–8), liczbę rund i wskazówkę
  o liczbie właścicieli. Start wymaga co najmniej trzech połączonych osób.
  Serwer losuje bez powtórzeń z katalogów graczy,
  uwzględniając metadane wymagane w wybranym trybie.
- Po 3 s odliczania uczestnicy mają 15 s na odpowiedź. Polecenia `draft`,
  `answer` i `ready` wymagają bieżącego `roundNumber`. Odpowiedzią jest
  `ownerIds`, `title` lub `artist`, zależnie od trybu. `draft` aktualizuje
  prywatny wybór, a pusty wybór go usuwa. `answer` zatwierdza odpowiedź raz.
  Po upływie czasu serwer ocenia ostatni niepusty szkic z czasem 15 s.
- W trakcie rundy serwer podaje losowy klucz audio, adres HTTPS fragmentu Apple i identyfikatory osób, które
  odpowiedziały. Rozwiązanie, odpowiedzi i nowe punkty publikuje razem po
  rundzie. Kolejne odliczanie rusza po gotowości wszystkich lub po 30 s.
  Po ostatniej rundzie gracze najpierw widzą rozliczenie odpowiedzi, a następnie podium. Gospodarz może wrócić do lobby
  przez `replay`.

Pokoje i wyniki istnieją w pamięci jednego procesu. Restart kończy sesje.
Statystyki kont i skróty tokenów sesji są zapisywane poza katalogiem wydania w `~/.local/share/tuneprint/accounts.json`. Ścieżkę można zmienić przez `TUNEPRINT_ACCOUNTS_FILE`.
Odejście w trakcie meczu zachowuje gracza w wynikach i wśród właścicieli
do końca rozgrywki. Pozostali mogą przejść dalej po własnych odpowiedziach.
Serwer usuwa pokój po odejściu lub wygaśnięciu sesji ostatniej osoby.

Testy reguł i protokołu uruchamia `./gradlew :server:test`.

## Cloudflare Tunnel

Na hoście tunelu ustaw serwerowi `HOST=127.0.0.1` i wolny `PORT`.
W Cloudflare skieruj host `tuneprint.mliczek.com` do usługi `http://127.0.0.1:PORT`.
