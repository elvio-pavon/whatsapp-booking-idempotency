#!/bin/sh
# Stock mvnw tries wget before curl. On GitHub-hosted Ubuntu 26.04, wget exits
# non-zero for the Maven Central zip and the wrapper never reaches curl.
# This downloads the distribution with curl (HTTPS, TLS 1.2+) and unpacks it
# where mvnw looks, so the stock script finds MAVEN_HOME and does not fetch.
set -eu

ROOT=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)
PROPS="$ROOT/.mvn/wrapper/maven-wrapper.properties"
URL=$(grep '^distributionUrl=' "$PROPS" | cut -d= -f2- | tr -d '[:space:]')
SUM=$(grep '^distributionSha256Sum=' "$PROPS" | cut -d= -f2- | tr -d '[:space:]')

hash_string() {
  str="${1:-}" h=0
  while [ -n "$str" ]; do
    char="${str%"${str#?}"}"
    h=$(((h * 31 + $(LC_CTYPE=C printf %d "'$char")) % 4294967296))
    str="${str#?}"
  done
  printf %x\\n $h
}

NAME=${URL##*/}
MAIN=${NAME%.zip}
MAIN=${MAIN%-bin}
DEST="${MAVEN_USER_HOME:-$HOME/.m2}/wrapper/dists/${MAIN}/$(hash_string "$URL")"
if [ -x "$DEST/bin/mvn" ]; then
  exit 0
fi

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
curl --proto '=https' --tlsv1.2 -fsSL -o "$TMP/$NAME" "$URL"
echo "$SUM  $TMP/$NAME" | sha256sum -c
unzip -q "$TMP/$NAME" -d "$TMP"
mkdir -p "$(dirname "$DEST")"
mv "$TMP/$MAIN" "$DEST"
printf '%s\n' "$URL" >"$DEST/mvnw.url"
