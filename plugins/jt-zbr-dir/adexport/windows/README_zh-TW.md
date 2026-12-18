# jt-zbr-dir-adexport：Windows 版安裝步驟 (已在 Windows Server 2016 實測)

這支 PowerShell 腳本定時讀取 AD 的 OU 結構與人員 (只讀)，簽章後送到 Zimbra 端的 jt-zbr-dir 擴充元件。

- 以**群組受管理服務帳戶 (gMSA)** 執行：讀 AD 用排程工作本身的 Kerberos 身分，不存任何密碼。
- 連 AD 使用 Kerberos 加上簽署與加密 (Signing、Sealing)，不需要 LDAPS，網路上也不傳密碼。
- 簽章金鑰是 ECDSA P-256，在登記時建立在 gMSA 的 CNG 金鑰存放區，標成不可匯出。
- 需求：Windows Server 2016 到 2025，Windows PowerShell 5.1 (內建的 powershell.exe；PowerShell 7 不支援)；不需要 RSAT 或 ActiveDirectory 模組。
- 連 Zimbra 使用 TLS 1.2 或 1.3 (Windows Server 2016 只有 TLS 1.2，Zimbra 預設有開)。

## 1. 建立 gMSA (網域管理員，在 DC 上執行一次)

```powershell
# 網域裡還沒有 KDS 根金鑰時才需要 (建立後要等 10 小時才生效)
# (只有一台 DC 的測試環境可以改用 Add-KdsRootKey -EffectiveTime ((Get-Date).AddHours(-10))，立即生效；正式環境不要這樣做)
Add-KdsRootKey -EffectiveImmediately
New-ADServiceAccount -Name svc-jtzbrdir -DNSHostName svc-jtzbrdir.example.com -PrincipalsAllowedToRetrieveManagedPassword "EXPORT-HOST$"
```

`EXPORT-HOST` 換成要執行匯出工具的主機。gMSA 預設就能讀一般使用者與 OU 的屬性，不需要另外授權。

## 2. 在匯出主機上安裝

先核對下載的檔案 (`SHA256SUMS` 和腳本放在同一個套件裡)：

```powershell
(Get-FileHash .\jt-zbr-dir-adexport.ps1 -Algorithm SHA256).Hash.ToLower()   # 要和 SHA256SUMS 裡同名那一行相同
Get-AuthenticodeSignature .\jt-zbr-dir-adexport.ps1 | Format-List Status, SignerCertificate
```

**腳本簽章 (AllSigned 需要)：** 第 3 節的排程工作以 `-ExecutionPolicy AllSigned` 執行，沒有有效簽章的腳本不能執行。

- 發布的腳本目前**沒有**發行者簽章 (`Status` 會是 `NotSigned`)。
- 請在核對 SHA-256 之後，用貴單位內部 CA 簽發的程式碼簽章憑證自行簽章。匯出主機要信任這張憑證的 CA，並把憑證放進「受信任的發行者」：

```powershell
$cert = Get-ChildItem Cert:\CurrentUser\My -CodeSigningCert | Where-Object Thumbprint -eq '<憑證指紋>'
Set-AuthenticodeSignature .\jt-zbr-dir-adexport.ps1 -Certificate $cert -TimestampServer '<時間戳記伺服器，可省略>'
```

- 簽章後腳本的內容就不能再修改，改過要重新簽。升級時用新版腳本重做核對與簽章。

接著安裝：

以系統管理員身分執行：

```powershell
Install-ADServiceAccount svc-jtzbrdir      # 需要 RSAT 時，可以改在 DC 上用 Test-ADServiceAccount 確認
$dir = 'C:\ProgramData\jt-zbr-dir-adexport'
# 目錄若已存在 (可能是其他人先建立的)，請先確認來源並刪除再安裝
if (Test-Path $dir) { throw "$dir 已存在" }
# 建立時就設好權限 (擁有者 Administrators，不繼承上層權限，只有 SYSTEM 與 Administrators 能寫入)，沒有空檔
$sec = New-Object System.Security.AccessControl.DirectorySecurity
$sec.SetAccessRuleProtection($true, $false)
$sec.SetOwner([System.Security.Principal.SecurityIdentifier]'S-1-5-32-544')
foreach ($sid in 'S-1-5-18', 'S-1-5-32-544') {
    $sec.AddAccessRule((New-Object System.Security.AccessControl.FileSystemAccessRule([System.Security.Principal.SecurityIdentifier]$sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow')))
}
[void][IO.Directory]::CreateDirectory($dir, $sec)
Copy-Item .\jt-zbr-dir-adexport.ps1, .\adexport.json $dir
# gMSA 對程式與設定只能讀取；只有 data 子目錄可以寫入 (金鑰與序號)
New-Item -ItemType Directory -Path "$dir\data" | Out-Null
icacls $dir /grant "EXAMPLE\svc-jtzbrdir$:(OI)(CI)RX"
icacls "$dir\data" /grant "EXAMPLE\svc-jtzbrdir$:(OI)(CI)M"
New-EventLog -LogName Application -Source jt-zbr-dir-adexport
```

`adexport.json`：

```json
{
  "name": "dc1-adexport",
  "dc": "",
  "base_ous": ["OU=Staff,DC=example,DC=com"],
  "exclude_ous": ["OU=Disabled,OU=Staff,DC=example,DC=com"],
  "zimbra_url": "https://mail.example.com:8443",
  "zimbra_pin": "",
  "data_dir": "C:\\ProgramData\\jt-zbr-dir-adexport\\data"
}
```

- `zimbra_pin`：Zimbra 使用自簽或內部 CA 憑證時，填 Zimbra 憑證的 SHA-256 指紋 (64 個十六進位字元)。
- 在 Zimbra 管理主控台的「設定」分頁，把這台主機的 IP 加入「匯出工具的位址」。

## 3. 建立排程工作

```powershell
$a = New-ScheduledTaskAction -Execute powershell.exe -Argument '-NoProfile -NonInteractive -ExecutionPolicy AllSigned -File C:\ProgramData\jt-zbr-dir-adexport\jt-zbr-dir-adexport.ps1'
$t = New-ScheduledTaskTrigger -Once -At (Get-Date) -RepetitionInterval (New-TimeSpan -Minutes 30)
$p = New-ScheduledTaskPrincipal -UserId 'EXAMPLE\svc-jtzbrdir$' -LogonType Password
$s = New-ScheduledTaskSettingsSet -ExecutionTimeLimit (New-TimeSpan -Minutes 10) -MultipleInstances IgnoreNew -StartWhenAvailable
Register-ScheduledTask -TaskName 'jt-zbr-dir-adexport' -Action $a -Trigger $t -Principal $p -Settings $s
```

- 排程由 Windows 內建的「工作排程器」執行：以 gMSA 身分每 30 分鐘執行一次，沒有結束時間；不需要有人登入。
- `-ExecutionTimeLimit 10 分鐘`：單次執行卡住時會被結束，不會延誤之後的排程 (預設是 72 小時)。
- `-StartWhenAvailable`：主機在排定時間關機時，開機後補跑一次。
- 要改週期時，修改 `-RepetitionInterval`；Zimbra 端限制兩次匯入至少間隔 5 分鐘，太密會收到 `too_soon` (事件 1201)。
- 手動立即執行一次：`Start-ScheduledTask jt-zbr-dir-adexport`；查看上次結果：`Get-ScheduledTaskInfo jt-zbr-dir-adexport`。

- `-ExecutionPolicy AllSigned`：只執行有有效 Authenticode 簽章的腳本 (第 2 節)，被改過的腳本無法執行。

## 4. 登記 (一次)

在 Zimbra 管理主控台的「AD 匯出工具」分頁按「產生登記碼」 (15 分鐘內有效、只能用一次)，然後以 gMSA 身分執行一次：

```powershell
# 例如暫時把排程工作的參數加上 -Enroll <登記碼> 執行一次，再改回來
... jt-zbr-dir-adexport.ps1 -Enroll ABCDE-FGHJK-LMNPQ-RSTUV
```

- 結果看事件檢視器 (1300 成功、1301 失敗)。
- `-Check` (只讀 AD、不送出) 也要用同樣的方式以 gMSA 身分執行：data 目錄只有 gMSA 能寫入，用管理員身分直接執行時，權限檢查會拒絕 (事件 1002)。

**撤銷後在同一台重新登記**：Zimbra 不再接受被撤銷的金鑰 (事件 1301 會顯示 `key_revoked`)。取得新的登記碼後，加上 `-NewKey` 執行一次：

```powershell
... jt-zbr-dir-adexport.ps1 -Enroll ABCDE-FGHJK-LMNPQ-RSTUV -NewKey
```

- 新金鑰只有在 Zimbra 接受後才會啟用，舊金鑰隨後刪除；登記失敗時維持原狀。
- 舊的那筆如果還沒撤銷，請在管理主控台撤銷。

## 5. 記錄

Windows 事件檢視器，應用程式記錄，來源 `jt-zbr-dir-adexport`：

| 事件編號 | 意思 |
|---|---|
| 1000、1001 | 開始、結束 |
| 1002 | 設定檔或資料目錄的權限不安全 (擁有者或可寫入的帳號不是 SYSTEM、Administrators 或執行帳號)，不會匯出 |
| 1100 | 讀取 AD 失敗 |
| 1200 | 已送出並被接受 |
| 1201 | Zimbra 拒絕 (原因在訊息內) |
| 1300、1301 | 登記成功、失敗 |
| 1900 | 其他錯誤 |
