#!/bin/bash
# jt-zbr-sso-check: tells the administrator about problems of the login through the identity provider (installed by
# jt-zbr-sso-install.sh, started every 10 minutes by jt-zbr-sso-check.timer): extension not loaded, provider down,
# certificate or clock wrong, settings of the mail domain changed.
#   jt-zbr-sso-check           for the timer: system log (tag jt-zbr-sso) and one mail when the state changes
#   jt-zbr-sso-check --print   prints the state
set -uo pipefail
STATE=/var/lib/jt-zbr-sso/state      # the last state that was reported
FAILS=/var/lib/jt-zbr-sso/fails      # checks in a row without an answer
[ -r /etc/jt-zbr-sso-check.conf ] && . /etc/jt-zbr-sso-check.conf    # HEALTH_URL, MAILTO (root's file)
: "${HEALTH_URL:=https://127.0.0.1:7071/service/extension/jt-zbr-sso/health}" "${MAILTO:=}"

look() {
    local body code
    body=$(curl -sk --max-time 20 --max-filesize 65536 -w '\n%{http_code}' "$HEALTH_URL" 2>/dev/null)
    code=${body##*$'\n'}; body=${body%$'\n'*}
    case "$code" in
        000|502|503) now="down" ;;        # mailboxd does not answer: a restart, or the address is wrong
        200) if [[ "$body" == *'"problems":[]'* ]]; then now="ok"
             else now="problem $(printf '%s' "$body" | sed -n 's/.*"problems":\[\([^]]*\)\].*/\1/p' | tr -cd 'A-Za-z0-9_,:.-' | head -c 1000)"; fi ;;
        *) now="not_active" ;;
    esac
}
look
if [ "${1:-}" = --print ]; then echo "$now"; [ "$now" = ok ]; exit; fi
if [ "$now" != ok ] && [ "$now" != down ]; then sleep 45; look; fi    # not while mailboxd is starting
install -d -o root -g root -m 0755 /var/lib/jt-zbr-sso
last=$(head -c 1100 "$STATE" 2>/dev/null || true)
if [ "$now" = down ]; then
    n=$(( $(head -c 5 "$FAILS" 2>/dev/null | tr -cd '0-9' | sed 's/^$/0/' || echo 0) + 1 ))
    [ "$n" -gt 1000 ] && n=1000
    echo "$n" > "$FAILS"
    [ "$n" -lt 4 ] && exit 0
else
    rm -f "$FAILS"
fi
[ "$now" = ok ] || logger -p auth.crit -t jt-zbr-sso "login through the identity provider: $now"
[ "$now" = "$last" ] && exit 0
if [ -z "$last" ] && [ "$now" = ok ]; then echo "$now" > "$STATE"; exit 0; fi
host=$(hostname -f)
if [ "$now" = ok ]; then
    subject="jt-zbr-sso on $host: working again"; text="The login through the identity provider works again."
elif [ "$now" = not_active ]; then
    subject="jt-zbr-sso on $host: extension not loaded"
    text="The extension is not loaded. Users of mail domains that log in through the identity provider cannot log in at all. To put back their old login: jt-zbr-sso-undo --all. Look for jt-zbr-sso in /opt/zimbra/log/mailbox.log, then install it again or restart mailboxd."
elif [ "$now" = down ]; then
    subject="jt-zbr-sso on $host: no answer"
    text="The check got no answer from $HEALTH_URL for more than 30 minutes, so it is not known whether the login works. Is mailboxd running? Is the port in /etc/jt-zbr-sso-check.conf right?"
else
    subject="jt-zbr-sso on $host: ${now:0:150}"; text="State: ${now}. Open the Administration Console: Home > Configure > jt-zbr-sso."
fi
logger -p auth.notice -t jt-zbr-sso "state changed: $now"
if [ -n "$MAILTO" ]; then
    printf 'To: %s\nSubject: %s\nAuto-Submitted: auto-generated\nContent-Type: text/plain; charset=us-ascii\n\n%s\n' "$MAILTO" "$subject" "$text" \
        | /opt/zimbra/common/sbin/sendmail -i -- "$MAILTO" || { logger -p auth.err -t jt-zbr-sso "could not send the mail, next try in 10 minutes"; exit 1; }
fi
echo "$now" > "$STATE"
