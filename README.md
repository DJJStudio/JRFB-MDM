# JRFB MDM

แอป MDM สำหรับใช้ในออฟฟิศ — ให้ฝ่าย IT **รีโมทเข้าควบคุมเครื่อง / ดูหน้าจอสด / เข้าถึงไฟล์** ของเครื่องพนักงาน (เช่น เครื่องยิงบาร์โค้ดของบริษัท) ผ่าน Wi-Fi/LAN เดียวกัน

APK เดียวใช้ได้ทั้ง 2 บทบาท เลือกตอนเปิดครั้งแรก:
- **Agent (เครื่องพนักงาน)** — เครื่องที่ถูกควบคุม
- **Admin (เครื่อง IT)** — เครื่องที่ใช้ควบคุม

IT ควบคุมได้ **2 ช่องทาง**:
1. **แอป Admin** บนมือถือ/แท็บเล็ต Android อีกเครื่อง
2. **เว็บเบราว์เซอร์** (คอม/มือถือ) — เปิด `http://<ip เครื่องพนักงาน>:6606` ใส่ PIN ใช้ได้เลย ไม่ต้องลงอะไร

> ไฟล์ APK: `app/build/outputs/apk/debug/app-debug.apk` (ทดสอบบน Android 17 แล้ว ผ่านทั้งหมด)

---

## ความสามารถ

| ฟีเจอร์ | รายละเอียด |
|---|---|
| 🖥 ดูหน้าจอสด | สตรีม JPEG ปรับ fps ตามความเร็วเน็ตอัตโนมัติ |
| 🎮 ควบคุมระยะไกล | แตะ / กดค้าง / ปัด / ปุ่ม Back-Home-Recents / พิมพ์ข้อความ (ผ่าน Accessibility) |
| 📁 จัดการไฟล์ | ดู / ดาวน์โหลด / อัปโหลด / ลบ / สร้างโฟลเดอร์ / เปลี่ยนชื่อ (All files access) |
| 🔒 ล็อกหน้าจอ | สั่งล็อกเครื่องจากระยะไกล (Device Admin) |
| 🔍 ค้นหาเครื่องอัตโนมัติ | เจอเครื่องพนักงานในเครือข่ายเองด้วย mDNS/NSD หรือใส่ IP ตรงก็ได้ |
| 🔁 เปิดเองหลังรีบูต | Agent ทำงานต่อหลังเปิดเครื่อง |

### รีโมทโดยไม่ต้องขออนุญาตบนเครื่อง
เครื่องพนักงานเป็นของบริษัท IT จึงเข้าดู/ควบคุมได้ทันที — เมื่อเปิดสิทธิ์ **Accessibility** ของ JRFB MDM แล้ว แอปจะ **กดยอมรับกล่อง "แชร์หน้าจอ" ให้อัตโนมัติ** ผู้ใช้ไม่ต้องแตะอะไรเลย

> ⚠️ ข้อจำกัดของ Android: แถบสถานะจะขึ้นไอคอนสีแดง (กำลังบันทึกหน้าจอ) ตลอดเวลาที่ IT ดูจอ — ซ่อนไม่ได้บนเครื่องที่ไม่ root/ไม่ใช่แอประบบ นี่เป็นกลไกความปลอดภัยที่ Google บังคับ

---

## ความปลอดภัย
- เชื่อมต่อด้วย **PIN** ต่อเครื่อง — Agent เก็บเฉพาะ SHA-256 ของ PIN, ยืนยันแบบ challenge-response (PIN ไม่วิ่งผ่านเน็ตตรงๆ)
- ใส่ PIN ผิดมีหน่วงเวลากันเดา
- ทำงานในวง LAN/Wi-Fi ของบริษัทเท่านั้น (TCP port **8765**) — **ไม่ควรเปิด port นี้ออกอินเทอร์เน็ต**

---

## วิธีติดตั้งใช้งาน

### เครื่องพนักงาน (Agent)
1. ติดตั้ง APK แล้วเปิดแอป → เลือก **เครื่องพนักงาน (Agent)**
2. ตั้ง **ชื่อเครื่อง** + **PIN** แล้วกดบันทึก
3. กด **ตั้งค่า** ทีละข้อให้ครบ (จะเป็น ✅ ทั้งหมด):
   - แจ้งเตือน, **เข้าถึงไฟล์ทั้งหมด**, **ควบคุมระยะไกล (Accessibility)**, ล็อกหน้าจอ (Device Admin), ไม่จำกัดแบตเตอรี่
4. กด **▶ เริ่ม Agent**

### เครื่อง IT — ทางที่ 1: แอป Admin
1. เปิดแอป → เลือก **เครื่อง IT (Admin)**
2. เครื่องพนักงานที่เปิด Agent จะโผล่ในรายการเอง — แตะเลือก แล้วใส่ PIN
3. เลือกเมนู: **ดูหน้าจอ/ควบคุม**, **จัดการไฟล์**, หรือ **ล็อกหน้าจอ**

ไฟล์ที่ดาวน์โหลดมาจะอยู่ใน `Download/OfficeMDM/` ของเครื่อง IT

### เครื่อง IT — ทางที่ 2: เว็บเบราว์เซอร์ (ไม่ต้องลงแอป)
1. ดู IP เครื่องพนักงานจากหน้า Agent (บรรทัด `🌐 รีโมทผ่านเว็บ`)
2. เปิดเบราว์เซอร์บนคอม/มือถือ → ไปที่ `http://<ip>:6606`
3. ใส่ PIN → ใช้ได้เลย: แท็บ **หน้าจอ** (ดูสด + แตะ/ลาก/ปุ่ม/พิมพ์/ล็อก) และแท็บ **ไฟล์** (ดู/ดาวน์โหลด/อัปโหลด/ลบ/เปลี่ยนชื่อ/สร้างโฟลเดอร์)

> เว็บใช้ HTTP ภายใน LAN (port 6606) — เหมาะกับเครือข่ายบริษัทที่ควบคุมได้ อย่าเปิด port ออกเน็ต

---

## ตั้งค่าเครื่องบริษัทให้พร้อมแบบรวดเดียว (ผ่าน adb)
สำหรับ IT ที่ต้องเซ็ตอัพเครื่องยิงบาร์โค้ดหลายเครื่อง — ให้สิทธิ์ครบโดยไม่ต้องกดในแอป:

```powershell
adb install -r app-debug.apk
adb shell appops set com.office.mdm MANAGE_EXTERNAL_STORAGE allow
adb shell settings put secure enabled_accessibility_services com.office.mdm/com.office.mdm.agent.RemoteInputService
adb shell settings put secure accessibility_enabled 1
adb shell dpm set-active-admin com.office.mdm/.agent.AdminReceiver
adb shell dumpsys deviceidle whitelist +com.office.mdm
```

ป้องกันการถอนแอป + สิทธิ์เต็ม (เครื่องต้องยังไม่มีบัญชีผู้ใช้):
```powershell
adb shell dpm set-device-owner com.office.mdm/.agent.AdminReceiver
```
เมื่อเป็น Device Owner แล้ว แอปจะบล็อกการถอนการติดตั้งอัตโนมัติ

---

## การ build เอง
ต้องมี Android Studio / Android SDK (compileSdk 36, JDK 17+)

```powershell
.\gradlew.bat assembleDebug      # ได้ debug APK
.\gradlew.bat assembleRelease    # ได้ release APK
```

> release build ปัจจุบันเซ็นด้วย debug key ชั่วคราว — **ก่อนใช้งานจริงให้สร้าง keystore ของบริษัทแล้วแก้ `signingConfig` ใน `app/build.gradle.kts`**

---

## โครงสร้างโค้ด
```
app/src/main/java/com/office/mdm/
├─ Proto.kt            โปรโตคอล TCP (เฟรม type/length/payload), auth, util
├─ Prefs.kt  Util.kt   เก็บค่า + ตัวช่วยสร้าง UI
├─ MainActivity.kt     เลือกบทบาท agent/admin
├─ agent/              ฝั่งเครื่องพนักงาน
│   ├─ AgentService        foreground service + TCP server + ประกาศตัวใน NSD
│   ├─ AgentSession        รับคำสั่งจาก IT (จอ/ควบคุม/ไฟล์/ล็อก)
│   ├─ ScreenCapturer      MediaProjection → JPEG สตรีม
│   ├─ RemoteInputService  Accessibility: แตะ/ปัด/พิมพ์ + กดยอมรับแชร์จออัตโนมัติ
│   ├─ WebServer           เว็บเซิร์ฟเวอร์ในตัว (HTTP/MJPEG) port 6606 ให้รีโมทผ่านเบราว์เซอร์
│   ├─ AgentSetupActivity  หน้าตั้งค่า + ขอสิทธิ์
│   └─ Small.kt            DeviceAdmin / BootReceiver / ProjectionActivity / Perms
└─ admin/              ฝั่ง IT
    ├─ AdminClient         เชื่อมต่อ + รับส่งไฟล์/เฟรม
    ├─ DeviceListActivity  ค้นหา/เลือกเครื่อง
    ├─ DeviceActivity      เมนู + ข้อมูลเครื่อง
    ├─ ScreenActivity      ดูจอ + ควบคุม
    └─ FilesActivity       จัดการไฟล์
```

## ข้อควรระวัง
เครื่องมือนี้มีไว้จัดการ **เครื่องของบริษัท** โดยฝ่าย IT ที่ได้รับมอบหมาย ควรแจ้งพนักงานตามนโยบาย/กฎหมายคุ้มครองข้อมูลส่วนบุคคล และใช้เฉพาะในเครือข่ายภายในที่ควบคุมได้
