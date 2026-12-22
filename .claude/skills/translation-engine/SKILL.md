---
name: translation-engine
description: Offline translation, model management, caching or optional online providers.
---
# translation-engine
Reuse TranslationCoordinator and catalog. Explicitly distinguish missing model, OCR and unsupported language; preserve paragraph context and map 1:N segments. Default offline, optional online with explicit consent and visible provider/cost; do not send personal documents silently. Version cache keys. Test en/fa/ar/he -> tr in airplane mode.
Read docs/PROJECT_REQUIREMENTS.md and docs/TEST_PLAN.md. Record evidence, blockers and changes in docs/PROGRESS.md.
