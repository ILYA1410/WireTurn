#!/usr/bin/env bash
set -euo pipefail

output=${1:?Usage: bash build-qwdtt.sh /absolute/path/to/wdtt-server}
[[ "$output" = /* && ! -e "$output" ]] || {
    echo "Choose an absolute output path that does not yet exist" >&2
    exit 1
}

case "$(uname -m)" in
    x86_64)
        arch=amd64
        go_sha=42d158b4d8f7b61ac0a830567c940a86098fb7aac52e467a5ebec03ef5cc2f8d
        ;;
    aarch64)
        arch=arm64
        go_sha=4a97373d49fcacdcf3694fea368a500b00ee3e963974f3e7514132717632f052
        ;;
    *)
        echo "Unsupported architecture" >&2
        exit 1
        ;;
esac

build=$(mktemp -d)
trap 'rm -rf -- "$build"' EXIT
cd "$build"
curl -fsSL --retry 2 --max-time 120 -o go.tar.gz "https://go.dev/dl/go1.26.9.linux-${arch}.tar.gz"
echo "$go_sha  go.tar.gz" | sha256sum -c -
tar -xzf go.tar.gz
git init -q source
git -C source fetch -q --depth 1 https://github.com/SpaceNeuroX/proxy-turn-vk-android.git refs/tags/v1.4.5
test "$(git -C source rev-parse 'FETCH_HEAD^{commit}')" = 7345d56543fc6c071f799b40f8819c4d61dbc789
git -C source checkout -q --detach FETCH_HEAD
cd source
GOTOOLCHAIN=local GOMODCACHE="$build/mod" GOCACHE="$build/cache" CGO_ENABLED=0 \
    ../go/bin/go build -trimpath -mod=readonly -modcacherw -o "$build/wdtt-server" ./server
install -m 0755 "$build/wdtt-server" "$output"
sha256sum "$output"
