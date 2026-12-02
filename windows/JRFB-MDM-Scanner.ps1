# JRFB MDM - ตัวสแกนหาเครื่องในวงแลน (สำหรับ IT)
# สแกนหาเครื่อง JRFB MDM (พอร์ต 6606) และเครื่อง Keyence (พอร์ต 8080) ในเครือข่าย
# แล้วกดเปิด remote ผ่านเบราว์เซอร์ได้ทันที จากคอนโซลเดียว
# รันด้วย: ดับเบิลคลิก JRFB-MDM-Scanner.bat

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$PORT  = 6606   # JRFB MDM (เว็บรีโมท)
$KPORT = 8080   # Keyence remote

# ---------- หา subnet /24 ของการ์ดเน็ตที่ใช้งานอยู่ ----------
function Get-LocalSubnets {
    $list = @()
    foreach ($ni in [System.Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
        if ($ni.OperationalStatus -ne 'Up') { continue }
        if ($ni.NetworkInterfaceType -eq 'Loopback') { continue }
        foreach ($ua in $ni.GetIPProperties().UnicastAddresses) {
            if ($ua.Address.AddressFamily -ne 'InterNetwork') { continue }
            $ip = $ua.Address.ToString()
            if ($ip -like '169.254.*' -or $ip -eq '127.0.0.1') { continue }
            $p = $ip.Split('.')
            $list += [pscustomobject]@{ Prefix = "$($p[0]).$($p[1]).$($p[2])"; Self = $ip }
        }
    }
    $list | Sort-Object Prefix -Unique
}

# ---------- สแกนพอร์ต 6606+8080 ทั้ง subnet แบบขนาน ----------
# คืนค่า hashtable: ip -> รายการพอร์ตที่เปิด
function Scan-Subnet($prefix, $self) {
    $clients = @()
    foreach ($i in 1..254) {
        $ip = "$prefix.$i"
        if ($ip -eq $self) { continue }
        foreach ($p in @($PORT, $KPORT)) {
            try {
                $c = New-Object System.Net.Sockets.TcpClient
                $c.BeginConnect($ip, $p, $null, $null) | Out-Null
                $clients += [pscustomobject]@{ IP = $ip; Port = $p; C = $c }
            } catch {}
        }
    }
    Start-Sleep -Milliseconds 900
    $res = @{}
    foreach ($x in $clients) {
        if ($x.C.Connected) {
            if (-not $res.ContainsKey($x.IP)) { $res[$x.IP] = @() }
            $res[$x.IP] += $x.Port
        }
        try { $x.C.Close() } catch {}
    }
    $res
}

# ---------- ระบุชนิดเครื่อง + ดึงชื่อ ----------
function Probe-Device($ip, $ports) {
    if ($ports -contains $PORT) {
        # JRFB MDM: ลอง /ping ก่อน (ได้ชื่อ+รุ่น)
        try {
            $r = Invoke-RestMethod -Uri "http://$($ip):$PORT/ping" -TimeoutSec 3
            if ($r.app -eq 'JRFB MDM') {
                return [pscustomobject]@{ Name=$r.name; Type='JRFB MDM'; Model=$r.model; Android=$r.android; IP=$ip; Url="http://$($ip):$PORT" }
            }
        } catch {}
        try {
            $h = Invoke-WebRequest -Uri "http://$($ip):$PORT/" -TimeoutSec 3 -UseBasicParsing
            if ($h.Content -match 'JRFB MDM') {
                return [pscustomobject]@{ Name='(JRFB MDM)'; Type='JRFB MDM'; Model='-'; Android='-'; IP=$ip; Url="http://$($ip):$PORT" }
            }
        } catch {}
    }
    if ($ports -contains $KPORT) {
        # Keyence: มีพอร์ต 8080 เปิด — อ่านชื่อ/รุ่น/ซีเรียลจาก /api/info (ไม่ต้องล็อกอิน)
        $name = 'เครื่อง Keyence'; $model = '-'
        try {
            $k = Invoke-RestMethod -Uri "http://$($ip):$KPORT/api/info" -TimeoutSec 3
            if ($k.name) {
                $name = $k.name
                # ชื่อยังเป็นค่าโรงงาน (= รุ่น) → ต่อท้าย 4 ตัวท้ายของซีเรียลให้แยกเครื่องได้
                if ($k.serial -and $k.name -eq $k.model) { $name = "$($k.name) #$($k.serial.Substring([Math]::Max(0, $k.serial.Length - 4)))" }
            }
            if ($k.model) { $model = $k.model }
        } catch {}
        return [pscustomobject]@{ Name=$name; Type='Keyence (8080)'; Model=$model; Android='-'; IP=$ip; Url="http://$($ip):$KPORT" }
    }
    return $null
}

# ================= UI =================
$form = New-Object System.Windows.Forms.Form
$form.Text = "JRFB MDM - ค้นหาเครื่อง (IT) — JRFB + Keyence"
$form.Size = New-Object System.Drawing.Size(680, 560)
$form.StartPosition = "CenterScreen"
$form.BackColor = [System.Drawing.Color]::FromArgb(13,17,23)
$form.ForeColor = [System.Drawing.Color]::FromArgb(230,237,243)
$form.Font = New-Object System.Drawing.Font("Segoe UI", 10)

$title = New-Object System.Windows.Forms.Label
$title.Text = "JRFB MDM — ค้นหาเครื่องในเครือข่าย (JRFB MDM + Keyence)"
$title.Font = New-Object System.Drawing.Font("Segoe UI", 12, [System.Drawing.FontStyle]::Bold)
$title.Location = New-Object System.Drawing.Point(16, 12)
$title.AutoSize = $true
$form.Controls.Add($title)

$lv = New-Object System.Windows.Forms.ListView
$lv.Location = New-Object System.Drawing.Point(16, 46)
$lv.Size = New-Object System.Drawing.Size(640, 300)
$lv.View = "Details"
$lv.FullRowSelect = $true
$lv.GridLines = $true
$lv.MultiSelect = $false
$lv.BackColor = [System.Drawing.Color]::FromArgb(22,27,34)
$lv.ForeColor = [System.Drawing.Color]::FromArgb(230,237,243)
[void]$lv.Columns.Add("ชื่อเครื่อง", 170)
[void]$lv.Columns.Add("ประเภท", 110)
[void]$lv.Columns.Add("รุ่น", 160)
[void]$lv.Columns.Add("Android", 60)
[void]$lv.Columns.Add("IP", 130)
$form.Controls.Add($lv)

$status = New-Object System.Windows.Forms.Label
$status.Location = New-Object System.Drawing.Point(16, 356)
$status.Size = New-Object System.Drawing.Size(640, 20)
$status.Text = "กด ‘สแกนวงนี้’ เพื่อเริ่ม (เจอทั้ง JRFB MDM:6606 และ Keyence:8080)"
$status.ForeColor = [System.Drawing.Color]::FromArgb(139,148,158)
$form.Controls.Add($status)

# --- แถว 1 ---
$btnScan = New-Object System.Windows.Forms.Button
$btnScan.Text = "🔍 สแกนวงนี้ (อัตโนมัติ)"
$btnScan.Location = New-Object System.Drawing.Point(16, 384)
$btnScan.Size = New-Object System.Drawing.Size(200, 34)
$btnScan.FlatStyle = "Flat"
$btnScan.BackColor = [System.Drawing.Color]::FromArgb(31,111,235)
$btnScan.ForeColor = [System.Drawing.Color]::White
$form.Controls.Add($btnScan)

$btnRemote = New-Object System.Windows.Forms.Button
$btnRemote.Text = "🖥 รีโมทเครื่องที่เลือก"
$btnRemote.Location = New-Object System.Drawing.Point(226, 384)
$btnRemote.Size = New-Object System.Drawing.Size(200, 34)
$btnRemote.FlatStyle = "Flat"
$btnRemote.BackColor = [System.Drawing.Color]::FromArgb(35,134,54)
$btnRemote.ForeColor = [System.Drawing.Color]::White
$form.Controls.Add($btnRemote)

# --- แถว 2: เลือกวง/ข้าม VLAN (dropdown — ไม่ต้องพิมพ์) ---
$lblSub = New-Object System.Windows.Forms.Label
$lblSub.Text = "เลือกวง หรือพิมพ์วงอื่นเอง:"
$lblSub.Location = New-Object System.Drawing.Point(16, 432)
$lblSub.AutoSize = $true
$form.Controls.Add($lblSub)

$cboSub = New-Object System.Windows.Forms.ComboBox
$cboSub.DropDownStyle = 'DropDown'   # เลือกจากรายการ หรือจะพิมพ์เพิ่มเองก็ได้
$cboSub.Location = New-Object System.Drawing.Point(300, 428)
$cboSub.Size = New-Object System.Drawing.Size(130, 26)
$cboSub.DropDownWidth = 200
$cboSub.BackColor = [System.Drawing.Color]::FromArgb(22,27,34)
$cboSub.ForeColor = [System.Drawing.Color]::FromArgb(230,237,243)
$cboSub.FlatStyle = "Flat"
$form.Controls.Add($cboSub)

# เติมรายการวงให้เลือก: เอาแค่ 2 วงประจำบริษัท (ค่าเริ่มต้น 192.168.101)
function Fill-SubnetList {
    $cboSub.Items.Clear()
    [void]$cboSub.Items.Add('192.168.100')
    [void]$cboSub.Items.Add('192.168.101')
    $cboSub.Text = '192.168.101'   # เริ่มต้นที่วงหลัก
}
Fill-SubnetList

$btnScanSub = New-Object System.Windows.Forms.Button
$btnScanSub.Text = "สแกนวงนี้"
$btnScanSub.Location = New-Object System.Drawing.Point(438, 427)
$btnScanSub.Size = New-Object System.Drawing.Size(100, 28)
$btnScanSub.FlatStyle = "Flat"
$form.Controls.Add($btnScanSub)

# --- แถว 3: เปิด IP เดียวตรง ๆ (เลือกชนิด) ---
$lblIp = New-Object System.Windows.Forms.Label
$lblIp.Text = "รีโมท IP เดียวตรง ๆ:"
$lblIp.Location = New-Object System.Drawing.Point(16, 472)
$lblIp.AutoSize = $true
$form.Controls.Add($lblIp)

$txtIp = New-Object System.Windows.Forms.TextBox
$txtIp.Location = New-Object System.Drawing.Point(160, 468)
$txtIp.Size = New-Object System.Drawing.Size(140, 26)
$txtIp.BackColor = [System.Drawing.Color]::FromArgb(22,27,34)
$txtIp.ForeColor = [System.Drawing.Color]::FromArgb(230,237,243)
$form.Controls.Add($txtIp)

$btnJ = New-Object System.Windows.Forms.Button
$btnJ.Text = "JRFB (6606)"
$btnJ.Location = New-Object System.Drawing.Point(308, 467)
$btnJ.Size = New-Object System.Drawing.Size(110, 28)
$btnJ.FlatStyle = "Flat"
$form.Controls.Add($btnJ)

$btnK = New-Object System.Windows.Forms.Button
$btnK.Text = "Keyence (8080)"
$btnK.Location = New-Object System.Drawing.Point(424, 467)
$btnK.Size = New-Object System.Drawing.Size(130, 28)
$btnK.FlatStyle = "Flat"
$form.Controls.Add($btnK)

function Open-Url($url) {
    if ([string]::IsNullOrWhiteSpace($url)) { return }
    Start-Process $url
}
function Open-Ip($ip, $port) {
    $ip = $ip.Trim()
    if ($ip) { Start-Process "http://$($ip):$port" }
}

# สแกน 1 subnet แล้วเติมผลลงรายการ
function Run-Scan($prefix, $self) {
    $status.Text = "กำลังสแกน $prefix.0/24 (6606 + 8080)..."
    [System.Windows.Forms.Application]::DoEvents()
    $map = Scan-Subnet $prefix $self
    $n = 0
    foreach ($ip in @($map.Keys)) {
        $status.Text = "ตรวจสอบ $ip ..."
        [System.Windows.Forms.Application]::DoEvents()
        $dev = Probe-Device $ip $map[$ip]
        if ($dev) {
            $it = New-Object System.Windows.Forms.ListViewItem($dev.Name)
            [void]$it.SubItems.Add($dev.Type)
            [void]$it.SubItems.Add($dev.Model)
            [void]$it.SubItems.Add($dev.Android)
            [void]$it.SubItems.Add($dev.IP)
            if ($dev.Type -like 'Keyence*') { $it.ForeColor = [System.Drawing.Color]::FromArgb(210,168,255) }
            $it.Tag = $dev.Url
            [void]$lv.Items.Add($it)
            $n++
        }
    }
    return $n
}

$btnScan.Add_Click({
    $btnScan.Enabled = $false; $btnScanSub.Enabled = $false
    $lv.Items.Clear()
    $subnets = Get-LocalSubnets
    if (-not $subnets) { $status.Text = "ไม่พบการ์ดเครือข่ายที่ใช้งานอยู่"; $btnScan.Enabled = $true; $btnScanSub.Enabled = $true; return }
    $total = 0
    foreach ($sn in $subnets) { $total += (Run-Scan $sn.Prefix $sn.Self) }
    $status.Text = "พบ $total เครื่องในวงนี้ (JRFB MDM + Keyence) — ดับเบิลคลิกหรือกด ‘รีโมท’"
    $btnScan.Enabled = $true; $btnScanSub.Enabled = $true
})

$btnScanSub.Add_Click({
    $p = $cboSub.Text.Trim().TrimEnd('.')
    if ($p -notmatch '^\d{1,3}\.\d{1,3}\.\d{1,3}$') { $status.Text = "เลือกวงจากรายการ หรือพิมพ์ 3 ชุดแรก เช่น 192.168.101"; return }
    $btnScan.Enabled = $false; $btnScanSub.Enabled = $false
    $lv.Items.Clear()
    $n = Run-Scan $p ""
    $status.Text = "พบ $n เครื่องในวง $p.0/24 (ถ้า 0 แต่มั่นใจว่ามี ให้เช็ก routing/firewall พอร์ต 6606/8080 ระหว่าง VLAN)"
    $btnScan.Enabled = $true; $btnScanSub.Enabled = $true
})

$btnRemote.Add_Click({
    if ($lv.SelectedItems.Count -gt 0) { Open-Url $lv.SelectedItems[0].Tag }
    else { $status.Text = "เลือกเครื่องในรายการก่อน" }
})
$lv.Add_DoubleClick({ if ($lv.SelectedItems.Count -gt 0) { Open-Url $lv.SelectedItems[0].Tag } })
$btnJ.Add_Click({ Open-Ip $txtIp.Text $PORT })
$btnK.Add_Click({ Open-Ip $txtIp.Text $KPORT })
$cboSub.Add_KeyDown({ if ($_.KeyCode -eq 'Enter') { $btnScanSub.PerformClick() } })

[void]$form.ShowDialog()
