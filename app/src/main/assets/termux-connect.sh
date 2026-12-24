# Lets ShineView show a Termux shell on its Terminal page. Usage: PORT KEY
# Runs until Ctrl+C, or half an hour without ShineView. Both sides prove that
# they know KEY before anything else, as every app can use local ports.
port=$1 key=$2
hash() { printf %s "$1" | sha256sum | cut -d' ' -f1; }
command -v script >/dev/null || pkg install -y util-linux
echo "ShineView can now show a shell. Leave this running; Ctrl+C ends it."
idle=0
while [ $idle -lt 1800 ]; do
  if { exec 3<>"/dev/tcp/127.0.0.1/$port"; } 2>/dev/null; then
    nonce=$(head -c 16 /dev/urandom | od -An -tx1 | tr -d ' \n')
    echo "$nonce" >&3
    proof= challenge=
    read -r -t 5 proof challenge <&3
    if [ "$proof" = "$(hash "$key server $nonce")" ]; then
      hash "$key client $challenge" >&3
      idle=0
      (cd ~ && TERM=xterm-256color COLORTERM=truecolor script -qfc \
        "stty cols 80 rows 24; exec ${SHELL:-bash} -l" /dev/null <&3 >&3 2>&1)
    elif [ -n "$proof" ]; then
      echo "ShineView has a new key. Connect again from its Terminal page."
      exit 1
    fi
    exec 3>&-
  fi
  idle=$((idle + 1))
  sleep 1
done
