# jt-zbr-dir-adexport：Linux 版安裝步驟 (Windows AD、Samba AD、Univention UCS)

Linux 版匯出工具 `jt-zbr-dir-adexport` 定時以 LDAPS 讀取目錄服務的 OU 結構與人員 (只讀)，簽章後送到 Zimbra 端的 jt-zbr-dir 擴充元件。

| 目錄服務 | 建議用哪一版 | `directory` | 已實測 |
|---|---|---|---|
| Windows Server AD | Windows 版 (PowerShell，見套件裡的 `README-windows_zh-TW.md`)；沒有 Windows 主機可以跑時，也可以用 Linux 版 | `ad` | Windows 版：Windows Server 2016 |
| Samba AD DC | Linux 版，裝在 DC 本機或另一台 Linux | `ad` | Samba 4 AD DC |
| Univention Corporate Server (UCS) | Linux 版 | `ucs` (UCS 本身的 OpenLDAP)；UCS 有安裝 Samba AD 元件時也可以用 `ad` | UCS 5.2-8 |

- 只讀允許清單內的欄位，不讀任何密碼、金鑰類的屬性。
- 停用、過期、沒有 email、在排除 OU 底下的帳號都不會送出。
- 以 systemd 服務加計時器執行 (預設每 30 分鐘)，服務有完整的 systemd 隔離設定 (只讀系統、看不到 /opt/zimbra、限制系統呼叫與記憶體)。

## 1. 安裝

在要執行匯出工具的 Linux 主機上，以 root 解開套件到只有 root 能寫入的目錄，然後：

```bash
bash jt-zbr-dir-install.sh --adexport
```

安裝程式會建立專用帳號 `jtzbrdirad`、程式 `/opt/jt-zbr-dir-adexport`、設定範本 `/etc/jt-zbr-dir-adexport/adexport.json` 與空白的密碼檔 `/etc/jt-zbr-dir-adexport/bind.pw` (權限 600)。

## 2. 準備唯讀帳號與憑證

### Windows Server AD

- 建立一個一般網域使用者當作唯讀帳號 (例如 `svc-jtzbrdir`)。網域使用者預設就能讀一般人員與 OU 的屬性，不需要另外授權。
- DC 要有 LDAPS 憑證 (通常由 AD CS 自動簽發)。沒有 LDAPS 時，請改用 Windows 版匯出工具 (以 Kerberos 簽署加密連線，不需要 LDAPS)。

### Samba AD DC

- 唯讀帳號：

  ```bash
  samba-tool user create svc-jtzbrdir --random-password
  samba-tool user setpassword svc-jtzbrdir      # 設定一組密碼，寫進 bind.pw
  samba-tool user setexpiry svc-jtzbrdir --noexpiry
  ```

- Samba 預設已提供 LDAPS (636)，憑證在 `/var/lib/samba/private/tls/`。自動產生的憑證是自簽的：把 `ca.pem` 複製到匯出主機並填入 `ldap_ca_file`，或填 `ldap_pin` (憑證的 SHA-256 指紋)。
- Samba 預設的 `ldap server require strong auth = yes` 允許「LDAPS 上的簡單登入」，不需要修改。

### Univention Corporate Server (UCS)

- 唯讀帳號：建立一個專用的一般使用者，只用在這裡 (例如 `jtdir-bind`，放在 `cn=users`)：

  ```bash
  udm users/user create --position "cn=users,$(ucr get ldap/base)" \
      --set username=jtdir-bind --set lastname=bind --set password='<密碼>'
  ```

  UCS 預設的權限讓登入的使用者讀得到人員的公開屬性，以及判斷停用用的 `sambaAcctFlags`、`shadowExpire`。讀不到 `sambaAcctFlags` 時 (權限被調整過)，匯出工具會停止並說明原因，不會把停用的人當成在職送出。
- LDAPS：
  - UCS 沒有安裝 Samba AD 元件時，OpenLDAP 在 636 (以及 7636)；
  - 安裝了 Samba AD 元件時，636 是 Samba AD，UCS 的 OpenLDAP 在 7636。這時可以選 `ucs` 模式連 7636，也可以選 `ad` 模式連 636。
- 憑證由 UCS 自己的 CA 簽發：把 Primary Directory Node 上的 `/etc/univention/ssl/ucsCA/CAcert.pem` 複製到匯出主機並填入 `ldap_ca_file`，或填 `ldap_pin`。
- 帳號的對應：
  - email 優先讀 `mailPrimaryAddress`，沒有時讀 `mail`；
  - 部門讀 `departmentNumber`，公司讀 `o`，辦公室讀 `roomNumber`；
  - 停用判斷：帳號被停用 (`sambaAcctFlags` 有 `D`、`krb5KDCFlags` 為 254、`shadowExpire` 為 1) 或帳號已過期 (`shadowExpire` 的日期已過)；
  - 識別碼使用 `entryUUID`，人員搬移 OU 或改名後仍是同一筆。

## 3. 設定 `/etc/jt-zbr-dir-adexport/adexport.json`

把唯讀帳號的密碼寫進 `bind.pw` (只有一行)。設定範例：

Windows Server AD 或 Samba AD：

```json
{
  "name": "dc1-adexport",
  "directory": "ad",
  "ldap_url": "ldaps://dc1.example.com:636",
  "ldap_ca_file": "/etc/jt-zbr-dir-adexport/ad-ca.pem",
  "ldap_pin": "",
  "bind_dn": "svc-jtzbrdir@example.com",
  "password_file": "/etc/jt-zbr-dir-adexport/bind.pw",
  "base_ous": ["OU=Staff,DC=example,DC=com"],
  "exclude_ous": ["OU=Disabled,OU=Staff,DC=example,DC=com"],
  "zimbra_url": "https://mail.example.com:8443",
  "zimbra_ca_file": "",
  "zimbra_pin": "",
  "data_dir": "/var/lib/jt-zbr-dir-adexport"
}
```

UCS：

```json
{
  "name": "ucs-adexport",
  "directory": "ucs",
  "ldap_url": "ldaps://ucs-primary.example.com:636",
  "ldap_ca_file": "/etc/jt-zbr-dir-adexport/ucs-ca.pem",
  "ldap_pin": "",
  "bind_dn": "uid=jtdir-bind,cn=users,dc=example,dc=com",
  "password_file": "/etc/jt-zbr-dir-adexport/bind.pw",
  "base_ous": ["ou=Staff,dc=example,dc=com", "cn=users,dc=example,dc=com"],
  "exclude_ous": ["ou=Former,ou=Staff,dc=example,dc=com"],
  "zimbra_url": "https://mail.example.com:8443",
  "zimbra_ca_file": "",
  "zimbra_pin": "",
  "data_dir": "/var/lib/jt-zbr-dir-adexport"
}
```

- `base_ous`：要匯出的根節點，可以是 OU，也可以是容器 (例如 AD 的 `CN=Users`、UCS 的 `cn=users`)；每個根節點本身就是樹狀結構的最上層。
- `exclude_ous`：底下的人員與 OU 都不送出。
- `ldap_pin`、`zimbra_pin`：使用自簽或內部 CA 憑證時，填憑證的 SHA-256 指紋 (64 個十六進位字元)，和 `*_ca_file` 擇一。
- 在 Zimbra 管理主控台的「設定」分頁，把這台主機的 IP 加入「匯出工具的位址」。

## 4. 檢查、登記、啟動排程

```bash
# 只讀目錄、不送出，確認人數與略過的原因
runuser -u jtzbrdirad -- /opt/jt-zbr-dir-adexport/bin/jt-zbr-dir-adexport check -c /etc/jt-zbr-dir-adexport/adexport.json

# 在管理主控台的「AD 匯出工具」分頁按「產生登記碼」 (15 分鐘內有效、只能用一次)，貼上後按 Enter
runuser -u jtzbrdirad -- /opt/jt-zbr-dir-adexport/bin/jt-zbr-dir-adexport enroll -c /etc/jt-zbr-dir-adexport/adexport.json

systemctl enable --now jt-zbr-dir-adexport.timer
```

- `check` 的結果類似 `read UCS: 7 OUs, 5 people, 8 excluded map[disabled:2 excluded_ou:1 no_mail:5]`。
- 在 Zimbra 被撤銷後要在同一台重新登記時，加上 `--new-key`。
- 第一次匯入或人數大幅變動時，Zimbra 端的安全閥會暫停並在管理主控台等待確認，這是正常的保護。

## 5. 記錄

`journalctl -u jt-zbr-dir-adexport`，或系統的 syslog (程式名稱 `jt-zbr-dir-adexport`)。
