# Mac ve Claude Code kurulumu
1. Kendi fork'unu clone et; geliştirme dalına geç. Upstream remote ekle (pull/fetch amaçlı).
2. Claude Code güncel sürümünü çalıştır. .claude/skills altındaki yerel skill'ler mevcut.
3. İsteğe bağlı ECC: önce https://github.com/affaan-m/ECC resmi depoyu ve hook'ları incele. Claude içinden `/plugin marketplace add https://github.com/affaan-m/ECC` ve `/plugin install ecc@ecc` (proje kapsamını seç). Plugin ve manuel kurulumu üst üste yapma.
4. Android için https://github.com/rcosteira79/android-skills ve https://github.com/ahmed3elshaer/everything-claude-code-mobile adayları; yalnız gerekli, incelenmiş skill'leri seç. https://github.com/VoltAgent/claude-code-skills tüm kaynaklar için katalogdur, tek kurulum paketi değildir. Resmi doküman: https://code.claude.com/docs/en/skills.
5. Üçüncü taraf plugin'ler otomatik yüklenmez; hook, MCP ve izinleri önce incele, sır veya kişisel belge paylaşma. Geniş izin/skip-permissions yok.
6. Terminalde `claude` ile başla. İlk prompt: "CLAUDE.md ve docs dosyalarını oku. M0 baseline analizi ve CI planı ile başla. Mevcut uygulama kodunu bozma. Sonuçları PROGRESS.md'ye kaydet."
7. Actions sekmesinden fork workflow'larını etkinleştirmen gerekebilir. İlk build için upstream workflow tetiklerini ve debug imzalama gereksinimini kontrol et; release artifact imzasız olabilir. Mac'te `adb` ile fiziksel cihaz testleri yapılabilir.
