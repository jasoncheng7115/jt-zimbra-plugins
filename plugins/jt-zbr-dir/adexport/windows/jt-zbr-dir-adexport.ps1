<#
.SYNOPSIS
  jt-zbr-dir-adexport (Windows): reads the AD OU tree and people (read-only) and sends a signed snapshot
  to the Zimbra side of jt-zbr-dir (SPEC 3.1, 3.1.1).

.DESCRIPTION
  Runs as a group Managed Service Account (gMSA) from a scheduled task: AD is read with the task's own
  Kerberos identity (no stored password), over a signed and sealed LDAP session.
  The signing key is an ECDSA P-256 key in the account's CNG key store, created non-exportable on enrolment.
  Requests are signed exactly like the Linux tool (PROTOCOL.md section 2, path /service/extension/jt-zbr-dir-import).

  Windows PowerShell 5.1 (powershell.exe) only: PowerShell 7 runs the certificate pin callback without a runspace
  and has no Write-EventLog. No RSAT or ActiveDirectory module needed.
  Release copies are Authenticode-signed; run the task with -ExecutionPolicy AllSigned.

.PARAMETER Config
  Path of the JSON configuration (default: C:\ProgramData\jt-zbr-dir-adexport\adexport.json).

.PARAMETER Enroll
  One-time enrolment code from the Zimbra Administration Console. Creates the key on first use.

.PARAMETER NewKey
  With -Enroll: enrol a new signing key (after the exporter was revoked in Zimbra, which refuses the old key).
  The new key is kept only when Zimbra accepts it; the old key is then deleted.

.PARAMETER Check
  Read AD and print the counts; send nothing.

.EXAMPLE
  powershell.exe -NoProfile -ExecutionPolicy AllSigned -File jt-zbr-dir-adexport.ps1 -Enroll ABCDE-FGHJK-LMNPQ-RSTUV
.EXAMPLE
  powershell.exe -NoProfile -ExecutionPolicy AllSigned -File jt-zbr-dir-adexport.ps1 -Enroll ABCDE-FGHJK-LMNPQ-RSTUV -NewKey
#>
[CmdletBinding()]
param(
    [string]$Config = 'C:\ProgramData\jt-zbr-dir-adexport\adexport.json',
    [string]$Enroll = '',
    [switch]$NewKey,
    [switch]$Check
)

Set-StrictMode -Version 2.0
$ErrorActionPreference = 'Stop'
if ($PSVersionTable.PSEdition -eq 'Core') {
    [Console]::Error.WriteLine('jt-zbr-dir-adexport: run it with Windows PowerShell 5.1 (powershell.exe); PowerShell 7 is not supported')
    exit 1
}
$Version = '0.8.0'
$ImportPath = '/service/extension/jt-zbr-dir-import'
$KeyName = 'jt-zbr-dir-adexport'
$EventSource = 'jt-zbr-dir-adexport'

# Fixed event ids (SPEC 9.2): 1000 start, 1001 done, 1100 AD read failed, 1200 sent, 1201 refused, 1300 enrolled, 1301 enrol failed, 1900 error
function Write-JtEvent([int]$Id, [string]$Type, [string]$Message) {
    $safe = ($Message -replace '[\x00-\x1f\x7f]', ' ')
    if ($safe.Length -gt 1000) { $safe = $safe.Substring(0, 1000) }
    try {
        if ([System.Diagnostics.EventLog]::SourceExists($EventSource)) {
            Write-EventLog -LogName Application -Source $EventSource -EventId $Id -EntryType $Type -Message $safe
        }
    } catch { }   # the event log is best effort (no source registered yet, or no right to write): the line below still goes out
    Write-Output ("[{0}] {1}" -f $Id, $safe)
}

function Read-Config([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { throw "config file not found: $Path" }
    $c = Get-Content -LiteralPath $Path -Raw -Encoding UTF8 | ConvertFrom-Json
    $known = 'name', 'base_ous', 'exclude_ous', 'zimbra_url', 'zimbra_pin', 'data_dir', 'max_people', 'dc'
    foreach ($p in $c.PSObject.Properties.Name) {
        if ($known -notcontains $p) { throw "config: unknown key '$p'" }
    }
    if ($c.name -notmatch '^[A-Za-z0-9._-]{1,64}$') { throw 'config: name must be 1-64 of A-Z a-z 0-9 . _ -' }
    if ($c.zimbra_url -notmatch '^https://[A-Za-z0-9.-]+(:[0-9]{1,5})?/?$') { throw 'config: zimbra_url must be https://host[:port]' }
    $pinProp = $c.PSObject.Properties['zimbra_pin']   # (strict mode: a missing property is read this way)
    if ($pinProp -and $pinProp.Value -and ($pinProp.Value -replace ':', '').ToLowerInvariant() -notmatch '^[0-9a-f]{64}$') { throw 'config: zimbra_pin must be 64 hex digits' }
    if (-not $pinProp) { $c | Add-Member -NotePropertyName zimbra_pin -NotePropertyValue '' }
    if (-not $c.base_ous -or @($c.base_ous).Count -eq 0) { throw 'config: base_ous is required' }
    if (-not $c.PSObject.Properties['data_dir']) { $c | Add-Member -NotePropertyName data_dir -NotePropertyValue 'C:\ProgramData\jt-zbr-dir-adexport\data' }
    if (-not (Get-Member -InputObject $c -Name max_people)) { $c | Add-Member -NotePropertyName max_people -NotePropertyValue 100000 }
    if (-not (Get-Member -InputObject $c -Name exclude_ous)) { $c | Add-Member -NotePropertyName exclude_ous -NotePropertyValue @() }
    if (-not (Get-Member -InputObject $c -Name dc)) { $c | Add-Member -NotePropertyName dc -NotePropertyValue '' }
    return $c
}

# ---- keys ----

# Name of the signing key in use: the first key is $KeyName; a key made by -Enroll -NewKey is named
# $KeyName-<UTC time> and recorded in data\key.name once Zimbra accepted it.
function Get-KeyName([string]$Dir) {
    $p = Join-Path $Dir 'key.name'
    if (-not (Test-Path -LiteralPath $p)) { return $KeyName }
    $n = ([IO.File]::ReadAllText($p)).Trim()
    if ($n -notmatch ('^' + [regex]::Escape($KeyName) + '-[0-9]{14}$')) { throw "unexpected key name in $p" }
    return $n
}

function Get-JtKey([string]$Name) {
    if ([System.Security.Cryptography.CngKey]::Exists($Name)) {
        return [System.Security.Cryptography.CngKey]::Open($Name)
    }
    $p = New-Object System.Security.Cryptography.CngKeyCreationParameters
    $p.ExportPolicy = [System.Security.Cryptography.CngExportPolicies]::None   # private key can never leave this account's store
    $p.KeyUsage = [System.Security.Cryptography.CngKeyUsages]::Signing
    return [System.Security.Cryptography.CngKey]::Create([System.Security.Cryptography.CngAlgorithm]::ECDsaP256, $Name, $p)
}

# SubjectPublicKeyInfo DER of a P-256 key (fixed prefix + 04 || X || Y); .NET Framework has no exporter for it.
function Get-Spki([System.Security.Cryptography.CngKey]$Key) {
    $blob = $Key.Export([System.Security.Cryptography.CngKeyBlobFormat]::EccPublicBlob)   # magic(4) len(4) X(32) Y(32)
    if ($blob.Length -ne 72) { throw 'unexpected public key blob' }
    $prefix = [byte[]](0x30,0x59,0x30,0x13,0x06,0x07,0x2a,0x86,0x48,0xce,0x3d,0x02,0x01,0x06,0x08,0x2a,0x86,0x48,0xce,0x3d,0x03,0x01,0x07,0x03,0x42,0x00,0x04)
    $out = New-Object byte[] (27 + 64)
    [Array]::Copy($prefix, 0, $out, 0, 27)
    [Array]::Copy($blob, 8, $out, 27, 64)
    return ,$out
}

function Get-Hex([byte[]]$Bytes) { return (($Bytes | ForEach-Object { $_.ToString('x2') }) -join '') }

function Get-Sha256([byte[]]$Bytes) {
    $h = [System.Security.Cryptography.SHA256]::Create()
    try { return ,$h.ComputeHash($Bytes) } finally { $h.Dispose() }
}

function Get-IdKey([string]$Dir) {
    Add-Type -AssemblyName System.Security
    $p = Join-Path $Dir 'id.key.dpapi'
    if (-not (Test-Path -LiteralPath $p)) {
        $raw = New-Object byte[] 32
        $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
        $rng.GetBytes($raw)
        $enc = [System.Security.Cryptography.ProtectedData]::Protect($raw, $null, [System.Security.Cryptography.DataProtectionScope]::CurrentUser)
        [System.IO.File]::WriteAllBytes($p, $enc)
    }
    $enc = [System.IO.File]::ReadAllBytes($p)
    return ,[System.Security.Cryptography.ProtectedData]::Unprotect($enc, $null, [System.Security.Cryptography.DataProtectionScope]::CurrentUser)
}

function Get-HId([byte[]]$Key, [string]$Kind, [byte[]]$Value) {
    $m = New-Object System.Security.Cryptography.HMACSHA256 (, $Key)
    try {
        $pre = [System.Text.Encoding]::UTF8.GetBytes($Kind + ':')
        $all = New-Object byte[] ($pre.Length + $Value.Length)
        [Array]::Copy($pre, 0, $all, 0, $pre.Length)
        [Array]::Copy($Value, 0, $all, $pre.Length, $Value.Length)
        return (Get-Hex $m.ComputeHash($all)).Substring(0, 32)
    } finally { $m.Dispose() }
}

# ---- AD ----

function Get-Clean([object]$Value, [int]$Max) {
    if ($null -eq $Value) { return '' }
    $s = [string]$Value
    $sb = New-Object System.Text.StringBuilder
    $n = 0
    for ($i = 0; $i -lt $s.Length -and $n -lt $Max; $i++) {
        $ch = $s[$i]
        $cat = [System.Globalization.CharUnicodeInfo]::GetUnicodeCategory($ch)
        if ($cat -eq 'Control' -or $cat -eq 'Format' -or $cat -eq 'LineSeparator' -or $cat -eq 'ParagraphSeparator' -or $cat -eq 'PrivateUse' -or $cat -eq 'Surrogate') {
            continue
        }
        [void]$sb.Append($ch)
        $n++
    }
    return $sb.ToString().Trim()
}

function Get-Parent([string]$Dn) {
    for ($i = 0; $i -lt $Dn.Length; $i++) {
        if ($Dn[$i] -eq '\') { $i++; continue }
        if ($Dn[$i] -eq ',') { return $Dn.Substring($i + 1) }
    }
    return ''
}

function New-Searcher([object]$Cfg, [string]$Base, [string]$Filter, [string[]]$Attrs) {
    $path = if ($Cfg.dc) { "LDAP://$($Cfg.dc)/$Base" } else { "LDAP://$Base" }
    # Kerberos with signing and sealing: encrypted without LDAPS, and no password on the wire.
    $auth = [System.DirectoryServices.AuthenticationTypes]::Secure -bor [System.DirectoryServices.AuthenticationTypes]::Signing -bor [System.DirectoryServices.AuthenticationTypes]::Sealing
    # Path only, then the flags: PowerShell turns $null into "" for the user and password arguments of the
    # four-argument constructor, which binds with an empty name instead of this account (0x80072020).
    $root = New-Object System.DirectoryServices.DirectoryEntry($path)
    $root.AuthenticationType = $auth
    $s = New-Object System.DirectoryServices.DirectorySearcher($root)
    $s.Filter = $Filter
    $s.PageSize = 500
    $s.SearchScope = [System.DirectoryServices.SearchScope]::Subtree
    foreach ($a in $Attrs) { [void]$s.PropertiesToLoad.Add($a) }
    return $s
}

function Read-AD([object]$Cfg, [byte[]]$IdKey) {
    $attrMap = @{ 'cn' = 'cn'; 'sn' = 'sn'; 'givenname' = 'givenName'; 'displayname' = 'displayName'; 'telephonenumber' = 'telephoneNumber';
        'mobile' = 'mobile'; 'title' = 'title'; 'department' = 'department'; 'company' = 'company'; 'physicaldeliveryofficename' = 'physicalDeliveryOfficeName' }
    $exclude = @($Cfg.exclude_ous | ForEach-Object { $_.ToLowerInvariant() })
    $isExcluded = { param($dn) $n = $dn.ToLowerInvariant(); foreach ($x in $exclude) { if ($n -eq $x -or $n.EndsWith(',' + $x)) { return $true } }; return $false }
    $ous = New-Object System.Collections.ArrayList
    $people = New-Object System.Collections.ArrayList
    $ouIds = @{}
    $reasons = @{}
    foreach ($base in $Cfg.base_ous) {
        $s = New-Searcher $Cfg $base '(objectClass=organizationalUnit)' @('distinguishedName', 'ou')
        $res = @($s.FindAll() | Sort-Object { ([string]$_.Properties['distinguishedname'][0]).Length })
        foreach ($r in $res) {
            $dn = [string]$r.Properties['distinguishedname'][0]
            if (& $isExcluded $dn) { continue }
            $id = Get-HId $IdKey 'ou' ([System.Text.Encoding]::UTF8.GetBytes($dn.ToLowerInvariant()))
            $name = Get-Clean $r.Properties['ou'][0] 64
            $parent = ''
            if ($dn.ToLowerInvariant() -ne $base.ToLowerInvariant()) {
                $pk = (Get-Parent $dn).ToLowerInvariant()
                if ($ouIds.ContainsKey($pk)) { $parent = $ouIds[$pk] }
            }
            $ouIds[$dn.ToLowerInvariant()] = $id
            [void]$ous.Add([ordered]@{ id = $id; name = $name; parent = $parent })
        }
        $props = @('distinguishedName', 'objectGUID', 'mail', 'userAccountControl', 'msExchHideFromAddressLists') + @($attrMap.Keys)
        $s = New-Searcher $Cfg $base '(&(objectCategory=person)(objectClass=user))' $props
        foreach ($r in $s.FindAll()) {
            if ($people.Count -ge $Cfg.max_people) { throw "more than $($Cfg.max_people) people" }
            $p = $r.Properties
            $dn = [string]$p['distinguishedname'][0]
            $mail = if ($p['mail'].Count -gt 0) { ([string]$p['mail'][0]).Trim().ToLowerInvariant() } else { '' }
            $uac = if ($p['useraccountcontrol'].Count -gt 0) { [int64]$p['useraccountcontrol'][0] } else { 0 }
            $hidden = $p['msexchhidefromaddresslists'].Count -gt 0 -and [string]$p['msexchhidefromaddresslists'][0] -eq 'True'
            $ou = $ouIds[(Get-Parent $dn).ToLowerInvariant()]
            $reason = $null
            if (& $isExcluded $dn) { $reason = 'excluded_ou' }
            elseif ($uac -band 2) { $reason = 'disabled' }
            elseif ($hidden) { $reason = 'hidden' }
            elseif (-not $mail) { $reason = 'no_mail' }
            elseif ($mail -notmatch '^[a-z0-9._%+\-]{1,64}@[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,62}[a-z0-9])?)+$') { $reason = 'bad_mail' }
            elseif (-not $ou) { $reason = 'outside_tree' }
            if ($reason) { $reasons[$reason] = 1 + [int]$reasons[$reason]; continue }
            $guid = if ($p['objectguid'].Count -gt 0) { [byte[]]$p['objectguid'][0] } else { [System.Text.Encoding]::UTF8.GetBytes($dn.ToLowerInvariant()) }
            $attrs = [ordered]@{}
            foreach ($k in $attrMap.Keys) {
                $vals = New-Object System.Collections.ArrayList
                foreach ($v in $p[$k]) {
                    $c = Get-Clean $v 256
                    if ($c -and $vals.Count -lt 8) { [void]$vals.Add($c) }
                }
                if ($vals.Count -gt 0) { $attrs[$attrMap[$k]] = @($vals) }
            }
            [void]$people.Add([ordered]@{ id = (Get-HId $IdKey 'person' $guid); ou = $ou; mail = $mail; attrs = $attrs })
        }
    }
    return @{ ous = $ous; people = $people; reasons = $reasons }
}

# ---- sending ----

function Get-NextSeq([string]$Dir) {
    $p = Join-Path $Dir 'seq'
    $last = [int64]0
    if (Test-Path -LiteralPath $p) { [void][int64]::TryParse(([IO.File]::ReadAllText($p)).Trim(), [ref]$last) }   # (an empty file reads as "")
    $now = [int64](([DateTimeOffset]::UtcNow).ToUnixTimeMilliseconds())
    $n = [Math]::Max($last + 1, $now)
    $tmp = "$p.tmp"
    [IO.File]::WriteAllText($tmp, [string]$n)
    Move-Item -LiteralPath $tmp -Destination $p -Force   # written whole, then renamed
    return $n
}

function Send-Signed([object]$Cfg, [System.Security.Cryptography.CngKey]$Key, [string]$Kind, [object]$Payload) {
    $json = $Payload | ConvertTo-Json -Depth 8 -Compress
    $plain = (New-Object System.Text.UTF8Encoding($false)).GetBytes($json)
    $ms = New-Object System.IO.MemoryStream
    $gz = New-Object System.IO.Compression.GZipStream($ms, [System.IO.Compression.CompressionMode]::Compress)
    $gz.Write($plain, 0, $plain.Length)
    $gz.Close()
    $body = $ms.ToArray()
    $seq = Get-NextSeq $Cfg.data_dir
    $ts = [int64](([DateTimeOffset]::UtcNow).ToUnixTimeSeconds())
    $signing = "jt-zbr-dir/1`nPOST`n$ImportPath`n$Kind`n$seq`n$ts`n" + (Get-Hex (Get-Sha256 $body))
    $ecdsa = New-Object System.Security.Cryptography.ECDsaCng($Key)
    # IEEE P1363 (r||s), accepted by Zimbra next to DER
    $sig = $ecdsa.SignData([System.Text.Encoding]::UTF8.GetBytes($signing), [System.Security.Cryptography.HashAlgorithmName]::SHA256)
    $keyId = (Get-Hex (Get-Sha256 (Get-Spki $Key))).Substring(0, 16)

    $proto = [System.Net.SecurityProtocolType]::Tls12
    try { $proto = $proto -bor [System.Net.SecurityProtocolType]'Tls13' } catch { }   # older .NET without TLS 1.3: TLS 1.2 only
    [System.Net.ServicePointManager]::SecurityProtocol = $proto
    $req = [System.Net.HttpWebRequest]::Create(($Cfg.zimbra_url.TrimEnd('/')) + $ImportPath)
    $req.Method = 'POST'
    $req.AllowAutoRedirect = $false
    $req.Timeout = 300000
    $req.ContentType = 'application/json'
    $req.Headers.Add('Content-Encoding', 'gzip')
    $req.Headers.Add('X-JtDir-Proto', '1')
    $req.Headers.Add('X-JtDir-Kind', $Kind)
    $req.Headers.Add('X-JtDir-Seq', [string]$seq)
    $req.Headers.Add('X-JtDir-Time', [string]$ts)
    $req.Headers.Add('X-JtDir-Key', $keyId)
    $req.Headers.Add('X-JtDir-Sig', [Convert]::ToBase64String($sig))
    if ($Cfg.zimbra_pin) {
        $pin = ($Cfg.zimbra_pin -replace ':', '').ToLowerInvariant()
        $req.ServerCertificateValidationCallback = {
            param($sndr, $cert, $chn, $errs)   # only the certificate is used: it must match the pin exactly
            [void]$sndr; [void]$chn; [void]$errs
            if ($null -eq $cert) { return $false }
            $h = [System.Security.Cryptography.SHA256]::Create()
            $hex = (($h.ComputeHash($cert.GetRawCertData()) | ForEach-Object { $_.ToString('x2') }) -join '')
            return $hex -eq $pin
        }.GetNewClosure()
    }
    $req.ContentLength = $body.Length
    $rs = $req.GetRequestStream()
    $rs.Write($body, 0, $body.Length)
    $rs.Close()
    try {
        $resp = $req.GetResponse()
    } catch [System.Net.WebException] {
        $resp = $_.Exception.Response
        if ($null -eq $resp) { throw }
    }
    $code = [int]$resp.StatusCode
    # At most 64 KB of the reply is read: a hostile endpoint cannot make the tool hold a huge answer in memory.
    $reader = New-Object System.IO.StreamReader($resp.GetResponseStream())
    $buf = New-Object char[] 65536
    $n = 0
    while ($n -lt $buf.Length) {
        $r = $reader.Read($buf, $n, $buf.Length - $n)
        if ($r -le 0) { break }
        $n += $r
    }
    $text = New-Object string($buf, 0, $n)
    $reader.Close()
    $resp.Close()
    $obj = $null
    try { $obj = $text | ConvertFrom-Json } catch { }   # not JSON: the caller reports the status code alone
    return @{ status = $code; body = $obj }
}

# ---- permissions ----

# The configuration is not signed: only SYSTEM, Administrators and this account may own or change it (and the data
# directory), or a local user could point the export at a server of their own. Windows only.
function Test-JtAcl([string[]]$Paths) {
    if ([Environment]::OSVersion.Platform -ne 'Win32NT') { return }   # ($IsWindows does not exist in Windows PowerShell 5.1)
    $me = [System.Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $ok = @('S-1-5-18', 'S-1-5-32-544', $me)
    $write = [int64][System.Security.AccessControl.FileSystemRights]'Write, Delete, ChangePermissions, TakeOwnership, DeleteSubdirectoriesAndFiles'
    $write = $write -bor 0x10000000 -bor 0x40000000   # GENERIC_ALL, GENERIC_WRITE (inherit-only entries)
    foreach ($p in $Paths) {
        if (-not (Test-Path -LiteralPath $p)) { continue }
        if ((Get-Item -LiteralPath $p -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "unsafe permissions: $p is a link or junction" }
        $acl = Get-Acl -LiteralPath $p
        $owner = $acl.GetOwner([System.Security.Principal.SecurityIdentifier]).Value
        if ($ok -notcontains $owner) { throw "unsafe permissions: $p is owned by $owner" }
        foreach ($r in $acl.GetAccessRules($true, $true, [System.Security.Principal.SecurityIdentifier])) {
            if ($r.AccessControlType -eq 'Allow' -and (([int64][int]$r.FileSystemRights -band 0xFFFFFFFFL) -band $write) -and $ok -notcontains $r.IdentityReference.Value) {
                throw "unsafe permissions: $($r.IdentityReference.Value) may change $p"
            }
        }
    }
}

# ---- main ----

try {
    try {
        Test-JtAcl @((Split-Path -Parent $Config), $Config, $PSCommandPath)
        $cfg = Read-Config $Config
        Test-JtAcl @($cfg.data_dir)
    } catch {
        if ("$_" -like 'unsafe permissions:*') { Write-JtEvent 1002 'Error' "$_"; exit 1 }
        throw
    }
    if (-not (Test-Path -LiteralPath $cfg.data_dir)) { New-Item -ItemType Directory -Path $cfg.data_dir | Out-Null }
    try {
        # (also a directory created just now, and every file in it)
        Test-JtAcl (@($cfg.data_dir) + @(Get-ChildItem -LiteralPath $cfg.data_dir -Force | ForEach-Object { $_.FullName }))
    } catch { Write-JtEvent 1002 'Error' "$_"; exit 1 }
    if ($NewKey -and -not $Enroll) { throw '-NewKey is used together with -Enroll' }
    $curName = Get-KeyName $cfg.data_dir
    if ($Enroll) {
        if ($Enroll -notmatch '^[A-Za-z0-9-]{16,64}$') { throw 'the enrolment code has an unexpected form' }
        $name = $curName
        if ($NewKey) {
            $name = $KeyName + '-' + [DateTime]::UtcNow.ToString('yyyyMMddHHmmss')
            if ([System.Security.Cryptography.CngKey]::Exists($name)) { throw 'a key with this name exists already: run it again in a second' }
        }
        $key = Get-JtKey $name
        $payload = [ordered]@{ code = $Enroll; name = $cfg.name; host = $env:COMPUTERNAME; pubkey = [Convert]::ToBase64String((Get-Spki $key)) }
        try {
            $r = Send-Signed $cfg $key 'enroll' $payload
        } catch {
            if ($NewKey) { $key.Delete() }   # never left behind unused
            throw
        }
        if ($r.status -ne 200) {
            if ($NewKey) { $key.Delete() }
            $err = if ($r.body -and $r.body.PSObject.Properties['error']) { [string]$r.body.error } else { '' }   # strict mode
            $hint = if ($err -eq 'key_revoked') { ' (this key was revoked in Zimbra: enrol again with -NewKey)' } else { '' }
            Write-JtEvent 1301 'Error' "enrolment failed: HTTP $($r.status) $err$hint"
            exit 1
        }
        if ($NewKey) {
            $p = Join-Path $cfg.data_dir 'key.name'
            [IO.File]::WriteAllText("$p.tmp", $name)
            Move-Item -LiteralPath "$p.tmp" -Destination $p -Force   # written whole, then renamed
            if ([System.Security.Cryptography.CngKey]::Exists($curName)) { ([System.Security.Cryptography.CngKey]::Open($curName)).Delete() }
            Write-JtEvent 1300 'Information' "enrolled as $($cfg.name) with a new key (revoke the old entry in Zimbra if it is still listed)"
            exit 0
        }
        Write-JtEvent 1300 'Information' "enrolled as $($cfg.name)"
        exit 0
    }
    $key = Get-JtKey $curName
    $start = Get-Date
    Write-JtEvent 1000 'Information' "jt-zbr-dir-adexport $Version start"
    $idKey = Get-IdKey $cfg.data_dir
    try {
        $ad = Read-AD $cfg $idKey
    } catch {
        Write-JtEvent 1100 'Error' ("reading AD failed: " + $_.Exception.Message)
        exit 1
    }
    $excluded = 0
    foreach ($v in $ad.reasons.Values) { $excluded += $v }
    $summary = "read AD: $($ad.ous.Count) OUs, $($ad.people.Count) people, $excluded excluded"
    if ($Check) { Write-Output $summary; exit 0 }
    $snap = [ordered]@{ version = 1; exporter = $cfg.name; generated = [int64](([DateTimeOffset]::UtcNow).ToUnixTimeSeconds()); ous = @($ad.ous); people = @($ad.people) }
    $r = Send-Signed $cfg $key 'ad_snapshot' $snap
    $secs = [int]((Get-Date) - $start).TotalSeconds
    if ($r.status -ne 200) {
        $err = ''
        if ($r.body) {   # strict mode: read only the properties that are there
            foreach ($p in 'error', 'detail') { if ($r.body.PSObject.Properties[$p]) { $err += "$($r.body.$p) " } }
        }
        Write-JtEvent 1201 'Error' "Zimbra refused the import: HTTP $($r.status) $err ($summary)"
        exit 1
    }
    Write-JtEvent 1200 'Information' "import accepted: $($r.body.people) people, $($r.body.ous) OUs, $($r.body.rejected) rejected ($summary, ${secs}s)"
    Write-JtEvent 1001 'Information' 'done'
    exit 0
} catch {
    Write-JtEvent 1900 'Error' ("error: " + $_.Exception.Message)
    exit 1
}
