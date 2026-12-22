#!/bin/bash
# Draws a QR code that adds one account to Mailbox, so nothing has to be typed on the phone.
#
#   tools/account-code.sh
#
# It asks for the provider, the address and an app password, and draws the code in this terminal.
# It writes nothing to disk and sends nothing anywhere. The app password is read with a hidden
# prompt and is handed to qrencode on standard input, so it is never in a process list or in the
# shell's history. The code on the screen holds the password: clear the terminal when done.
#
# Payload, one line: mailbox-account:1?p=<gmail|icloud>&u=<address>&s=<app password>
# with the two values percent-encoded. Mailbox accepts at most 512 characters.

set -u
# Whatever the caller's shell had switched on: no tracing, and nothing below is exported to qrencode.
set +x +a
unset provider address password payload
LC_ALL=C
export LC_ALL

fail() {
  echo "$1" >&2
  exit 1
}

# Every byte except letters, digits and - . _ ~ becomes %XX.
percent_encode() {
  local text=$1 out='' c i hex
  for ((i = 0; i < ${#text}; i++)); do
    c=${text:i:1}
    case $c in
      [A-Za-z0-9._~-]) out+=$c ;;
      *)
        printf -v hex '%%%02X' "'$c"
        out+=$hex
        ;;
    esac
  done
  printf '%s' "$out"
}

command -v qrencode >/dev/null 2>&1 || fail "This script needs qrencode to draw the code. Install it with: brew install qrencode"

printf 'Provider (gmail or icloud): '
read -r provider || fail "Stopped. Nothing was drawn."
case $provider in
  gmail | icloud) ;;
  *) fail "The provider must be gmail or icloud." ;;
esac

printf 'Address: '
read -r address || fail "Stopped. Nothing was drawn."
case $address in
  *[!\!-~]*) fail "The address has a space or a character outside plain ASCII." ;;
  ?*@?*) ;;
  *) fail "That is not an email address." ;;
esac

printf 'App password (hidden): '
IFS= read -rs password || { echo; fail "Stopped. Nothing was drawn."; }
echo
password=${password//[[:space:]]/}
# A space copied from a web page can be U+00A0, which is these two bytes.
password=${password//$'\xc2\xa0'/}
[ -n "$password" ] || fail "The app password is empty."
case $password in
  *[!\!-~]*) fail "The app password has a character outside plain ASCII." ;;
esac

payload="mailbox-account:1?p=$provider&u=$(percent_encode "$address")&s=$(percent_encode "$password")"
unset password
[ ${#payload} -le 512 ] || fail "That is too long for an account code. Type the account on the phone instead."

printf '%s' "$payload" | qrencode -t ANSIUTF8 -o - || fail "qrencode could not draw the code."
unset payload

echo "In Mailbox: Accounts, Add account, SCAN A CODE."
echo "This code holds your app password. Once it is scanned, clear the terminal: press Command-K, or run: clear"
