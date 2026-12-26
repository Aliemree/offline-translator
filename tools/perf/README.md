# Ölçüm betikleri

Uygulamanın hız, bellek ve ağ hedeflerini emülatörde veya cihazda ölçer. Hedefler
`docs/DECISIONS.md` içindedir. Emülatörde geçen bir ölçüm cihazda geçti sayılmaz.

Hepsi bash betiğidir; `adb` gerekir. Çıktı CSV olarak `OUT` dosyasına eklenir.
Paket adı: `dev.aliemree.okumahane`.

| Betik | Ne ölçer | Örnek |
|---|---|---|
| `start.sh` | Soğuk veya ılık başlangıç (`am start -W`, TotalTime), 5 tekrar, ortanca | `start.sh emulator-5560 dev.aliemree.okumahane soğuk` |
| `scanned_open.sh` | Kitap açılışı: ilk sayfa resmi, ilk OCR metni, dil sonucu (ms) | `PAGE=0 scanned_open.sh emulator-5560 dev.aliemree.okumahane <kitap-id> 3` |
| `frames.sh` | Kaydırmada donmuş kare oranı (`dumpsys gfxinfo` janky %) | önce okuyucuyu açın, sonra `frames.sh emulator-5560 dev.aliemree.okumahane 20` |
| `netstats.sh` | Boşta UID ağ baytları (hedef 0) | `netstats.sh emulator-5560 dev.aliemree.okumahane 30` |
| `mem_scenarios.sh` | 4 GB bellek senaryoları, tepe PSS | `mem_scenarios.sh emulator-5560 dev.aliemree.okumahane S1` |

## Notlar

- `scanned_open.sh` debug derleme ister (`run-as`, `sqlite3`). Her turda kitabın dilini boşaltır
  (`sourceLanguage` NULL, `translate` 0), sayfa metinlerini ve çevirilerini siler. Kitabın kendisi,
  konumu, yer imleri ve öteki kitap ayarları (ses, hız, okuma kipi, Osmanlıca katmanı, görünüm) kalır.
  Kişisel kitapla değil, kamu malı veya sentetik kitapla çalıştırın.
- Süreler uygulamanın debug günlüğünden okunur. Günlük satırları yalnız sayfa numarası ve
  süre taşır; kitap metni veya adı yazılmaz.
- Başka bir iş makineyi yorarken alınan ölçüm güvenilmez. Ölçümden önce `uptime` ile yükü
  kontrol edin ve önce/sonra ölçümlerini aynı koşulda alın.
- Paylaşılan emülatörde her kurulum ve ölçüm kilitle çalışır:
  `emu-lock.sh <seri> <komut>`.
