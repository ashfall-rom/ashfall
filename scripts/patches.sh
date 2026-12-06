#!/usr/bin/env bash
# shellcheck shell=bash
#
# AshFall patch pipeline (issue #4).
#
# Applies the .patch files tracked in this repo (patches/<tree-path>/*.patch)
# to the shared LineageOS tree at $REMOTE_SRC, or to any other tree given with
# --tree. Runs on the build host inside the build container (invoked by
# scripts/build.sh) and locally against any git checkout for testing.
#
# Every patched project is reset to its manifest revision before applying, so
# `apply` is idempotent and always reproduces the same tree. The baseline is
# recorded in <project>/.git/ashfall-patches-base and reused for plain git
# checkouts (tests) where no repo manifest exists.
#
# The tree also carries <tree>/.ashfall-patched-projects: the sorted set of
# projects this pipeline has patched. It is the source of truth for resetting a
# project whose last patch was removed (issue #66) - discovery alone would keep
# its stale commits forever. The file is written atomically after each
# successful `git am` and pruned when a project is reset.
#
# When --tree (or the default $REMOTE_SRC) is the shared tree, apply/reset take
# a blocking flock on $REMOTE_TREE_LOCK; status is read-only and never locks.
# A caller that already holds the lock (scripts/build.sh) sets
# ASH_TREE_LOCK_HELD=1 so the tool does not nest the lock (that would deadlock).
#
# Exit status: 0 on success, 1 on any patch conflict or resolution error.

set -euo pipefail

ASH_ROOT=${ASH_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}
export ASH_ROOT
# shellcheck source=scripts/lib/common.sh
. "$ASH_ROOT/scripts/lib/common.sh"

TREE=""
PATCHES_DIR=""
REV=""
DO_CLEAN=1
KEEP_CONFLICTS=0
NO_LOCK=0
ACTION=""

usage() {
  cat >&2 <<'EOF'
Usage: scripts/patches.sh {apply|reset|status} [options]

  apply    reset every patched project to its baseline, then `git am --3way`
           the patches in file order (idempotent); projects recorded in
           <tree>/.ashfall-patched-projects that no longer have patches are
           reset and pruned too
  reset    restore every patched project to its pristine baseline
  status   report per project: applied/total patches, baseline, HEAD; stale
           (0/0) projects are reported and make status exit non-zero

Options:
  --tree DIR        Android tree to operate on (default: $REMOTE_SRC from
                    config/ashfall.conf)
  --patches DIR     patch root (default: <repo>/patches); for tests
  --rev REV         baseline revision for every project instead of the repo
                    manifest revision (testing / pinning)
  --no-clean        keep untracked files (skip `git clean -fdq`)
  --no-lock         do not take REMOTE_TREE_LOCK even on the shared tree
                    (only for scratch trees or when the caller holds it and
                    sets ASH_TREE_LOCK_HELD=1)
  --keep-conflicts  leave the failed `git am` state in place for inspection
  -h, --help        this help

Patch layout: patches/<tree-path>/*.patch, e.g.
  patches/frameworks/base/0001-....patch   ->  <tree>/frameworks/base
EOF
  exit "${1:-0}"
}

# --- discovery --------------------------------------------------------------

relpath() { printf '%s\n' "${2#"$1"/}"; }

# One tree-relative project path per line, sorted and unique.
list_projects() {
  local -a patches=()
  [[ -d $PATCHES_DIR ]] || return 0
  mapfile -t -d '' patches < <(find "$PATCHES_DIR" -type f -name '*.patch' -print0 | LC_ALL=C sort -z)
  (( ${#patches[@]} )) || return 0
  local f
  for f in "${patches[@]}"; do relpath "$PATCHES_DIR" "$(dirname "$f")"; done | LC_ALL=C sort -u
}

state_file() { printf '%s\n' "$TREE/.ashfall-patched-projects"; }

# Projects recorded in the state file, one per line, sorted and unique.
state_entries() {
  local sf
  sf=$(state_file)
  [[ -f $sf ]] || return 0
  LC_ALL=C sort -u "$sf"
}

# Atomically replace the state file with the sorted paths read from stdin.
# mktemp lives in the same directory as the target so mv is an atomic rename.
persist_state() {
  local sf tmp
  sf=$(state_file)
  tmp=$(mktemp "${sf}.XXXXXX") ||
    die "cannot create a temporary state file next to $sf"
  if ! sed '/^[[:space:]]*$/d' | LC_ALL=C sort -u >"$tmp"; then
    rm -f "$tmp"
    die "cannot write patched-project state $sf"
  fi
  if ! mv -f "$tmp" "$sf"; then
    rm -f "$tmp"
    die "cannot replace patched-project state $sf"
  fi
}

state_add() {
  local rel=$1
  { state_entries; printf '%s\n' "$rel"; } | persist_state
}

state_prune() {
  local rel=$1 entry
  local -a keep=()
  while IFS= read -r entry; do
    [[ -z $entry || $entry == "$rel" ]] && continue
    keep+=("$entry")
  done < <(state_entries)
  if (( ${#keep[@]} )); then
    printf '%s\n' "${keep[@]}" | persist_state
  else
    rm -f "$(state_file)"
  fi
}

# Sorted union of the patch dirs and every project ever patched in this tree.
list_all_projects() {
  { list_projects; state_entries; } | sed '/^[[:space:]]*$/d' | LC_ALL=C sort -u
}

has_patches() { # <rel>
  local rel=$1 first
  [[ -d $PATCHES_DIR/$rel ]] || return 1
  first=$(find "$PATCHES_DIR/$rel" -maxdepth 1 -type f -name '*.patch' -print -quit)
  [[ -n $first ]]
}

# "<n>\t<project path>" per project, sorted.
list_projects_numbered() {
  local rel n=0
  while IFS= read -r rel; do
    n=$((n + 1))
    printf '%s\t%s\n' "$n" "$rel"
  done < <(list_all_projects)
}

# Sorted patch files of a project, one per line.
project_patches() {
  local rel=$1
  [[ -d $PATCHES_DIR/$rel ]] || return 0
  find "$PATCHES_DIR/$rel" -maxdepth 1 -type f -name '*.patch' -print0 |
    LC_ALL=C sort -z |
    while IFS= read -r -d '' f; do printf '%s\n' "$f"; done
}

project_dir() { printf '%s\n' "$TREE/$1"; }

require_project() {
  local rel=$1 dir
  dir=$(project_dir "$rel")
  [[ -d $dir ]] || die "patch project '$rel' does not exist in tree $TREE (expected $dir)"
  git -C "$dir" rev-parse --git-dir >/dev/null 2>&1 ||
    die "patch project '$rel' is not a git checkout ($dir)"
}

gitdir() { git -C "$(project_dir "$1")" rev-parse --absolute-git-dir; }

# --- baseline resolution ----------------------------------------------------

# Declared manifest revision for a project, via `repo manifest` (the manifest's
# revisions, not the current HEADs, so a patched checkout does not poison the
# baseline). Prints nothing and returns 1 when no repo manifest is available.
manifest_revision() {
  local rel=$1 repo_cmd xml out rc=0
  if [[ -x $TREE/.repo/repo/repo ]]; then
    repo_cmd=$TREE/.repo/repo/repo
  elif command -v repo >/dev/null 2>&1; then
    repo_cmd=$(command -v repo)
  else
    return 1
  fi
  command -v python3 >/dev/null 2>&1 || die "python3 is required to read the repo manifest"

  xml=$(mktemp "${TMPDIR:-/tmp}/ashfall-manifest.XXXXXX")
  if ! ( cd "$TREE" && "$repo_cmd" manifest -o "$xml" ) >/dev/null 2>&1; then
    rm -f "$xml"
    return 1
  fi
  out=$(python3 - "$xml" "$rel" <<'PY'
import sys
import xml.etree.ElementTree as ET

path, want = sys.argv[1], sys.argv[2].strip("/")
root = ET.parse(path).getroot()
default = root.find("default")
default_rev = default.get("revision") if default is not None else None

found = None
for proj in root.iter("project"):
    p = proj.get("path") or proj.get("name")
    if p and p.strip("/") == want:
        found = proj  # last one wins (extend-project)
if found is None:
    sys.exit(3)
rev = found.get("revision") or default_rev
if not rev:
    sys.exit(4)
print(rev)
PY
  ) || rc=$?
  rm -f "$xml"
  [[ $rc -eq 0 && -n $out ]] || return 1
  printf '%s\n' "$out"
}

# Resolve a revision/ref to a commit in the project.
resolve_rev() {
  local dir=$1 rev=$2 sha branch
  if sha=$(git -C "$dir" rev-parse --verify --quiet "$rev^{commit}"); then
    printf '%s\n' "$sha"; return 0
  fi
  branch=${rev#refs/heads/}
  branch=${branch#refs/}
  sha=$(git -C "$dir" for-each-ref --format='%(objectname)' \
    "refs/remotes/*/$branch" "refs/heads/$branch" 2>/dev/null | head -n1)
  [[ -n $sha ]] && { printf '%s\n' "$sha"; return 0; }
  return 1
}

base_file() { printf '%s\n' "$(gitdir "$1")/ashfall-patches-base"; }

# Baseline commit for a project, or return 1 when none can be resolved.
# The optional second argument controls the plain-git HEAD fallback: callers
# resetting a *stale* project must pass 0, because HEAD is the stale commit
# that has to be removed.  With no manifest and no recorded base such a project
# is skipped (and stays recorded) instead of silently "resetting" to HEAD.
try_resolve_base() {
  local rel=$1 allow_head=${2:-1} dir rev bf
  dir=$(project_dir "$rel")

  if [[ -n $REV ]]; then
    rev=$REV
  elif [[ -d $TREE/.repo ]]; then
    rev=$(manifest_revision "$rel") || return 1
  else
    bf=$(base_file "$rel")
    if [[ -s $bf ]]; then
      rev=$(head -n1 "$bf")
    elif (( allow_head )) &&
      git -C "$dir" rev-parse --verify --quiet 'HEAD^{commit}' >/dev/null 2>&1; then
      rev=$(git -C "$dir" rev-parse 'HEAD^{commit}')
    else
      return 1
    fi
  fi

  resolve_rev "$dir" "$rev"
}

# Prints a baseline commit for a project, or dies when none can be resolved.
resolve_base() {
  local rel=$1 base
  base=$(try_resolve_base "$rel") ||
    die "project '$rel': no usable baseline (no repo manifest, no recorded base, or the revision is missing); pass --rev REV"
  printf '%s\n' "$base"
}

store_base() { printf '%s\n' "$2" > "$(base_file "$1")"; }

# --- git helpers ------------------------------------------------------------

GIT=(
  git -c user.name=AshFall
  -c user.email=ashfall@localhost
  -c advice.detachedHead=false
)

am_in_progress() { [[ -d "$(gitdir "$1")/rebase-apply" ]]; }

abort_am() {
  if am_in_progress "$1"; then
    warn "project '$1': aborting in-progress git am"
    git -C "$(project_dir "$1")" am --abort >/dev/null 2>&1 || true
  fi
}

reset_project() { # <rel> <base>
  local rel=$1 base=$2 dir
  dir=$(project_dir "$rel")
  abort_am "$rel"
  log "reset $rel -> ${base:0:12}"
  git -C "$dir" reset --hard --quiet "$base" || return 1
  if (( DO_CLEAN )); then
    git -C "$dir" clean -fdq || return 1
  fi
  return 0
}

# The commit subject `git am` will produce for a patch file. Uses `git mailinfo`
# (the same machinery git am uses) so RFC 2822 folded subjects and encoded
# subjects unfold identically; a first-line-only read reports long subjects as
# missing in `status` (issue #11).
patch_subject() {
  local subj
  if subj=$(git mailinfo /dev/null /dev/null <"$1" 2>/dev/null |
    sed -n 's/^Subject:[[:space:]]*//p' | head -n1) && [[ -n $subj ]]; then
    printf '%s\n' "$subj"
    return 0
  fi
  # Fallback for files `git mailinfo` cannot parse: unfold the header manually.
  subj=$(awk '
    /^Subject:[ \t]*/ {
      s = $0
      sub(/^Subject:[ \t]*/, "", s)
      inse = 1
      next
    }
    inse && /^[ \t]/ {
      line = $0
      sub(/^[ \t]+/, "", line)
      s = s " " line
      next
    }
    inse { exit }
    END {
      sub(/^\[PATCH[^]]*\][ \t]*/, "", s)
      sub(/[ \t]+$/, "", s)
      print s
    }' "$1")
  printf '%s\n' "${subj:-$(basename "$1")}"
}

applied_subjects() { # <rel> <base>
  git -C "$(project_dir "$1")" log --format=%s --no-merges "$2..HEAD" 2>/dev/null || true
}

# --- actions ----------------------------------------------------------------

conflict_report() { # <rel> <base> <amlog> <patch>...
  local rel=$1 base=$2 amlog=$3; shift 3
  local dir; dir=$(project_dir "$rel")
  {
    echo
    echo "=============================================================="
    echo "PATCH CONFLICT"
    echo "  project : $rel"
    echo "  dir     : $dir"
    echo "  base    : $base"
    echo "  patches :"
    printf '    %s\n' "$@"
    if am_in_progress "$rel"; then
      echo "  conflicting files:"
      git -C "$dir" diff --name-only --diff-filter=U 2>/dev/null | sed 's/^/    /' || true
    fi
    echo "  git am output (tail):"
    tail -n 30 "$amlog" 2>/dev/null | sed 's/^/    /' || true
    echo "--------------------------------------------------------------"
    echo "patches/ is owned by issue #5: fix the patch, then rerun."
    echo "To clear the project manually:"
    echo "  git -C $dir am --abort"
    echo "  git -C $dir reset --hard $base"
    echo "=============================================================="
  } >&2
}

do_apply() {
  local rel base dir amlog n_applied n_expected old_head
  local -a files=()

  while IFS=$'\t' read -r _ rel; do
    dir=$(project_dir "$rel")
    mapfile -t files < <(project_patches "$rel")

    # A project recorded in the state file but no longer carrying any patch
    # files is stale: reset it to its baseline so the removed patch's commits
    # do not linger in the tree (issue #66), then prune the entry. This is what
    # `list_projects()` alone could never do.
    if (( ${#files[@]} == 0 )); then
      if [[ ! -d $dir ]] ||
        ! git -C "$dir" rev-parse --git-dir >/dev/null 2>&1; then
        warn "stale $rel: checkout is gone ($dir); leaving it recorded, not resetting"
        continue
      fi
      if ! base=$(try_resolve_base "$rel" 0); then
        warn "stale $rel: no patches and no usable baseline; leaving it recorded, not resetting"
        continue
      fi
      old_head=$(git -C "$dir" rev-parse --short=12 HEAD 2>/dev/null || printf '?')
      log "stale $rel: no patches, reset $old_head -> ${base:0:12}"
      if ! reset_project "$rel" "$base"; then
        die "stale $rel: cannot reset to ${base:0:12} (a silently stale tree is worse)"
      fi
      store_base "$rel" "$base"
      state_prune "$rel"
      ok "stale $rel: reset to ${base:0:12} (no patches)"
      continue
    fi

    require_project "$rel"
    base=$(resolve_base "$rel")
    reset_project "$rel" "$base"
    store_base "$rel" "$base"

    amlog=$(mktemp "${TMPDIR:-/tmp}/ashfall-am.XXXXXX")
    log "apply $rel: ${#files[@]} patch(es) on ${base:0:12}"
    if ! "${GIT[@]}" -C "$dir" am --3way --empty=stop "${files[@]}" >"$amlog" 2>&1; then
      conflict_report "$rel" "$base" "$amlog" "${files[@]}"
      rm -f "$amlog"
      if (( KEEP_CONFLICTS )); then
        warn "leaving git am state in $dir (--keep-conflicts)"
      else
        abort_am "$rel"
        git -C "$dir" reset --hard --quiet "$base"
        (( DO_CLEAN )) && git -C "$dir" clean -fdq
      fi
      return 1
    fi
    rm -f "$amlog"

    # git am also reports success for a patch that it considers already
    # applied, silently producing no commit. We use one commit per patch file,
    # so the counts must match or the tree would not contain what patches/
    # promises (and every later build would be non-reproducible).
    n_expected=${#files[@]}
    n_applied=$(git -C "$dir" rev-list --count "$base..HEAD")
    if (( n_applied != n_expected )); then
      {
        echo
        echo "=============================================================="
        echo "PATCH SERIES INCOMPLETE"
        echo "  project : $rel"
        echo "  dir     : $dir"
        echo "  base    : $base"
        echo "  expected: $n_expected commit(s), one per patch file"
        echo "  produced: $n_applied commit(s)"
        echo "  A patch is empty, already applied, or an mbox containing"
        echo "  several commits. Use one git-format-patch commit per file."
        echo "  patches :"
        printf '    %s\n' "${files[@]}"
        echo "=============================================================="
      } >&2
      abort_am "$rel" || true
      git -C "$dir" reset --hard --quiet "$base"
      (( DO_CLEAN )) && git -C "$dir" clean -fdq
      return 1
    fi
    state_add "$rel"
    ok "$rel: $n_applied patch(es) applied"
    continue
  done < <(list_projects_numbered)

  return 0
}

do_reset() {
  local rel base dir
  while IFS=$'\t' read -r _ rel; do
    dir=$(project_dir "$rel")
    if [[ ! -d $dir ]] ||
      ! git -C "$dir" rev-parse --git-dir >/dev/null 2>&1; then
      warn "reset $rel: checkout is gone ($dir); leaving it recorded"
      continue
    fi
    if has_patches "$rel"; then
      base=$(resolve_base "$rel")
    elif ! base=$(try_resolve_base "$rel" 0); then
      warn "reset $rel: no patches and no usable baseline; leaving it recorded"
      continue
    fi
    if ! reset_project "$rel" "$base"; then
      die "reset $rel: cannot reset to ${base:0:12}"
    fi
    store_base "$rel" "$base"
    state_prune "$rel"
    ok "$rel: at ${base:0:12}"
  done < <(list_projects_numbered)
}

do_status() {
  local rel base dir head subj subjects_out applied_total above
  local projects=0 incomplete=0 stale=0 i
  local -a files=() subjects=()
  while IFS=$'\t' read -r _ rel; do
    projects=$((projects + 1))
    dir=$(project_dir "$rel")
    mapfile -t files < <(project_patches "$rel")

    # Recorded in the state file but no patch files left: report the stale
    # project and how far its HEAD is above the baseline (issue #66).
    if (( ${#files[@]} == 0 )); then
      stale=$((stale + 1))
      if [[ ! -d $dir ]] ||
        ! git -C "$dir" rev-parse --git-dir >/dev/null 2>&1; then
        warn "$rel: 0/0 patches, checkout is gone ($dir)"
        continue
      fi
      if ! base=$(try_resolve_base "$rel" 0); then
        warn "$rel: 0/0 patches, baseline UNKNOWN [STALE]"
        incomplete=1
        continue
      fi
      head=$(git -C "$dir" rev-parse --short=12 HEAD 2>/dev/null || printf '?')
      above=$(git -C "$dir" rev-list --count "$base..HEAD" 2>/dev/null || printf '?')
      printf '%-42s %d/%d applied  base %s  head %s  [STALE: %s commit(s) above base]\n' \
        "$rel" 0 0 "${base:0:12}" "$head" "$above"
      if [[ $above == '?' ]] || (( above > 0 )); then
        incomplete=1
      fi
      continue
    fi

    require_project "$rel"
    if ! base=$(try_resolve_base "$rel"); then
      warn "$rel: ${#files[@]} patch(es), baseline UNKNOWN"
      incomplete=1
      continue
    fi
    subjects_out=$(applied_subjects "$rel" "$base")
    head=$(git -C "$dir" rev-parse --short=12 HEAD 2>/dev/null || printf '?')
    mapfile -t subjects < <(for subj in "${files[@]}"; do patch_subject "$subj"; done)

    applied_total=0
    for subj in "${subjects[@]}"; do
      if grep -Fxq -- "$subj" <<<"$subjects_out"; then
        applied_total=$((applied_total + 1))
      else
        break
      fi
    done

    printf '%-42s %d/%d applied  base %s  head %s%s\n' \
      "$rel" "$applied_total" "${#files[@]}" "${base:0:12}" "$head" \
      "$(am_in_progress "$rel" && echo '  [git am in progress]' || true)"
    if (( applied_total != ${#files[@]} )); then
      incomplete=1
      i=0
      for subj in "${subjects[@]}"; do
        i=$((i + 1))
        (( i > applied_total )) && printf '    missing: %s\n' "$subj"
      done
    fi
  done < <(list_projects_numbered)

  if (( projects == 0 )); then
    ok "no patches in $PATCHES_DIR (nothing to do)"
  elif (( incomplete )); then
    warn "some projects are not fully patched or still have stale commits (see above)"
  elif (( stale )); then
    warn "$stale stale project(s) recorded with no patches (run apply or reset to prune)"
  else
    ok "all patch projects are fully applied"
  fi
  (( incomplete == 0 ))
}

# --- main -------------------------------------------------------------------

(( $# > 0 )) || usage 1
ACTION=$1; shift
case $ACTION in
  apply|reset|status) ;;
  -h|--help|help) usage 0 ;;
  *) die "unknown action '$ACTION' (use apply|reset|status; --help)" ;;
esac

while (( $# > 0 )); do
  case $1 in
    --tree) [[ $# -ge 2 ]] || die "--tree needs a directory"; TREE=$2; shift 2 ;;
    --tree=*) TREE=${1#*=}; shift ;;
    --patches) [[ $# -ge 2 ]] || die "--patches needs a directory"; PATCHES_DIR=$2; shift 2 ;;
    --patches=*) PATCHES_DIR=${1#*=}; shift ;;
    --rev) [[ $# -ge 2 ]] || die "--rev needs a revision"; REV=$2; shift 2 ;;
    --rev=*) REV=${1#*=}; shift ;;
    --no-clean) DO_CLEAN=0; shift ;;
    --no-lock) NO_LOCK=1; shift ;;
    --keep-conflicts) KEEP_CONFLICTS=1; shift ;;
    -h|--help) usage 0 ;;
    *) die "unknown argument '$1' (see --help)" ;;
  esac
done

load_config
[[ -n $TREE ]] || TREE=$REMOTE_SRC
[[ -d $TREE ]] || die "tree directory not found: $TREE"
TREE=$(cd "$TREE" && pwd)

if [[ -z $PATCHES_DIR ]]; then
  PATCHES_DIR=$ASH_ROOT/patches
  if [[ ! -d $PATCHES_DIR ]]; then
    warn "no patches directory yet ($PATCHES_DIR) - nothing to do"
    exit 0
  fi
else
  [[ -d $PATCHES_DIR ]] || die "patch directory not found: $PATCHES_DIR"
  PATCHES_DIR=$(cd "$PATCHES_DIR" && pwd)
fi

need git

# --- shared tree lock -------------------------------------------------------
# docs/PLAN.md: anything that mutates $REMOTE_SRC must hold $REMOTE_TREE_LOCK.
# build.sh's job acquires it and passes ASH_TREE_LOCK_HELD=1, so the pipeline
# does not nest the lock. A standalone `apply`/`reset` against the shared tree
# takes it here; `status` is read-only and never locks, and scratch trees
# (--tree elsewhere) are not locked.
lock_shared_tree() {
  [[ $ACTION == apply || $ACTION == reset ]] || return 0
  [[ -n ${REMOTE_TREE_LOCK:-} && -n ${REMOTE_SRC:-} ]] || return 0
  [[ $(realpath -m "$TREE") == "$(realpath -m "$REMOTE_SRC")" ]] || return 0

  if (( NO_LOCK )); then
    warn "mutating the shared tree without a lock (--no-lock); hold $REMOTE_TREE_LOCK yourself"
    return 0
  fi
  if [[ ${ASH_TREE_LOCK_HELD:-0} == 1 ]]; then
    log "tree lock already held by the caller ($REMOTE_TREE_LOCK)"
    return 0
  fi
  command -v flock >/dev/null 2>&1 ||
    die "flock is required to patch the shared tree (use --no-lock only for a scratch tree)"
  mkdir -p "$(dirname "$REMOTE_TREE_LOCK")"
  exec 9>"$REMOTE_TREE_LOCK"
  if ! flock -n 9; then
    log "shared tree lock is busy (sync/build); waiting for $REMOTE_TREE_LOCK"
    flock 9
  fi
  ok "holding shared tree lock: $REMOTE_TREE_LOCK"
}

lock_shared_tree

case $ACTION in
  apply)
    log "patches: $PATCHES_DIR -> $TREE"
    do_apply
    ok "all patches applied"
    ;;
  reset)
    log "reset patched projects in $TREE"
    do_reset
    ok "patched projects are pristine"
    ;;
  status)
    do_status
    ;;
esac
