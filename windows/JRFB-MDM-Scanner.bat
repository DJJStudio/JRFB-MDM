@echo off
rem เปิดตัวสแกน JRFB MDM — ดับเบิลคลิกไฟล์นี้ได้เลย (ไม่ต้องตั้งค่าอะไร)
powershell -NoProfile -ExecutionPolicy Bypass -STA -File "%~dp0JRFB-MDM-Scanner.ps1"
