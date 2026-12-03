# Location Alarm (Android)

Bus ya train me destination ke paas pahunchte hi alarm bajata hai. **Phone lock ho tab bhi chalta hai.**

## GitHub se APK banane ke steps

1. GitHub par naya repository banaiye (jaise `LocationAlarm`), Public ya Private dono chalega.
2. Is zip ko unzip kijiye. Phir **andar ki saari files** (`.github` folder bhi) repo me upload kijiye:
   - **Website se:** repo → *Add file → Upload files* → files/folders drag kijiye → *Commit changes*.
     > `.github` folder hidden hota hai. Agar upload na ho to GitHub par *Add file → Create new file* me naam `.github/workflows/build-apk.yml` likhiye aur us file ka content paste kar dijiye.
   - **Ya git se:**
     ```bash
     git init && git add . && git commit -m "Location Alarm"
     git branch -M main
     git remote add origin https://github.com/<aapka-username>/LocationAlarm.git
     git push -u origin main
     ```
3. Repo me **Actions** tab kholiye. "Build APK" chalna shuru ho jayega (5–8 minute lagte hain).
   Agar na chale to *Build APK → Run workflow* dabaiye.
4. Build hara (✓) ho jaye to us run ko kholiye → neeche **Artifacts → LocationAlarm-apk** download kijiye → zip kholiye → `LocationAlarm.apk`.
5. APK phone par bhejiye aur install kijiye. Android "unknown apps" ki permission maangega, use allow kijiye.

**Release link chahiye?** Ek tag push kijiye: `git tag v1.0 && git push origin v1.0`. APK repo ke *Releases* section me aa jayega.

## Pehli baar use karte waqt
- App khulte hi Location permission maangega → **"While using the app"** allow karein. Aapki current location apne aap set ho jayegi. Notifications → **Allow**.
- Settings me **"Remove battery restriction"** dabakar *Unrestricted / Don't optimize* choose karein. Xiaomi, Oppo, Vivo aur Realme phones par ye zaroori hai.
- Android 14+ par **"Allow full-screen alarm on lock screen"** button dikhe to use bhi on kar dijiye.

## Features
- **Automatic current location**: app khulte hi aapki location detect ho jaati hai (GPS off ho to use on karne ka popup aata hai). Map par aap aur destination dono dikhte hain, aur aapko sirf destination chunna hota hai. "Locate me" button se location refresh hoti hai.
- **English interface**: app ka saara text English me hai
- **Real-time GPS** (Google Fused Location): distance, ETA, speed, accuracy aur disha
- **Custom geofence radius**: 100 m se 10 km tak (slider + presets)
- **Battery optimization**: door ho to low-power checks (10–90 s, low battery par 150 s), aur stop ke ~3× radius andar aate hi har 3 s precise GPS. Alarm bajte hi GPS band ho jaata hai.
- **Background tracking**: foreground service hai, isliye phone lock hone par ya app band karne par bhi tracking chalti hai
- **Alarm**: alarm volume par ringtone, vibration, aur lock screen ke upar full-screen alarm screen
- **"Stop nikal gaya" alarm**: agar aap stop ke paas aakar door jaane lagein
- **Notifications**: tracking shuru hone par, 10/5/2 km baaki rehne par, aur pahunchne par ("Alarm band karo" button ke saath)
- **OpenStreetMap**: koi API key ya Google account nahi chahiye. Dark mode me map bhi dark dikhta hai.
- **Map se destination chunna (bina type kiye)**: "Pick destination on map" se full-screen map khulta hai. Map ko pin ke neeche khiskaiye, ya zoom karne par dikhne wale paas ke **railway station 🚆 / bus stop 🚌 icon** par tap kijiye. Address apne aap dikhta hai. Chhote map par long-press karke bhi destination set kar sakte hain.
- **Offline map**: safar se pehle "Save map offline" dabaiye. Stop ke aas-paas ka map (zoom 11–16) phone me save ho jaata hai. Jo map aap dekhte hain wo bhi 30 din tak cache rehta hai. GPS alarm ko internet nahi chahiye.
- **Search** (Android geocoder), coordinates, aur saved stops
- **Dark / Light / Auto theme**. Dark mode me map bhi dark dikhta hai.

## Tech
Kotlin · minSdk 26 (Android 8+) · targetSdk 34 · osmdroid (OpenStreetMap) · Overpass API (stations/bus stops) · Play Services Location · Material 3

`app/jaago.keystore` ek fixed signing key hai, taaki har naya build purane app ke upar update ho sake. Play Store par daalna ho to apni private key banaiye aur use GitHub Secrets me rakhiye.

Map data © OpenStreetMap contributors.
