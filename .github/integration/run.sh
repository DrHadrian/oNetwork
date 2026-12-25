#!/usr/bin/env bash
# Integration test on a real proxy: Velocity (our version) with the oNetwork jar, two Paper backends
# ("m4u" and "lobby") and mineflayer clients. mineflayer doesn't speak the newest Minecraft yet, so
# ViaVersion + ViaBackwards run on these two throw-away backends only (decided 2026-12-18); everything
# tested here is proxy logic, which doesn't depend on the client's version.
#
# Usage: run.sh <oNetwork jar> <work dir>
set -euo pipefail

jar=$(realpath "$1")
work=$(realpath -m "$2")
here=$(cd "$(dirname "$0")" && pwd)
VELOCITY_PREFIX="${VELOCITY_PREFIX:-4.4.1}"
PAPER_VERSION="${PAPER_VERSION:-26.3}"
UA="o-net/oNetwork-ci (https://github.com/DrHadrian/oNetwork)"

rm -rf "$work"
mkdir -p "$work"/{velocity/plugins/onetwork,m4u/plugins,lobby/plugins,client}
: > "$work/versions.txt"

fill() {
  curl -fsS --retry 3 --retry-delay 5 -H "User-Agent: $UA" "https://fill.papermc.io/v3/projects/$1"
}

# Newest build of a PaperMC project version, checked against its SHA-256.
paper_project() {
  local project=$1 version=$2 target=$3 builds url sha id
  builds=$(fill "$project/versions/$version/builds")
  id=$(jq -r 'max_by(.id) | .id' <<<"$builds")
  url=$(jq -r 'max_by(.id) | .downloads."server:default".url' <<<"$builds")
  sha=$(jq -r 'max_by(.id) | .downloads."server:default".checksums.sha256' <<<"$builds")
  curl -fsSL --retry 3 --retry-delay 5 -H "User-Agent: $UA" -o "$target" "$url"
  echo "$sha  $target" | sha256sum -c - >/dev/null
  echo "$project $version build $id" >> "$work/versions.txt"
}

# Newest Paper release of a Modrinth project for our Minecraft version (or the newest at all), SHA-512 checked.
modrinth() {
  local slug=$1 target=$2 versions file
  versions=$(curl -fsS --retry 3 -H "User-Agent: $UA" \
    "https://api.modrinth.com/v2/project/$slug/version?loaders=%5B%22paper%22%5D&game_versions=%5B%22$PAPER_VERSION%22%5D")
  if [ "$(jq length <<<"$versions")" = "0" ]; then
    versions=$(curl -fsS --retry 3 -H "User-Agent: $UA" "https://api.modrinth.com/v2/project/$slug/version?loaders=%5B%22paper%22%5D")
  fi
  file=$(jq -c '.[0] as $v | ([$v.files[] | select(.primary)][0] // $v.files[0]) + {version: $v.version_number}' <<<"$versions")
  curl -fsSL --retry 3 -H "User-Agent: $UA" -o "$target" "$(jq -r .url <<<"$file")"
  echo "$(jq -r .hashes.sha512 <<<"$file")  $target" | sha512sum -c - >/dev/null
  echo "$slug $(jq -r .version <<<"$file")" >> "$work/versions.txt"
}

velocity_version=$(fill velocity | jq -r --arg p "$VELOCITY_PREFIX" '[.versions[][]] | map(select(startswith($p))) | first // empty')
[ -n "$velocity_version" ] || { echo "no Velocity version starting with $VELOCITY_PREFIX"; exit 1; }
paper_project velocity "$velocity_version" "$work/velocity/velocity.jar"
paper_project paper "$PAPER_VERSION" "$work/m4u/paper.jar"
cp "$work/m4u/paper.jar" "$work/lobby/paper.jar"
for server in m4u lobby; do
  modrinth viaversion "$work/$server/plugins/ViaVersion.jar"
  modrinth viabackwards "$work/$server/plugins/ViaBackwards.jar"
done
# The test-only bridge (bridge/TestBridge.java) on m4u only; the lobby has none (kick texts alone).
# It is compiled against the libraries Paperclip unpacks, so the build needs no extra repository.
(cd "$work/m4u" && java -Dpaperclip.patchonly=true -jar paper.jar > patch.log 2>&1) || { cat "$work/m4u/patch.log"; exit 1; }
paper_cp=$(find "$work/m4u/libraries" "$work/m4u/versions" -name '*.jar' | tr '\n' ':')
mkdir -p "$work/bridge-build"
javac -proc:none -d "$work/bridge-build" -cp "$paper_cp" "$here/bridge/TestBridge.java"
cp "$here/bridge/plugin.yml" "$work/bridge-build/"
(cd "$work/bridge-build" && jar cf "$work/m4u/plugins/oNetworkTestBridge.jar" .)
sort -u "$work/versions.txt" -o "$work/versions.txt"
cat "$work/versions.txt"

secret=$(head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 40)
# The bridge secret (proxy and m4u's test bridge) and a key for the fake Pelican panel in client.mjs.
export ONETWORK_BRIDGE_SECRET="$(head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 40)"
export ONETWORK_PELICAN_API_KEY="itest-key"
PELICAN_PORT=38999

# Velocity: the o-net egg's velocity.toml, offline mode for the test clients.
cp "$jar" "$work/velocity/plugins/"
printf '%s' "$secret" > "$work/velocity/forwarding.secret"
cat > "$work/velocity/velocity.toml" <<TOML
config-version = "2.9"
bind = "127.0.0.1:25577"
motd = "oNetwork integration test"
show-max-players = 100
online-mode = false
force-key-authentication = false
prevent-client-proxy-connections = false
player-info-forwarding-mode = "MODERN"
forwarding-secret-file = "forwarding.secret"
announce-forge = false
kick-existing-players = false
sample-players-in-ping = false
enable-player-address-logging = true

[servers]
m4u = "127.0.0.1:30001"
lobby = "127.0.0.1:30002"
try = ["lobby"]

[forced-hosts]

[advanced]
compression-threshold = 256
login-ratelimit = 0
haproxy-protocol = false
failover-on-unexpected-server-disconnect = true
log-player-connections = true
accepts-transfers = false

[query]
enabled = false
TOML
# oNetwork's own default config, with fast pings so the test doesn't wait.
# The groups as on o-net. The backends run ViaVersion for the older test clients, so they need an
# explicit version list ("auto" would only take the servers' own 26.3).
unzip -p "$jar" config.yml | sed 's/^  interval: 5s$/  interval: 1s/' \
  | sed 's/^groups: {}$/groups:\n  m4u:\n    role: game\n    display-name: M4U\n    servers: [m4u]\n    versions: [26.1-26.3]\n  lobby:\n    role: hub\n    display-name: Lobby\n    servers: [lobby]\n    versions: [26.1-26.3]/' \
  > "$work/velocity/plugins/onetwork/config.yml"
grep -q '^  interval: 1s$' "$work/velocity/plugins/onetwork/config.yml"
grep -q '^    display-name: M4U$' "$work/velocity/plugins/onetwork/config.yml"
# Pelican: the fake panel in client.mjs (http on localhost is allowed for tests).
sed -i -e '/^pelican:$/,/^  enabled: false$/ s/^  enabled: false$/  enabled: true/' \
  -e "s|^  panel-url: \"\"$|  panel-url: http://127.0.0.1:$PELICAN_PORT|" \
  -e 's/^  servers: {}$/  servers:\n    m4u: 00000000-0000-4000-8000-000000000001\n    lobby: 00000000-0000-4000-8000-000000000002/' \
  -e 's/^  poll-interval: 5s$/  poll-interval: 2s/' \
  "$work/velocity/plugins/onetwork/config.yml"
grep -q '^    m4u: 00000000-0000-4000-8000-000000000001$' "$work/velocity/plugins/onetwork/config.yml"

# Paper backends behind modern forwarding; m4u is creative, the lobby adventure, so the client can tell them apart.
backend() {
  local name=$1 port=$2 mode=$3
  echo "eula=true" > "$work/$name/eula.txt"
  cat > "$work/$name/server.properties" <<PROPS
server-port=$port
server-ip=127.0.0.1
online-mode=false
enforce-secure-profile=false
gamemode=$mode
force-gamemode=true
level-type=minecraft\:flat
generate-structures=false
view-distance=3
simulation-distance=3
spawn-protection=0
max-players=50
white-list=false
enforce-whitelist=false
motd=$name
PROPS
  mkdir -p "$work/$name/config"
  cat > "$work/$name/config/paper-global.yml" <<YAML
proxies:
  velocity:
    enabled: true
    online-mode: false
    secret: '$secret'
YAML
}
backend m4u 30001 creative
backend lobby 30002 adventure

# Each server reads console commands from cmd.txt (the client appends to it).
start() {
  local name=$1; shift
  : > "$work/$name/cmd.txt"
  # exec: the background job becomes java itself, so the pid file holds the server's own pid (the
  # watcher and client.mjs check it; matching command lines with pgrep also matched the checking shell).
  (cd "$work/$name" && exec java -Ditest.server="$name" "$@" < <(exec tail -n +1 -f cmd.txt) > server.log 2>&1) &
  echo $! > "$work/$name/pid"
}
wait_for() {
  local file=$1 pattern=$2 seconds=$3
  for _ in $(seq 1 "$seconds"); do
    if grep -qE "$pattern" "$file" 2>/dev/null; then return 0; fi
    sleep 1
  done
  echo "timeout waiting for '$pattern' in $file"; tail -n 50 "$file" || true
  return 1
}

start m4u -Xms512M -Xmx1G -jar paper.jar --nogui
start lobby -Xms512M -Xmx1G -jar paper.jar --nogui
wait_for "$work/m4u/server.log" 'Done \(' 300
wait_for "$work/lobby/server.log" 'Done \(' 300
start velocity -Xms256M -Xmx512M -jar velocity.jar
wait_for "$work/velocity/server.log" 'Done \(' 120

# The fake Pelican (client.mjs) leaves restart.flag (power restart) or start.flag (power start): start m4u
# again once it is down, as Wings would. Without a flag (a plain "stop"), m4u stays down. Like Wings' stop
# timeout, a server still running 90 s after a restart was asked for is killed.
# Every command here must not fail: under set -e a failing one ends this loop silently (the first version
# died on "ls server-before-start-*.log" with no such file, so m4u never came back after a restart).
(
  flagged=0
  while true; do
    pid=$(cat "$work/m4u/pid" 2>/dev/null || echo 0)
    if [ -f "$work/m4u/restart.flag" ] || [ -f "$work/m4u/start.flag" ]; then
      if kill -0 "$pid" 2>/dev/null; then
        flagged=$((flagged + 1))
        if [ "$flagged" -ge 90 ] && [ -f "$work/m4u/restart.flag" ]; then
          echo "watcher: m4u still running 90 s after the restart request, killing it"
          kill -9 "$pid" 2>/dev/null || true
        fi
      else
        flagged=0
        rm -f "$work/m4u/restart.flag" "$work/m4u/start.flag"
        n=$(find "$work/m4u" -maxdepth 1 -name 'server-before-start-*.log' | wc -l)
        cp "$work/m4u/server.log" "$work/m4u/server-before-start-$n.log" || true
        echo "watcher: starting m4u again (start $((n + 1)))"
        start m4u -Xms512M -Xmx1G -jar paper.jar --nogui
        sleep 5
      fi
    else
      flagged=0
    fi
    sleep 1
  done
) &
watcher=$!

cd "$here"
npm install --no-audit --no-fund --silent mineflayer@4 > "$work/client/npm.log" 2>&1
status=0
WORK="$work" PELICAN_PORT="$PELICAN_PORT" node client.mjs 2>&1 | tee "$work/client/client.log" || status=$?
kill "$watcher" 2>/dev/null || true

for name in velocity m4u lobby; do echo "end" >> "$work/$name/cmd.txt"; echo "stop" >> "$work/$name/cmd.txt"; done
sleep 10
pkill -f 'tail -n \+1 -f cmd.txt' || true
pkill -f 'paper.jar' || true
pkill -f 'velocity.jar' || true
exit $status
