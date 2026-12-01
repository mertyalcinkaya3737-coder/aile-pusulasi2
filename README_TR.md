# Aile Pusulası (Sürüm 2.0 - Material 3, Rota Geçmişi & Zamanlayıcı)

Ebeveyn ve çocuk cihazları arasında **canlı konum**, **günlük konum geçmişi (rota takibi)**, **güvenli bölge (geofence)**, **saatlik kullanım planlaması (okul/uyku saati zamanlayıcı)**, **uygulama engelleme** ve **otomatik canlı kamera/ses/ekran bağlantısı** sunan Android uygulamasıdır.

## Yeni Eklenen Özellikler (v2.0)
- **Material Design 3 Kart Arayüzü (`MainActivity`)**: Ebeveyn ve çocuk panelleri modern `MaterialCardView`, renkli durum rozetleri (`badgeChip`), `TextInputLayout` ve tonal butonlarla yenilendi.
- **Konum Geçmişi Listesi & Rota Takibi (`ProtectionService`)**: Gün boyunca alınan koordinatlar zaman damgası, hız ve pil seviyesiyle `location_history` koleksiyonuna kaydedilir; tek dokunuşla tekil nokta veya başlangıç-bitiş rotası haritada açılabilir.
- **Saatlik Kullanım Planlaması / Zamanlayıcı (`AppBlockerService`)**: `controls/schedule_rules` belgesi üzerinden belirli saat aralıklarında (ör. `20:00 - 07:00` uyku veya `08:30 - 15:30` okul saatleri, isteğe bağlı hafta içi filtresiyle) seçili veya tüm uygulamalar otomatik kısıtlanır.

## GitHub Actions ile Ücretsiz APK Oluşturma
Projede `.github/workflows/android.yml` dosyası hazır olarak yer almaktadır:
1. ZIP içindeki `AilePusulasi` klasörünün içeriğini GitHub deponuzun ana dizinine yükleyin (`build.gradle.kts`, `app/`, `.github/` en üst dizinde olmalıdır).
2. Firebase Console'dan indirdiğiniz kendi `google-services.json` dosyanızı `app/google-services.json` konumuna koyun ve `firestore.rules` kurallarını Firebase Firestore'a yayınlayın.
3. GitHub deponuzda **Actions** sekmesine girip **Build Aile Pusulasi APK** iş akışını çalıştırın (veya `main` dalına push yapın).
4. İşlem tamamlandığında sayfanın altındaki **Artifacts** bölümünden **`AilePusulasi-v2-debug-apk`** dosyasını indirip Android cihazlara kurabilirsiniz.
