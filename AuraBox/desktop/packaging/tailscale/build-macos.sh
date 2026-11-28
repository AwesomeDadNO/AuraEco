#!/usr/bin/env bash
set -euo pipefail

source_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
project_dir="$(cd -- "$source_dir/../../.." && pwd)"
output="${1:-$project_dir/desktop/build/tailscale/aurabox-tailscale}"
mkdir -p -- "$(dirname -- "$output")"
output="$(cd -- "$(dirname -- "$output")" && pwd)/$(basename -- "$output")"
cd -- "$project_dir/../AuraCompanion/AuraCore"
CGO_ENABLED=0 GOOS=darwin GOARCH=arm64 go build -mod=readonly -trimpath -ldflags="-s -w" -o "$output" "$source_dir/main.go"
printf '%s\n' "$output"
