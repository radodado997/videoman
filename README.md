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
