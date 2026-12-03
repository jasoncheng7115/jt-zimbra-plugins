#!/bin/bash
# jt-zbr-pmg — create this Zimbra server's client key for the PMG API (run ON the Zimbra server, as root).
# The private key is generated here and never leaves this host. Afterwards copy ONLY the printed
# certificate (client.pem) to the PMG host and enroll it there:
#     jt-zbr-pmg enroll <name> client.pem
# Later renewals are automatic (the extension rotates the key 30 days before expiry).
set -euo pipefail
NAME="${1:?usage: $0 <client-name, e.g. mail.example.com>}"
D=/opt/zimbra/conf/jt-zbr-pmg
KT=/opt/zimbra/common/lib/jvm/java/bin/keytool
install -d -o zimbra -g zimbra -m 700 "$D"
[ -e "$D/client.p12" ] && mv "$D/client.p12" "$D/client.p12.replaced-$(date +%Y%m%d-%H%M%S)"
su - zimbra -s /bin/bash -c "umask 077; head -c 24 /dev/urandom | od -An -tx1 | tr -d ' \n' > $D/client.p12.pass
  $KT -genkeypair -alias jt-zbr-pmg -keyalg EC -groupname secp256r1 -sigalg SHA256withECDSA \
      -dname 'CN=$NAME, OU=jt-zbr-pmg' -validity 365 -storetype PKCS12 \
      -keystore $D/client.p12 -storepass:file $D/client.p12.pass -keypass:file $D/client.p12.pass
  $KT -exportcert -rfc -alias jt-zbr-pmg -storetype PKCS12 -keystore $D/client.p12 -storepass:file $D/client.p12.pass > $D/client.pem"
chmod 600 "$D/client.p12" "$D/client.p12.pass"; chmod 644 "$D/client.pem"
openssl x509 -in "$D/client.pem" -noout -subject -enddate -fingerprint -sha256
echo "→ copy $D/client.pem to the PMG host and run: jt-zbr-pmg enroll $NAME client.pem"
