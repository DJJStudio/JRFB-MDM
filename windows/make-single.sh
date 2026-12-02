#!/bin/sh
# รวม JRFB-MDM-Scanner.ps1 เป็นไฟล์ .bat ไฟล์เดียว (ดับเบิลคลิกรันได้เลย ไม่ต้องแตก zip)
# ใช้: sh windows/make-single.sh <ไฟล์ปลายทาง>
# หลักการ: บรรทัด "<# :" cmd มองเป็น label (ข้าม) ส่วน PowerShell มองเป็นต้นคอมเมนต์ <# ... #>
#   cmd รันแค่ส่วนหัวแล้ว exit — PowerShell อ่านทั้งไฟล์ตัวเอง ข้ามส่วนหัว (เป็นคอมเมนต์) แล้วรันสคริปต์
set -e
out="${1:-JRFB-MDM-Scanner.bat}"
dir=$(dirname "$0")
{
  printf '<# : JRFB MDM Scanner (single file)\r\n'
  printf '@echo off\r\n'
  printf 'set "JRFB_SELF=%%~f0"\r\n'
  printf 'powershell -NoProfile -ExecutionPolicy Bypass -STA -Command "iex ([IO.File]::ReadAllText($env:JRFB_SELF,[Text.Encoding]::UTF8))"\r\n'
  printf 'exit /b\r\n'
  printf '#>\r\n'
  # ตัด BOM ออก (ไม่งั้น cmd อ่านบรรทัดแรกผิด) แล้วต่อสคริปต์ทั้งไฟล์ (บังคับ CRLF)
  sed '1s/^\xEF\xBB\xBF//' "$dir/JRFB-MDM-Scanner.ps1" | sed 's/\r*$/\r/'
} > "$out"
