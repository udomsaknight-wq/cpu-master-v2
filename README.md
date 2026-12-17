# CPU Master – Android Native Real-Time Monitor

โปรเจกต์ Android (Kotlin + Native Hardware Bridge) ที่อ่านข้อมูลจริงจากอุปกรณ์แบบเรียลไทม์ทุก 1 วินาที

## วิธีสร้างไฟล์ APK

### วิธีที่ 1: สร้างอัตโนมัติผ่าน GitHub Actions (ไม่ต้องลงโปรแกรมในเครื่อง)
1. แตกไฟล์ ZIP นี้ แล้วเปิดเข้าไปในโฟลเดอร์ `cpu-master-android-native`
2. อัปโหลดไฟล์และโฟลเดอร์ทั้งหมดข้างในขึ้น Repository ใหม่บน GitHub (ต้องมีโฟลเดอร์ `.github/workflows/build-apk.yml` อยู่ชั้นนอกสุดของ Repo)
3. เปิดแท็บ **Actions** → เลือก **Build CPU Master APK** → กด **Run workflow** (หรือรอระบบรันอัตโนมัติ)
4. เมื่อสร้างเสร็จ ดาวน์โหลด Artifact ชื่อ `cpu-master-realtime-apk` แล้วแตกไฟล์นำ `app-debug.apk` ไปติดตั้งลงมือถือ Android

### วิธีที่ 2: สร้างผ่าน Android Studio
1. เปิด Android Studio → เลือก **Open** → เลือกโฟลเดอร์ `cpu-master-android-native`
2. รอ Gradle Sync เสร็จ
3. ไปที่ **Build → Build Bundle(s) / APK(s) → Build APK(s)**
4. นำไฟล์ `app/build/outputs/apk/debug/app-debug.apk` ไปติดตั้งบนมือถือ
