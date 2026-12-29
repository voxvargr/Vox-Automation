#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
native_dir="$PWD"
repo_dir="$(dirname "$native_dir")"
task_tools="$repo_dir/.tools"
mkdir -p "$task_tools" build
if [[ "$(uname -s)" != Linux || "$(uname -m)" != x86_64 ]]; then
  echo 'This pinned bootstrap supports Linux x86_64; Windows uses build.ps1.' >&2
  exit 1
fi
go_root="$task_tools/go1.27.4-linux/go"
if [[ ! -x "$go_root/bin/go" ]]; then
  archive="$task_tools/go1.27.4.linux-amd64.tar.gz"
  [[ -f "$archive" ]] || curl --fail --location https://go.dev/dl/go1.27.4.linux-amd64.tar.gz --output "$archive"
  echo "7226736c2339719cda28fbf3a54d71aa63bcefe376e98cef00034268dab24840  $archive" | sha256sum --check
  mkdir -p "$task_tools/go1.27.4-linux"
  tar -xzf "$archive" -C "$task_tools/go1.27.4-linux"
fi
export GOROOT="$go_root" GOTOOLCHAIN=local
export GOPATH="$task_tools/gopath" GOMODCACHE="$task_tools/gomod" GOCACHE="$task_tools/gocache-linux" GOBIN="$task_tools/bin-linux"
export PATH="$GOROOT/bin:$GOBIN:$PATH"
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
[[ -d "$ANDROID_NDK_HOME" ]] || { echo 'Install NDK 28.2.13676358' >&2; exit 1; }
grep -Eq '^Pkg\.Revision[[:space:]]*=[[:space:]]*28\.2\.13676358[[:space:]]*$' "$ANDROID_NDK_HOME/source.properties" || { echo 'ANDROID_NDK_HOME must point to NDK 28.2.13676358' >&2; exit 1; }
mkdir -p "$GOBIN" upstream/tailscale
metadata="$(go mod download -json tailscale.com@v1.104.7)"
upstream_dir="$(printf '%s' "$metadata" | python3 -c 'import json,sys;d=json.load(sys.stdin);assert not d.get("Error"),d;print(d["Dir"])')"
upstream_sum="$(printf '%s' "$metadata" | python3 -c 'import json,sys;print(json.load(sys.stdin)["Sum"])')"
python3 prepare_upstream.py "$upstream_dir" v1.104.7 "$upstream_sum"
for file in feature/taildrop/{ext,peerapi,send,fileops_fs}.go; do cp "$upstream_dir/$file" "upstream/tailscale/$file"; chmod u+w "upstream/tailscale/$file"; done
python3 patches/apply.py
go mod tidy
go test -tags ts_omit_logtail ./...
go test -tags ts_omit_logtail tailscale.com/feature/taildrop -run Vox
go install golang.org/x/mobile/cmd/gomobile
go install golang.org/x/mobile/cmd/gobind
# init installs gobind@latest; binding needs no OpenAL initialization.
mkdir -p "$GOPATH/pkg/gomobile"
python3 verify_mobile_tools.py
gomobile bind -target android/arm,android/arm64,android/386,android/amd64 -androidapi 26 -tags ts_omit_logtail -ldflags '-linkmode=external -extldflags=-Wl,-z,max-page-size=16384' -o build/voxnet.aar ./voxbridge
python3 notices.py
python3 verify_aar.py
echo "Native AAR: $native_dir/build/voxnet.aar"
