# Telefon Agent

Android telefonni o'zi boshqaradigan AI agent. Vazifani oddiy matn bilan yozasiz (masalan, "Chrome'da ob-havoni och"), agent esa telefon ekranini ko'rib, kerakli joyni bosadi, suradi va matn yozadi. Kompyuter kerak emas, hammasi telefonning o'zida ishlaydi.

## Qanday ishlaydi

1. Android **Accessibility Service** ekran skrinshotini oladi.
2. Skrinshot, ekran elementlari ro'yxati va vazifa AI modelga yuboriladi: **Gemini** (bepul) yoki **Claude** (pullik).
3. Model keyingi amalni tanlaydi: bosish, surish, matn yozish, ilova ochish, tugma bosish.
4. Xizmat amalni bajaradi va yangi skrinshot bilan sikl vazifa tugaguncha takrorlanadi.

## Texnologiyalar

- Kotlin, Android (minSdk 30 / Android 11+)
- Accessibility Service (skrinshot, gesturalar, matn kiritish)
- Anthropic Messages API (tool use, rasm kiritish)
- Tashqi kutubxonalarsiz (faqat Android SDK)

## Loyiha tuzilishi

```text
app/src/main/java/uz/telefonagent/
  MainActivity.kt    API kalit va vazifa kiritish ekrani
  AgentService.kt    agent sikli, gesturalar, skrinshot, STOP paneli, ruxsat so'rash
  Llm.kt             Gemini va Claude API bilan ishlash
  Prompts.kt         tizim ko'rsatmasi va agent amallari ro'yxati
.github/workflows/build.yml   GitHub Actions orqali APK yig'ish
```

## APK olish

1. **Actions** bo'limiga kiring > **APK yig'ish** > **Run workflow**.
2. 3-5 daqiqadan keyin `TelefonAgent-apk` artifaktini yuklab oling.
3. Ichidagi `app-debug.apk` ni telefonga o'rnating.

Yoki Android Studio'da loyihani oching va Build APK(s) qiling.

## Telefonda sozlash

1. Ilovani oching va Sozlamalar > Maxsus imkoniyatlar (Accessibility) da **Telefon Agent** ni yoqing.
   Android 13+ da kerak bo'lsa: Ilova sozlamalari > uch nuqta > "Cheklangan sozlamalarga ruxsat berish".
2. API kalitni kiriting: bepul [Gemini kalit](https://aistudio.google.com/app/apikey) (`AIza...`) yoki pullik [Anthropic kalit](https://console.anthropic.com) (`sk-ant-...`). Ilova kalit turini o'zi aniqlaydi.
3. Vazifani yozing va **Boshlash** ni bosing. Ekran tepasida holat paneli va **STOP** tugmasi chiqadi.

## O'yin rejimi

Asosiy ekrandagi **O'yin rejimi** belgisini yoqing, o'yinni oching va vazifa yozing (masalan, "Shu o'yinni o'ynab 1000 ball ol"). Agent bosh ekranga qaytmaydi, ochiq o'yin ustida ishlaydi (300 qadamgacha).

Qo'shimcha vositalar: `tap_repeat` (clicker o'yinlar uchun tez bosish), `tap_color` (rangi bo'yicha nishonni topib bosish), `hold`, tez `swipe`.

Cheklov: model har qadamda 5-10 soniya o'ylaydi, shuning uchun navbatma-navbat, jumboq, match-3, clicker, viktorina kabi sekin o'yinlar yaxshi ishlaydi. Flappy Bird kabi tez refleks o'yinlarini o'ynay olmaydi. Onlayn musobaqali o'yinlarda avtomatik o'ynash qoidalarni buzishi va akkaunt bloklanishiga olib kelishi mumkin.

## O'yin Bot (offline)

`oyinbot/` moduli: alohida, to'liq offline ilova (INTERNET ruxsati yo'q, AI model yo'q). Ekranni ko'rib, siz tanlagan nuqta yoki rang bo'yicha bosadi/suradi: avto-bosish, rang ovchisi, surish, rang trigeri. Tez clicker va reaksiya o'yinlari uchun; o'yinni "tushunmaydi".

## Xavfsizlik

- Pul to'lash, xabar yuborish, o'chirish kabi amallardan oldin agent Ha/Yo'q deb so'raydi.
- API kalit faqat telefonda saqlanadi.
- Bank ilovalari va parollar bilan ishlatish tavsiya etilmaydi; ba'zi ilovalar skrinshotni bloklaydi.
- Har qadam uchun API so'rovi ketadi va to'lanadi.

## Holati

Birinchi versiya, hali keng sinovdan o'tmagan. Xatolar uchun Issues bo'limidan foydalaning.
