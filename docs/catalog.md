# Muzyka w rundach

Android i przeglądarka pobierają trzy rankingi za zgodą gracza. Przed wejściem do pokoju można odznaczyć utwory. Trzy filtry zmieniają widok listy, a odznaczenie dotyczy utworu we wszystkich okresach.

Przy logowaniu serwer używa tokenu Spotify do odczytu profilu i wydaje osobny token TunePrint. Panel konta pokazuje nazwę, zdjęcie i statystyki wspólne dla obu platform. Serwer zapisuje wynik po ocenie ostatniej rundy. Przy restarcie odtwarza oczekujące zapisy według identyfikatora meczu. Trafność to udział poprawnych odpowiedzi we wszystkich rundach ukończonych meczów gracza. Remis na pierwszym miejscu daje wygraną każdemu ze zwycięzców.

Serwer sprawdza kolejne pozycje trzech rankingów każdego gracza w polskim katalogu Apple. Na początku
meczu losuje z połączonej puli dla okresu wybranego przez gospodarza tyle różnych nagrań, ile rund ustawił gospodarz.
Pomija pozycje bez dopasowania. Wspólny utwór może należeć do kilku uczestników.
Klient odtwarza fragment przez HTTPS. APK nie wymaga plików z katalogu `songs/`.

Zespół TunePrint potwierdza, że otrzymał od Apple mailową zgodę na używanie
fragmentów w tej aplikacji uczelnianej.
