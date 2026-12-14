# Videoman TV

Lekki odtwarzacz wideo na **Android TV / projektor** oparty o systemowy `WebView` z blokowaniem wyskakujących okien, filtrem domen reklamowych i wirtualnym kursorem pod pilota.

## Funkcje
- **Blokada popupów i nowych kart:** `setSupportMultipleWindows(false)` oraz `onCreateWindow` zwracające `false`.
- **Blokada schematów zewnętrznych:** blokuje przekierowania typu `intent://`, `market://` itp.
- **Filtr domen (`AdBlocker`):** wycina żądania do domen z `app/src/main/assets/blocked_hosts.txt` w `shouldInterceptRequest` (zwracając `204 No Content`).
- **Pełny ekran HTML5 wideo:** obsługa `WebChromeClient.onShowCustomView`.
- **Wirtualny kursor pod pilota (D-Pad):**
  - Strzałki: ruch kursora
  - `OK` / `Enter`: kliknięcie w miejscu kursora
  - `Menu`: przełączenie trybu kursora
  - `Back`: wyjście z pełnego ekranu / cofnięcie / zamknięcie odtwarzacza

## Uruchomienie
1. Otwórz katalog `videoman` w **Android Studio** (projekt nie zawiera lokalnie skonfigurowanego Android SDK).
2. Zbuduj i zainstaluj na Android TV / projektorze przez ADB lub kabel USB.
3. Dodatkowo w ustawieniach sieci Android TV warto ustawić **Private DNS** (np. `dns.adguard-dns.com`) jako drugą warstwę ochrony.

## Lista blokowanych hostów

Aplikacja zawsze ma lokalną kopię `app/src/main/assets/blocked_hosts.txt`. Generator `tools/generate_blocklist.py` łączy hosty z `tools/manual_blocked_hosts.txt` z regułami EasyList/EasyPrivacy zdefiniowanymi w `tools/blocklist_sources.json`. Konwersja jest celowo szeroka: warunki reguł ABP, takie jak typ zasobu lub `third-party`, są spłaszczane do blokady hosta. Może to blokować również zasoby potrzebne stronie; nie jest to pełna implementacja formatu ABP. `manual_blocked_hosts.txt` jest bezwarunkową listą projektu — wpisy ręczne pozostają aktywne także wtedy, gdy źródłowa lista zawiera wyjątek.

Generator korzysta ze standardowej biblioteki Pythona (Python 3.10+) i GitHub Contents API. Wszystkie źródła są pobierane z jednego, rozwiązanego na początku uruchomienia commita upstream, a manifest zapisuje commit i SHA blobów plików. Uruchomienie lokalne:

```sh
python3 -m unittest discover -s tools -p 'test_*.py' -v
python3 tools/generate_blocklist.py
```

Wynik trafia do assets, a manifest do `build/blocklist/current.json`. Przed publicznym rozpowszechnianiem wygenerowanej listy sprawdź wymagania źródła i atrybucji: [EasyList licence](https://easylist.to/pages/licence.html). Generator zapisuje SHA blobów źródłowych w manifeście.

### Aktualizacje z Supabase

Workflow `.github/workflows/publish-blocklist.yml` raz w tygodniu pobiera aktualne źródła, uruchamia testy i publikuje wygenerowaną listę do publicznego bucketu `videoman`. Można go też uruchomić ręcznie z GitHub Actions. Do zapisu workflow wymaga sekretu repozytorium `SUPABASE_SERVICE_ROLE_KEY`; klucz nie jest używany ani umieszczany w aplikacji. Bucket służy do publicznego odczytu:

- `blocklist/current.json` — mały manifest z SHA-256 i ścieżką do wersji;
- `blocklist/versions/<sha256>.txt` — niezmienny plik hostów.

Workflow wysyła plik wersjonowany jako pierwszy, manifest jako ostatni. Przy niezmienionym hashu nie wysyła ponownie listy. **Przed pierwszym uruchomieniem dodaj `SUPABASE_SERVICE_ROLE_KEY` w GitHub → Settings → Secrets and variables → Actions → New repository secret.** Nie wklejaj tego klucza do repozytorium ani do aplikacji.

Aplikacja sprawdza manifest w tle przy otwieraniu odtwarzacza: po udanym sprawdzeniu czeka 24 godziny, a po błędzie ponawia próbę po godzinie. Pobiera listę tylko wtedy, gdy hash jest inny; po pobraniu weryfikuje hash, rozmiar i liczbę hostów. Poprawna lista jest zapisywana lokalnie jako ostatnia sprawdzona kopia. Gdy endpoint jest niedostępny, używana jest ostatnia poprawna kopia, a jeśli jej nie ma — lokalny asset. Adresy otwieranych stron nie są wysyłane do Supabase.
