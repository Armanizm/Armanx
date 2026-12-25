#!/usr/bin/env bash
# Ayar 2.0: fetch the built-in Linux runtime (pinned + SHA-256 checked).
#  - proot, its loader, libtalloc, libandroid-shmem from Termux's official apt repo (Android/bionic builds),
#    installed as jniLibs lib*.so so Android extracts them to nativeLibraryDir (the only app dir that may execve on targetSdk>=29).
#  - The rootfs (Ubuntu Base 24.04.5, ~30 MB) is NOT bundled: the app downloads it on first run (pinned SHA-256 in RuntimeSources.kt).
set -euo pipefail
REPO="https://packages-cf.termux.dev/apt/termux-main"
ROOT="$(cd "$(dirname "$0")/.." && pwd)/app"
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT
fetch_deb() { local dir="$1" path="$2" sha="$3" f="$1/$(basename "$2")"
  curl -fsSL --retry 3 "$REPO/$path" -o "$f"; echo "$sha  $f" | sha256sum -c - >/dev/null
  (cd "$dir" && ar x "$f" && tar xf data.tar.* && rm -f data.tar.* control.tar.* debian-binary); }
while read -r abi arch proot_sha talloc_sha shmem_sha; do
  d="$WORK/$abi"; mkdir -p "$d"
  fetch_deb "$d" "pool/main/p/proot/proot_5.1.107.105_${arch}.deb" "$proot_sha"
  fetch_deb "$d" "pool/main/libt/libtalloc/libtalloc_2.5.0_${arch}.deb" "$talloc_sha"
  fetch_deb "$d" "pool/main/liba/libandroid-shmem/libandroid-shmem_0.7_${arch}.deb" "$shmem_sha"
  p="$d/data/data/com.termux/files/usr"; out="$ROOT/src/main/jniLibs/$abi"; mkdir -p "$out"
  install -m 0755 "$p/bin/proot" "$out/libproot.so"
  install -m 0755 "$p/libexec/proot/loader" "$out/libproot-loader.so"
  [ -f "$p/libexec/proot/loader32" ] && install -m 0755 "$p/libexec/proot/loader32" "$out/libproot-loader32.so"
  install -m 0755 "$(readlink -f "$p/lib/libtalloc.so.2")" "$out/libtalloc.so"
  install -m 0755 "$p/lib/libandroid-shmem.so" "$out/libandroid-shmem.so"
done <<'PINS'
arm64-v8a aarch64 da329490a50b9708d3be17357013cb3cd1c20b84c1849b51d437cb19ea2b1439 556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7 0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6
x86_64 x86_64 34ffe5451db21351365202c4932b0713d668628c34aad4a04046fe2dacc9e388 b8c6d95f20075dc1f9ec6573575b2444e8d526e48e0d8d6d5cf4e071e6e06530 ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797
PINS
ls -l "$ROOT"/src/main/jniLibs/*
