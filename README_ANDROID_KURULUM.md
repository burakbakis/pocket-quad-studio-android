# Pocket Quad Studio — Samsung Galaxy Tab A (2016) / Android 8.1.0 Kurulum Rehberi

Bu proje **Samsung Galaxy Tab A (2016) — Android 8.1.0 (API 27, 2 GB RAM)** için sıfır PC/sunucu bağımlılığıyla, doğrudan tablette çalışan saf Kotlin + Android Views (AppCompat) uygulamasıdır.

## Öne Çıkan Özellikler ve Tab A 2016 Optimizasyonları
- **Saf RTMP Sunucu + Donanım H.264 Decoder:** `1935..1938` portlarında dahili Kotlin RTMP sunucusu + `MediaCodec` + `TextureView` ile gecikmesiz görüntüleme ve eşzamanlı `16:9` (yatay) / `9:16` (dikey) oran desteği.
- **25p (25 FPS) Varsayılan Açılış:** Başlangıçta otomatik **25p**; kamera dik veya yatay modda ise çözünürlük kodunu (`0x42`, `0x43`, `0x6C`) bozmadan yalnızca FPS bilgisini senkronlar.
- **720p • 4 Mbps Varsayılan Yayın Profili:** Galaxy Tab A 2016'nın 2 GB RAM ve 1200p/1080p donanım decoder sınırını zorlamadan 2–4 kameralı çoklu kurguda kilitlenmeyi önlemek için varsayılan `720p • 4 Mbps` seçilidir (tekli/çiftli güçlü kurulumlarda `1080p 8M/10M` seçilebilir).
- **Android 8.1 BLE Düzeltmeleri:** Sıralı GATT yazma kuyruğu (`onCharacteristicWrite`), MTU 247 pazarlığı, CCCD `0x2902` bekleme (`350 ms`) ve `07/45 -> 07/46` kamera onay bekleme.
- **3 Ekranlı Birleşik Tablet Arayüzü (`Quad` / `Slider` / `Kontrol`):**
  - **Quad Ekranı (Varsayılan):** Tam ekran 2×2 canlı kamera ızgarası; üst ortada `• REC` & `TAB ISO`, solda **Pil Göstergesi**, sağda **Ses VU Metre** + `PAN / TILT` açı HUD'u, **Cam 2** sol altta bas-tut (≥ 3 sn) thumbnail kaydetmeli **`A / B / C / D`** konuşmacı presetleri, kamera yeniden adlandırma (`Ad`), kulaklıktan canlı ses dinleme (`🔊/🔇`) ve **Solo** modda video üzerinde şeffaf **Floating PTZ Joystick HUD**.
  - **Slider & Motion Ekranı:** Varsayılan olarak **Cam 4** ile eşli (`sliderSlotId`), S-eğrisi zamanlı **A ↔ B** hareket kontrolü, native Android BLE **Edelkrone SliderONE V2/V3** motor sürücüsü, **Mezopan (F1 ↔ F2)** ve hazır çekim setupları.
  - **Kamera Kontrol & Setup Studio:** Tekil veya `ALL SYNC` gimbal/zoom/AF/ActiveTrack, Cam 2 `A/B/C/D` listesi ve tam **0x02 Setup Studio** (Çekim Modu, Çözünürlük/FPS, Renk D-Log M/HLG, Manuel Shutter/ISO/EV, Beyaz Ayarı Kelvin, Stereo/Mono, Setup Profilleri).
- **Tam Kamera & Gimbal Kontrolleri:** Hızlı UDP ACK/Seq/Watchdog kurtarmalı 20 Hz Joystick, `Reset Angle`, `Flip 180°`, `1x–3x` Zoom, RTMP AAC canlı ses dinleme ve isteğe bağlı **TAB ISO** MP4 kayıt (`Movies/PocketQuadStudio`).

---

## APK Dosyasını GitHub Actions ile Üretme (iPad IPA ile Aynı Yöntem)

Bu bilgisayarda Android SDK / JDK kurulu olmadığı için `.apk` dosyasını iPad'deki gibi GitHub üzerinde ücretsiz olarak derleyebilirsiniz (Android'de 7 günlük imza süresi kısıtı yoktur — kurduğunuzda kalıcı çalışır):

1. GitHub'da yeni bir repository oluşturun (ör. `pocket-quad-studio-android`).
2. `d:\anti\pocket_quad_studio_android` klasöründen GitHub'a yükleyin (`git remote add origin ...` ve `git push -u origin main`).
3. GitHub'da **Actions** sekmesini açın → `Build Pocket Quad Studio Android APK` iş akışı otomatik çalışacaktır (~2–3 dk).
4. Tamamlandığında en alttaki **Artifacts** bölümünden **`PocketQuadStudio_Android8_APK`** dosyasını indirin ve ZIP'ten çıkan **`app-debug.apk`** dosyasını tablete (USB kablo veya Google Drive ile) aktarın.

---

## Galaxy Tab A (2016) Tablette Kurulum ve İlk Kullanım
1. Tablette `app-debug.apk` dosyasına dokunun; Android **"Bu kaynaktan uygulamalara izin ver"** (Bilinmeyen Uygulamaları Yükle) uyarısı çıkarsa onaylayın ve kurun.
2. İlk açılışta **Konum (Bluetooth tarama için Android 8.1 şartı)** ve **Depolama** izinlerini onaylayın.
3. Tableti Pocket 3'lerin bağlanacağı **2.4/5 GHz Wi-Fi ağına** bağlayın (kendi telefonunuzun hotspot'u veya saha router'ı olabilir).
4. Pocket 3'leri açın (telefonda **DJI Mimo kapalı olsun**), **BLE Tarama** butonuna basın → Wi-Fi SSID/Şifresini girip sırayla **Cam 1..4** slotlarına bağlayın ve kamera ekranında gelen Wi-Fi/yayın onayını kabul edin.
