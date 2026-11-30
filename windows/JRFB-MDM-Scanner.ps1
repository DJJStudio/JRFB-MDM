# JRFB MDM - ตัวสแกนหาเครื่องในวงแลน (สำหรับ IT)
# สแกนหาเครื่องที่ลง JRFB MDM Agent ในเครือข่ายเดียวกัน แล้วกดรีโมทผ่านเบราว์เซอร์ได้ทันที
# รันด้วย: ดับเบิลคลิก JRFB-MDM-Scanner.bat  (หรือ powershell -STA -ExecutionPolicy Bypass -File JRFB-MDM-Scanner.ps1)

Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$PORT = 6606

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

# ---------- สแกนพอร์ตทั้ง subnet แบบขนาน ----------
function Scan-Subnet($prefix, $self) {
    $clients = @{}
    foreach ($i in 1..254) {
        $ip = "$prefix.$i"
        if ($ip -eq $self) { continue }
        try {
            $c = New-Object System.Net.Sockets.TcpClient
            $c.BeginConnect($ip, $PORT, $null, $null) | Out-Null
            $clients[$ip] = $c
        } catch {}
    }
    Start-Sleep -Milliseconds 800
    $found = @()
    foreach ($ip in @($clients.Keys)) {
        $c = $clients[$ip]
        if ($c.Connected) { $found += $ip }
        try { $c.Close() } catch {}
    }
    $found
}

# ---------- ยืนยันว่าเป็น JRFB MDM + ดึงชื่อเครื่อง ----------
function Probe-Device($ip) {
    $url = "http://$($ip):$PORT"
    # ลอง /ping ก่อน (เวอร์ชันใหม่): ได้ชื่อ+รุ่น
    try {
        $r = Invoke-RestMethod -Uri "$url/ping" -TimeoutSec 3
        if ($r.app -eq 'JRFB MDM') {
            return [pscustomobject]@{ Name=$r.name; Model=$r.model; Android=$r.android; IP=$ip }
        }
    } catch {}
    # เวอร์ชันเก่าไม่มี /ping — ยืนยันจากหน้า login
    try {
        $h = Invoke-WebRequest -Uri "$url/" -TimeoutSec 3 -UseBasicParsing
        if ($h.Content -match 'JRFB MDM') {
            return [pscustomobject]@{ Name='(ไม่ทราบชื่อ)'; Model='-'; Android='-'; IP=$ip }
        }
    } catch {}
    return $null
}

# ================= UI =================
$form = New-Object System.Windows.Forms.Form
$form.Text = "JRFB MDM - ค้นหาเครื่อง (IT)"
$form.Size = New-Object System.Drawing.Size(640, 560)
$form.StartPosition = "CenterScreen"
$form.BackColor = [System.Drawing.Color]::FromArgb(13,17,23)
$form.ForeColor = [System.Drawing.Color]::FromArgb(230,237,243)
$form.Font = New-Object System.Drawing.Font("Segoe UI", 10)

$title = New-Object System.Windows.Forms.Label
$title.Text = "JRFB MDM — ค้นหาเครื่องในเครือข่าย"
$title.Font = New-Object System.Drawing.Font("Segoe UI", 13, [System.Drawing.FontStyle]::Bold)
$title.Location = New-Object System.Drawing.Point(16, 12)
$title.AutoSize = $true
$form.Controls.Add($title)

$lv = New-Object System.Windows.Forms.ListView
$lv.Location = New-Object System.Drawing.Point(16, 50)
$lv.Size = New-Object System.Drawing.Size(600, 300)
$lv.View = "Details"
$lv.FullRowSelect = $true
$lv.GridLines = $true
$lv.MultiSelect = $false
$lv.BackColor = [System.Drawing.Color]::FromArgb(22,27,34)
$lv.ForeColor = [System.Drawing.Color]::FromArgb(230,237,243)
[void]$lv.Columns.Add("ชื่อเครื่อง", 180)
[void]$lv.Columns.Add("รุ่น", 180)
[void]$lv.Columns.Add("Android", 70)
[void]$lv.Columns.Add("IP", 150)
$form.Controls.Add($lv)

$status = New-Object System.Windows.Forms.Label
$status.Location = New-Object System.Drawing.Point(16, 360)
$status.Size = New-Object System.Drawing.Size(600, 20)
$status.Text = "กด ‘สแกนวงนี้’ เพื่อเริ่ม (หรือใส่ IP/subnet ปลายทางเองสำหรับข้าม VLAN)"
$status.ForeColor = [System.Drawing.Color]::FromArgb(139,148,158)
$form.Controls.Add($status)

# --- แถว 1: สแกนวงตัวเอง + รีโมท ---
$btnScan = New-Object System.Windows.Forms.Button
$btnScan.Text = "🔍 สแกนวงนี้ (อัตโนมัติ)"
$btnScan.Location = New-Object System.Drawing.Point(16, 388)
$btnScan.Size = New-Object System.Drawing.Size(190, 34)
$btnScan.FlatStyle = "Flat"
$btnScan.BackColor = [System.Drawing.Color]::FromArgb(31,111,235)
$btnScan.ForeColor = [System.Drawing.Color]::White
$form.Controls.Add($btnScan)

$btnRemote = New-Object System.Windows.Forms.Button
$btnRemote.Text = "🖥 รีโมทเครื่องที่เลือก"
$btnRemote.Location = New-Object System.Drawing.Point(216, 388)
$btnRemote.Size = New-Object System.Drawing.Size(190, 34)
$btnRemote.FlatStyle = "Flat"
$btnRemote.BackColor = [System.Drawing.Color]::FromArgb(35,134,54)
$btnRemote.ForeColor = [System.Drawing.Color]::White
$form.Controls.Add($btnRemote)

# --- แถว 2: สแกนวงอื่น (ข้าม VLAN) ---
$lblSub = New-Object System.Windows.Forms.Label
$lblSub.Text = "สแกนวงอื่น/ข้าม VLAN (เช่น 192.168.50):"
$lblSub.Location = New-Object System.Drawing.Point(16, 436)
$lblSub.AutoSize = $true
$form.Controls.Add($lblSub)

$txtSub = New-Object System.Windows.Forms.TextBox
$txtSub.Location = New-Object System.Drawing.Point(300, 432)
$txtSub.Size = New-Object System.Drawing.Size(130, 26)
$txtSub.BackColor = [System.Drawing.Color]::FromArgb(22,27,34)
$txtSub.ForeColor = [System.Drawing.Color]::FromArgb(230,237,243)
$form.Controls.Add($txtSub)

$btnScanSub = New-Object System.Windows.Forms.Button
$btnScanSub.Text = "สแกนวงนี้"
$btnScanSub.Location = New-Object System.Drawing.Point(438, 431)
$btnScanSub.Size = New-Object System.Drawing.Size(100, 28)
$btnScanSub.FlatStyle = "Flat"
$form.Controls.Add($btnScanSub)

# --- แถว 3: เปิด IP เดียวตรง ๆ (ข้าม VLAN ได้ถ้า route ถึง) ---
$lblIp = New-Object System.Windows.Forms.Label
$lblIp.Text = "รีโมท IP เดียวตรง ๆ:"
$lblIp.Location = New-Object System.Drawing.Point(16, 476)
$lblIp.AutoSize = $true
$form.Controls.Add($lblIp)

$txtIp = New-Object System.Windows.Forms.TextBox
$txtIp.Location = New-Object System.Drawing.Point(160, 472)
$txtIp.Size = New-Object System.Drawing.Size(150, 26)
$txtIp.BackColor = [System.Drawing.Color]::FromArgb(22,27,34)
$txtIp.ForeColor = [System.Drawing.Color]::FromArgb(230,237,243)
$form.Controls.Add($txtIp)

$btnOpen = New-Object System.Windows.Forms.Button
$btnOpen.Text = "เปิดเลย"
$btnOpen.Location = New-Object System.Drawing.Point(318, 471)
$btnOpen.Size = New-Object System.Drawing.Size(90, 28)
$btnOpen.FlatStyle = "Flat"
$form.Controls.Add($btnOpen)

function Open-Remote($ip) {
    if ([string]::IsNullOrWhiteSpace($ip)) { return }
    Start-Process "http://$($ip.Trim()):$PORT"
}

# สแกน 1 subnet แล้วเติมผลลงรายการ
function Run-Scan($prefix, $self) {
    $status.Text = "กำลังสแกน $prefix.0/24 ..."
    [System.Windows.Forms.Application]::DoEvents()
    $hosts = Scan-Subnet $prefix $self
    $n = 0
    foreach ($ip in $hosts) {
        $status.Text = "ตรวจสอบ $ip ..."
        [System.Windows.Forms.Application]::DoEvents()
        $dev = Probe-Device $ip
        if ($dev) {
            $it = New-Object System.Windows.Forms.ListViewItem($dev.Name)
            [void]$it.SubItems.Add($dev.Model)
            [void]$it.SubItems.Add($dev.Android)
            [void]$it.SubItems.Add($dev.IP)
            $it.Tag = $dev.IP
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
    $status.Text = "พบ $total เครื่องในวงนี้ — ดับเบิลคลิกหรือกด ‘รีโมท’ เพื่อเปิด"
    $btnScan.Enabled = $true; $btnScanSub.Enabled = $true
})

$btnScanSub.Add_Click({
    $p = $txtSub.Text.Trim().TrimEnd('.')
    if ($p -notmatch '^\d{1,3}\.\d{1,3}\.\d{1,3}$') { $status.Text = "ใส่ 3 ชุดแรกของ subnet เช่น 192.168.50"; return }
    $btnScan.Enabled = $false; $btnScanSub.Enabled = $false
    $lv.Items.Clear()
    $n = Run-Scan $p ""
    $status.Text = "พบ $n เครื่องในวง $p.0/24 (ถ้า 0 เครื่องแต่มั่นใจว่ามี ให้เช็ก routing/firewall พอร์ต $PORT ระหว่าง VLAN)"
    $btnScan.Enabled = $true; $btnScanSub.Enabled = $true
})

$btnRemote.Add_Click({
    if ($lv.SelectedItems.Count -gt 0) { Open-Remote $lv.SelectedItems[0].Tag }
    else { $status.Text = "เลือกเครื่องในรายการก่อน" }
})
$lv.Add_DoubleClick({ if ($lv.SelectedItems.Count -gt 0) { Open-Remote $lv.SelectedItems[0].Tag } })
$btnOpen.Add_Click({ Open-Remote $txtIp.Text })
$txtIp.Add_KeyDown({ if ($_.KeyCode -eq 'Enter') { Open-Remote $txtIp.Text } })
$txtSub.Add_KeyDown({ if ($_.KeyCode -eq 'Enter') { $btnScanSub.PerformClick() } })

[void]$form.ShowDialog()
