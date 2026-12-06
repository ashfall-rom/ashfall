#!/usr/bin/env bash
# shellcheck shell=bash
#
# Regression tests for scripts/patches.sh (issue #66).
#
# Builds throwaway git projects and patch dirs under a temporary tree, then
# exercises the state file that remembers projects whose last patch was
# removed. No Android tree, network or device access is needed.
#
# Usage: scripts/tests/test_patches.sh [--help]

set -euo pipefail

ASH_ROOT=${ASH_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)}
export ASH_ROOT
# shellcheck source=scripts/lib/common.sh
. "$ASH_ROOT/scripts/lib/common.sh"

SCRIPT=$ASH_ROOT/scripts/patches.sh
TEST_ROOT=""
TREE=""
PATCHES=""
RUN_OUT=""
RUN_RC=0
PASS=0
FAIL=0

usage() {
  cat >&2 <<'EOF'
Usage: scripts/tests/test_patches.sh

Runs the scripts/patches.sh regression tests for issue #66 in a temporary
directory. Exit status is 0 when every case passes.

  -h, --help   this help
EOF
  exit "${1:-0}"
}

cleanup() {
  if [[ -n ${TEST_ROOT:-} && -d $TEST_ROOT ]]; then
    rm -rf "$TEST_ROOT"
  fi
}
trap cleanup EXIT

pass() { printf 'ok - %s\n' "$*"; PASS=$((PASS + 1)); }
fail() { printf 'not ok - %s\n' "$*"; FAIL=$((FAIL + 1)); }

check_eq() { # <expected> <actual> <label>
  if [[ $1 == "$2" ]]; then
    pass "$3"
  else
    fail "$3 (expected '$1', got '$2')"
  fi
}

check_contains() { # <haystack> <needle> <label>
  if [[ $1 == *"$2"* ]]; then
    pass "$3"
  else
    fail "$3 (expected output to contain '$2', got '$1')"
  fi
}

check_not_contains() { # <haystack> <needle> <label>
  if [[ $1 == *"$2"* ]]; then
    fail "$3 (unexpected '$2' in '$1')"
  else
    pass "$3"
  fi
}

run_ps() {
  set +e
  RUN_OUT=$("$SCRIPT" "$@" 2>&1)
  RUN_RC=$?
  set -e
}

setup_case() {
  if [[ -n ${TEST_ROOT:-} && -d $TEST_ROOT ]]; then
    rm -rf "$TEST_ROOT"
  fi
  TEST_ROOT=$(mktemp -d "${TMPDIR:-/tmp}/ashfall-patches-test.XXXXXX")
  TREE=$TEST_ROOT/tree
  PATCHES=$TEST_ROOT/patches
  mkdir -p "$TREE" "$PATCHES"
}

# init_project <rel>: create a git project with one base commit, print its sha.
init_project() {
  local rel=$1 dir=$TREE/$1
  mkdir -p "$dir"
  git -C "$dir" init -q
  git -C "$dir" config user.name 'AshFall Test'
  git -C "$dir" config user.email 'ashfall-test@localhost'
  printf 'base\n' >"$dir/file.txt"
  git -C "$dir" add file.txt
  git -C "$dir" commit -q -m "base $rel"
  git -C "$dir" rev-parse HEAD
}

# make_patch <rel> <filename> <subject> <added line>: commit on top of the
# current HEAD and write a one-commit mbox under patches/<rel>/.
make_patch() {
  local rel=$1 file=$2 subject=$3 line=$4 dir=$TREE/$1
  printf '%s\n' "$line" >>"$dir/file.txt"
  git -C "$dir" add file.txt
  git -C "$dir" commit -q -m "$subject"
  mkdir -p "$PATCHES/$rel"
  git -C "$dir" format-patch -1 --stdout --no-signature HEAD \
    >"$PATCHES/$rel/$file"
}

rewind() { git -C "$TREE/$1" reset --hard --quiet "$2"; }

state_contents() {
  local sf=$TREE/.ashfall-patched-projects
  [[ -f $sf ]] && cat "$sf"
  return 0
}

# Case 1: apply is idempotent across two projects (2 and 1 patches).
test_apply_is_idempotent() {
  setup_case
  local base_a base_b head_a1 head_b1 head_a2 head_b2

  base_a=$(init_project alpha)
  base_b=$(init_project beta)
  make_patch alpha 0001-alpha-one.patch 'alpha: first' 'alpha one'
  make_patch alpha 0002-alpha-two.patch 'alpha: second' 'alpha two'
  rewind alpha "$base_a"
  make_patch beta 0001-beta.patch 'beta: only' 'beta one'
  rewind beta "$base_b"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  if (( RUN_RC != 0 )); then
    fail "apply succeeded (first run): $RUN_OUT"
    return
  fi
  head_a1=$(git -C "$TREE/alpha" rev-parse HEAD)
  head_b1=$(git -C "$TREE/beta" rev-parse HEAD)
  check_eq "$(git -C "$TREE/alpha" rev-list --count "$base_a..HEAD")" 2 \
    'alpha has 2 applied commits'
  check_eq "$(git -C "$TREE/beta" rev-list --count "$base_b..HEAD")" 1 \
    'beta has 1 applied commit'
  check_contains "$(state_contents)" alpha 'state records alpha'
  check_contains "$(state_contents)" beta 'state records beta'

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  if (( RUN_RC != 0 )); then
    fail "apply succeeded (second run): $RUN_OUT"
    return
  fi
  head_a2=$(git -C "$TREE/alpha" rev-parse HEAD)
  head_b2=$(git -C "$TREE/beta" rev-parse HEAD)
  check_eq "$head_a2" "$head_a1" 'alpha HEAD unchanged on second apply'
  check_eq "$head_b2" "$head_b1" 'beta HEAD unchanged on second apply'
}

# Case 2: deleting a project's patch dir resets it on the next apply and
# prunes its state entry.
test_removed_patches_are_reset_and_pruned() {
  setup_case
  local base_a base_b state

  base_a=$(init_project alpha)
  base_b=$(init_project beta)
  make_patch alpha 0001-alpha.patch 'alpha: change' 'alpha change'
  rewind alpha "$base_a"
  make_patch beta 0001-beta.patch 'beta: change' 'beta change'
  rewind beta "$base_b"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  if (( RUN_RC != 0 )); then
    fail "apply succeeded before removing patches: $RUN_OUT"
    return
  fi
  check_eq "$(git -C "$TREE/alpha" rev-list --count "$base_a..HEAD")" 1 \
    'alpha initially has a stale commit'

  rm -rf "$PATCHES/alpha"
  run_ps apply --tree "$TREE" --patches "$PATCHES"
  check_eq "$RUN_RC" 0 'apply succeeds after patches are removed'
  check_eq "$(git -C "$TREE/alpha" rev-parse HEAD)" "$base_a" \
    'alpha HEAD is back at its baseline'
  check_eq "$(git -C "$TREE/alpha" rev-list --count "$base_a..HEAD")" 0 \
    'alpha has 0 commits above base'
  state=$(state_contents)
  check_not_contains "$state" alpha 'alpha was pruned from the state file'
  check_contains "$state" beta 'beta is still recorded in the state file'
}

# Case 3: status reports the stale project and exits non-zero.
test_status_reports_stale_project() {
  setup_case
  local base_a base_b

  base_a=$(init_project alpha)
  base_b=$(init_project beta)
  make_patch alpha 0001-alpha-one.patch 'alpha: first' 'alpha one'
  make_patch alpha 0002-alpha-two.patch 'alpha: second' 'alpha two'
  rewind alpha "$base_a"
  make_patch beta 0001-beta.patch 'beta: only' 'beta one'
  rewind beta "$base_b"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  if (( RUN_RC != 0 )); then
    fail "apply succeeded before status: $RUN_OUT"
    return
  fi
  rm -rf "$PATCHES/alpha"

  run_ps status --tree "$TREE" --patches "$PATCHES"
  check_eq "$RUN_RC" 1 'status exits non-zero for a stale project'
  check_contains "$RUN_OUT" 'alpha' 'status mentions the stale project'
  check_contains "$RUN_OUT" '[STALE: 2 commit(s) above base]' \
    'status reports the stale commit count'
}

# Case 4: reset also resets a project with no patches left.
test_reset_handles_project_without_patches() {
  setup_case
  local base_a base_b

  base_a=$(init_project alpha)
  base_b=$(init_project beta)
  make_patch alpha 0001-alpha.patch 'alpha: change' 'alpha change'
  rewind alpha "$base_a"
  make_patch beta 0001-beta.patch 'beta: change' 'beta change'
  rewind beta "$base_b"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  if (( RUN_RC != 0 )); then
    fail "apply succeeded before reset: $RUN_OUT"
    return
  fi
  rm -rf "$PATCHES/alpha"

  run_ps reset --tree "$TREE" --patches "$PATCHES"
  check_eq "$RUN_RC" 0 'reset succeeds with a no-patch project'
  check_eq "$(git -C "$TREE/alpha" rev-parse HEAD)" "$base_a" \
    'reset returns the no-patch project to its baseline'
  check_eq "$(git -C "$TREE/beta" rev-parse HEAD)" "$base_b" \
    'reset returns the patched project to its baseline'
  if [[ -e $TREE/.ashfall-patched-projects ]]; then
    fail 'reset leaves an empty state file behind'
  else
    pass 'reset prunes the state file'
  fi
}

# Case 5a: a state entry whose checkout is gone warns and does not abort.
test_missing_checkout_warns() {
  setup_case
  local base_a base_b

  base_a=$(init_project alpha)
  base_b=$(init_project beta)
  make_patch alpha 0001-alpha.patch 'alpha: change' 'alpha change'
  rewind alpha "$base_a"
  make_patch beta 0001-beta.patch 'beta: change' 'beta change'
  rewind beta "$base_b"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  if (( RUN_RC != 0 )); then
    fail "apply succeeded before deleting a checkout: $RUN_OUT"
    return
  fi
  rm -rf "$TREE/alpha" "$PATCHES/alpha"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  check_eq "$RUN_RC" 0 'apply continues when a recorded checkout is gone'
  check_contains "$RUN_OUT" 'checkout is gone' 'apply warns about the missing checkout'
  check_contains "$(state_contents)" alpha 'the missing checkout stays recorded'
}

# Case 6: a stale project with no recorded base and no manifest must be left
# alone, not "reset" to its own stale HEAD and pruned from the state file.
test_stale_without_baseline_is_skipped() {
  setup_case
  local base_a stale

  base_a=$(init_project alpha)
  make_patch alpha 0001-alpha.patch 'alpha: change' 'alpha change'
  rewind alpha "$base_a"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  if (( RUN_RC != 0 )); then
    fail "apply succeeded before removing the baseline: $RUN_OUT"
    return
  fi
  stale=$(git -C "$TREE/alpha" rev-parse HEAD)
  rm -rf "$PATCHES/alpha"
  rm -f "$TREE/alpha/.git/ashfall-patches-base"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  check_eq "$RUN_RC" 0 'apply continues when a stale project has no baseline'
  check_contains "$RUN_OUT" 'no usable baseline' \
    'apply warns about the missing baseline'
  check_eq "$(git -C "$TREE/alpha" rev-parse HEAD)" "$stale" \
    'stale project is not reset to its own stale HEAD'
  check_contains "$(state_contents)" alpha \
    'the no-baseline project stays recorded'
}

# Case 5b: a present project that cannot be reset hard-fails the run.
test_failed_reset_is_fatal() {
  setup_case
  local base_a

  base_a=$(init_project alpha)
  make_patch alpha 0001-alpha.patch 'alpha: change' 'alpha change'
  rewind alpha "$base_a"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  if (( RUN_RC != 0 )); then
    fail "apply succeeded before forcing a reset failure: $RUN_OUT"
    return
  fi
  rm -rf "$PATCHES/alpha"
  # git reset --hard needs the index lock; an existing lock file makes it fail
  # deterministically, even when the test runs as root.
  : >"$TREE/alpha/.git/index.lock"

  run_ps apply --tree "$TREE" --patches "$PATCHES"
  check_eq "$RUN_RC" 1 'apply hard-fails when a stale project cannot be reset'
  check_contains "$RUN_OUT" 'cannot reset' 'apply explains the failed reset'
  check_contains "$(state_contents)" alpha 'the failed project stays recorded'
}

main() {
  while (( $# > 0 )); do
    case $1 in
      -h | --help) usage 0 ;;
      *) usage 1 ;;
    esac
  done

  load_config
  need git

  test_apply_is_idempotent
  test_removed_patches_are_reset_and_pruned
  test_status_reports_stale_project
  test_reset_handles_project_without_patches
  test_missing_checkout_warns
  test_stale_without_baseline_is_skipped
  test_failed_reset_is_fatal

  printf '\n%d passed, %d failed\n' "$PASS" "$FAIL"
  (( FAIL == 0 ))
}

main "$@"
