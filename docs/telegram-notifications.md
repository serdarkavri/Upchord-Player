# Telegram duyuruları

Her yeni APK sürümü, GitHub Actions tarafından Türkçe bir mesaj olarak Telegram
kanalına gönderilir. Mesaj, sürümün GitHub notlarını çevirir; APK ve sürüm
sayfası bağlantılarını ekler.

## Gerekli secret'lar

Depoda **Settings → Secrets and variables → Actions** altına iki secret ekleyin:

| Secret | Değer |
| --- | --- |
| `TELEGRAM_BOT_TOKEN` | [@BotFather](https://t.me/BotFather) ile oluşturduğunuz botun token'ı |
| `TELEGRAM_CHAT_ID` | Kanalın `@kullaniciadi` adresi veya `-100...` ile başlayan sayısal kimliği |

İsteğe bağlı olarak `DEEPL_API_KEY` eklenebilir. Varsa Google Translate yerine
DeepL kullanılır; ücretsiz DeepL anahtarları `:fx` ile biter.

Botu kanala **yönetici** olarak ekleyin ve en az **Post Messages** iznini verin.
Bot kanala yönetici değilse Telegram `403` döndürür.

Özel kanallarda sayısal kimliği almak için kanala bir mesaj gönderin, ardından
botun güncellemelerini okuyun:

```bash
curl "https://api.telegram.org/bot$TELEGRAM_BOT_TOKEN/getUpdates"
```

Yanıttaki `channel_post.chat.id` değeri `TELEGRAM_CHAT_ID` olarak kullanılır.

## Nasıl çalışır

- `Release APK` işi yeni bir sürüm yayınladıktan sonra `telegram` işi çalışır.
- `tools/telegram_release.py` sürümün notlarını GitHub API'den okur, Türkçeye
  çevirir ve Telegram'ın 4096 karakter sınırına göre böler.
- Duyurudan sonra `arm64-v8a` APK dosyası `.zip` olarak belge şeklinde eklenir. Evrensel APK
  (~88 MB) Telegram'ın 50 MB yükleme sınırını aştığı için yalnızca bağlantı
  olarak mesajda kalır. Arm64 APK de sınırı aşarsa dosya eklenmez, bağlantı yeter.
- Secret'lar eksikse duyuru atlanır ve iş bir uyarı ile yeşil kalır. APK
  yayınlanmaya devam eder.
- Aynı tag yeniden çalıştırılırsa mevcut APK değiştirilir; yeni sürüm
  oluşmadığı için ikinci bir duyuru gönderilmez.

## Var olan bir sürümü yeniden duyurma

Sürüm notlarını düzenledikten sonra **Actions → Telegram announcement → Run
workflow** ekranından tag'i girin. Önce `dry_run` açıkken çalıştırıp mesajı
görmek, sonra gerçek gönderim yapmak en güvenlisidir.

```bash
gh workflow run telegram-announce.yml -f tag=v2.0.38 -f dry_run=true
gh run watch
```

Bu ikinci gönderim kanalda yeni bir mesaj oluşturur; önceki mesajı silmeniz
gerekir.

## Çeviri hakkında

Google Translate ücretsiz uç noktası kullanılır ve teknik terimler için küçük
düzeltmeler uygulanır. Çeviri servisi yanıt vermezse mesaj İngilizce sürüm
notlarıyla, Türkçe başlık ve bağlantılarla gönderilir. Daha iyi çeviri için
`DEEPL_API_KEY` ekleyin.
