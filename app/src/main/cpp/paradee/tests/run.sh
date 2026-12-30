#!/bin/bash
# Builds the phonemizer for this computer with the address and undefined-behaviour sanitizers and checks it. Needs clang.
set -euo pipefail
cd "$(dirname "$0")/.."
out=${TMPDIR:-/tmp}/paradee-g2p-test
clang++ -std=c++20 -O1 -g -Wall -Wextra -Wno-missing-field-initializers -ffp-contract=off -fsanitize=address,undefined src/g2p*.cpp tests/g2p_test.cpp -o "$out"
"$out" ../../assets/g2p-en.bin tests/phonemes.tsv
