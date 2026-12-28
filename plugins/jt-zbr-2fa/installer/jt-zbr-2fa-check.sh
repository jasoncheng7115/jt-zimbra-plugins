#!/bin/bash
# jt-zbr-2fa-check: tells the administrator when two-factor login is not active (installed by jt-zbr-2fa-install.sh,
# started every 10 minutes by jt-zbr-2fa-check.timer). When the extension does not load, Zimbra says nothing and
# accepts passwords alone, so somebody has to ask from outside.
#   jt-zbr-2fa-check           for the timer: system log (tag jt-zbr-2fa) and one mail when the state changes
#   jt-zbr-2fa-check --print   prints the state
set -uo pipefail
STATE=/var/lib/jt-zbr-2fa/state      # the last state that was reported
FAILS=/var/lib/jt-zbr-2fa/fails      # checks in a row without an answer
[ -r /etc/jt-zbr-2fa-check.conf ] && . /etc/jt-zbr-2fa-check.conf    # HEALTH_URL, MAILTO (root's file)
: "${HEALTH_URL:=https://127.0.0.1:7071/service/extension/jt-zbr-2fa/health}" "${MAILTO:=}"

look() {
    local body code
    body=$(curl -sk --max-time 20 --max-filesize 65536 -w '\n%{http_code}' "$HEALTH_URL" 2>/dev/null)
    code=${body##*$'\n'}; body=${body%$'\n'*}
    case "$code" in
        000|502|503) now="down" ;;        # mailboxd does not answer: a restart, or the address is wrong
        200) if [[ "$body" == *'"problems":[]'* ]]; then now="ok"
             else now="problem $(printf '%s' "$body" | sed -n 's/.*"problems":\[\([^]]*\)\].*/\1/p' | tr -cd 'a-z_,')"; fi ;;
        *) now="not_active" ;;
    esac
}
look
if [ "${1:-}" = --print ]; then echo "$now"; [ "$now" = ok ]; exit; fi
if [ "$now" != ok ] && [ "$now" != down ]; then sleep 45; look; fi    # not while mailboxd is starting
install -d -o root -g root -m 0755 /var/lib/jt-zbr-2fa
last=$(head -c 200 "$STATE" 2>/dev/null || true)
if [ "$now" = down ]; then
    n=$(( $(head -c 5 "$FAILS" 2>/dev/null | tr -cd '0-9' | sed 's/^$/0/' || echo 0) + 1 ))
    [ "$n" -gt 1000 ] && n=1000
    echo "$n" > "$FAILS"
    [ "$n" -lt 4 ] && exit 0
else
    rm -f "$FAILS"
fi
[ "$now" = ok ] || logger -p auth.crit -t jt-zbr-2fa "two-factor login: $now"
[ "$now" = "$last" ] && exit 0
if [ -z "$last" ] && [ "$now" = ok ]; then echo "$now" > "$STATE"; exit 0; fi
host=$(hostname -f)
if [ "$now" = ok ]; then
    subject="jt-zbr-2fa on $host: working again"; text="Two-factor login is active again."
elif [ "$now" = not_active ]; then
    subject="jt-zbr-2fa on $host: two-factor login is NOT active"
    text="The extension is not loaded. The password alone is enough to log in. When the login page of jt-zbr-2fa is switched on, users see an error instead of a login page; until it is repaired Zimbra's own page is at /?ignoreLoginURL=1, or for everybody after: su - zimbra -c \"zmprov mcf zimbraWebClientLoginURL ''\". Look for jt-zbr-2fa in /opt/zimbra/log/mailbox.log, then install it again or restart mailboxd."
elif [ "$now" = down ]; then
    subject="jt-zbr-2fa on $host: no answer"
    text="The check got no answer from $HEALTH_URL for more than 30 minutes, so it is not known whether two-factor login is active. Is mailboxd running? Is the port in /etc/jt-zbr-2fa-check.conf right?"
else
    subject="jt-zbr-2fa on $host: ${now}"; text="Open the Administration Console: Home > Configure > jt-zbr-2fa."
fi
logger -p auth.notice -t jt-zbr-2fa "state changed: $now"
if [ -n "$MAILTO" ]; then
    printf 'To: %s\nSubject: %s\nAuto-Submitted: auto-generated\nContent-Type: text/plain; charset=us-ascii\n\n%s\n' "$MAILTO" "$subject" "$text" \
        | /opt/zimbra/common/sbin/sendmail -i -- "$MAILTO" || { logger -p auth.err -t jt-zbr-2fa "could not send the mail, next try in 10 minutes"; exit 1; }
fi
echo "$now" > "$STATE"
