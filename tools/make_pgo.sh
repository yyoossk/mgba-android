#!/bin/sh
# PGO（実際に動かした記録を使った最適化）の記録を作り直す。
#   使い方: tools/make_pgo.sh ROM ファイル…（GBA・GB のゲームをいくつか）
#   できたもの: app/src/main/cpp/pgo/mgba.profdata（安定版の mGBA 0.10.5 用）
#   必要なもの: clang 18 と llvm-profdata 18（Android NDK r27 と同じ版）、libclang_rt.profile
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=$(mktemp -d)
cmake -S "$HERE/pgo" -B "$WORK/gen" -DCMAKE_C_COMPILER=clang -DCMAKE_BUILD_TYPE=Release \
	-DCMAKE_C_FLAGS_RELEASE="-O3 -DNDEBUG -fprofile-instr-generate" > /dev/null
cmake --build "$WORK/gen" --target pgobench -j8 > /dev/null
LLVM_PROFILE_FILE="$WORK/train.profraw" "$WORK/gen/pgobench" 1500 "$@"
llvm-profdata merge -o "$HERE/../app/src/main/cpp/pgo/mgba.profdata" "$WORK/train.profraw"
echo "作りました: app/src/main/cpp/pgo/mgba.profdata"
