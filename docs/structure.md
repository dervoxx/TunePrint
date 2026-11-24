# Struktura

- `composeApp/` zawiera aplikację Android oraz wspólne komponenty Compose. Podium
  z `src/commonMain/` trafia do WWW przez punkt wejścia w `src/wasmJsMain/`.
- `server/` zawiera serwer Ktor i klienta WWW w `src/main/resources/web/`.
  Serwer prowadzi pokoje, odmierza czas rund i wylicza wyniki.
- `shared/` definiuje protokół gry. Android i serwer używają typów Kotlin,
  a przeglądarka odczytuje ich reprezentację JSON.
- `gradle/`, `gradlew`, `gradlew.bat` — Gradle Wrapper; konfiguracja budowania
  znajduje się w katalogu głównym i module aplikacji.
- `docs/` — dokumentacja, w tym [uruchomienie Androida](android.md).
