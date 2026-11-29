# Build host setup

AshFall builds inside an **Ubuntu 24.04** container (`ashfall-build`) so the host
OS stays untouched and the build environment is reproducible across machines.
You can run it on a remote Linux build host over SSH (via `distrobox`) or
locally inside a **Docker / Podman** or **Distrobox** container.

## Requirements

| Resource | Minimum / recommended |
|---|---|
| Host OS | Any 64-bit Linux host (containerized build; nothing is installed on the host) |
| CPU / RAM | 8+ threads, **64 GB RAM** (Soong analysis alone peaks ~46 GB RSS; add zram/swap if tight) |
| Disk | **400+ GB free** (~160 GB depth-1 LineageOS 24.0 tree + ~150 GB `out/` + 80 GB `ccache`) |
| Container | `docker.io/library/ubuntu:24.04` (`ashfall-build`) |

Configure your connection and paths in `config/ashfall.local.conf` (gitignored;
loaded after `config/ashfall.conf`):

```bash
BUILD_HOST="user@your-build-host"
REMOTE_ROOT="/path/to/ashfall"
BUILD_JOBS="12"
```

## Container packages (Ubuntu 24.04)

Inside the Ubuntu 24.04 container (Distrobox, Docker, or Podman), install the
LineageOS 24.0 / AOSP build dependencies:

```bash
sudo apt-get update && sudo apt-get install -y \
  bc bison build-essential ccache curl flex g++-multilib gcc-multilib git \
  git-lfs gnupg gperf imagemagick lib32readline-dev lib32z1-dev libelf-dev \
  liblz4-tool lz4 libsdl1.2-dev libssl-dev libxml2 libxml2-utils lzop \
  pngcrush rsync schedtool squashfs-tools xsltproc zip zlib1g-dev python3 \
  python-is-python3 tmux
```

Plus Google's `repo` launcher:

```bash
curl -fsSL https://storage.googleapis.com/git-repo-downloads/repo -o /tmp/repo
sudo install -m 0755 /tmp/repo /usr/local/bin/repo
```

### Option A: Distrobox (recommended for remote SSH builds)

`scripts/host/bootstrap.sh` automates Distrobox creation and package setup over
SSH, or you can create the container manually on the build host:

```bash
distrobox create --yes --name ashfall-build \
  --image docker.io/library/ubuntu:24.04 \
  --additional-flags "--hostname ashfall-build"
```

Separate containers keep responsibilities isolated when needed:
* `ashfall-build` — AOSP/LineageOS source sync and builds (holds `$REMOTE_TREE_LOCK`)
* `ashfall-fw` — firmware extraction and inspection
* `ashfall-dev` — `adb`/`fastboot` device access (`--device=/dev/bus/usb`)

### Option B: Standalone Docker / Podman container (local builds)

To build locally without SSH or Distrobox, run an Ubuntu 24.04 container with
your workspace and LineageOS source tree bind-mounted, install the `apt`
packages and `repo` above, and run `scripts/build.sh --local-tree /path/to/lineage`:

```bash
docker run -it --name ashfall-build \
  -v "$PWD":/work/ashfall \
  -v /path/to/ashfall-data:/var/ashfall \
  docker.io/library/ubuntu:24.04 bash
```

Inside the container, configure `ccache` (`ccache --set-config=max_size=80G` and
`compression=true`) and `git config --global user.name` / `user.email`, then
sync the LineageOS 24.0 tree into `/var/ashfall/src/lineage` and build with
`--local-tree /var/ashfall/src/lineage`.

## Directory layout (`$REMOTE_ROOT`)

When using the remote SSH workflow, `$HOME` is shared between the host and the
Distrobox container under `$REMOTE_ROOT`:

| Path | Purpose |
|---|---|
| `src/lineage` | the shared LineageOS 24.0 tree (`$REMOTE_SRC`) |
| `ccache` | `ccache` dir, configured to `$CCACHE_SIZE` (80G) + compression |
| `jobs/<name>` | job state: `cmd.sh`, `log` symlink, `status`, `exit`, `pid` |
| `logs/sync-<UTC>.log` | detached sync logs |
| `bin/job-runner.sh` | tiny runner uploaded by `scripts/remote/job.sh` |
| `manifests` | mirror of this repo's `manifests/` |
| `ws/<branch>` | rsynced copies of this repo (used by `ws_push`) |
| `artifacts`, `firmware` | build outputs / stock firmware |
| `.tree.lock` | `flock` file guarding `$REMOTE_SRC` |

## Bootstrap (`scripts/host/bootstrap.sh`)

Idempotent. Run from this repo against `$BUILD_HOST` over SSH:

```bash
scripts/host/bootstrap.sh --check   # report only; creates nothing
scripts/host/bootstrap.sh           # create box, install deps, configure ccache/repo
```

`--check` makes no permanent change. If the box is missing it stops after
reporting what it would do; if the box exists it uploads a temporary probe
script, runs it, and that is the only write.

What it does:

1. Creates `ashfall-build` from `docker.io/library/ubuntu:24.04` **only if missing**
   (`distrobox create --yes ... --additional-flags "--hostname ashfall-build"`).
2. Installs the Ubuntu 24.04 build packages listed above (only missing packages
   are installed).
3. Installs Google's `repo` launcher to `/usr/local/bin/repo` inside the box.
4. Sets a git identity **only if missing** (never overwrites an existing one).
5. Creates `$REMOTE_CCACHE` with `max_size=$CCACHE_SIZE` and
   `compression=true`.
6. Creates the `$REMOTE_ROOT` layout directories and sanity-checks `gcc -m32` and
   `python3`.

## Sync (`scripts/sync.sh`)

`repo init` + `repo sync` of LineageOS 24.0, **detached in tmux** inside the
box, under `$REMOTE_TREE_LOCK`, logging to `$REMOTE_LOGS/sync-<UTC>.log`.

```bash
scripts/sync.sh                # start (or resume) the sync, returns immediately
scripts/sync.sh --status       # job state + GB/projects/ETA numbers
scripts/sync.sh --log          # tail -f the log
scripts/sync.sh --wait         # block until the job ends (safe to Ctrl-C)
scripts/sync.sh --jobs 16      # parallelism (default: nproc on the host)
scripts/sync.sh --retries 5    # git fetch retries on transient errors
scripts/sync.sh --force        # restart even if the job says running
scripts/sync.sh --init-only    # only repo init, no sync
```

Details:

- `repo init -u <manifest> -b lineage-24.0 --git-lfs --depth=1`.
  `--depth=1` avoids fetching full git history (~160 GB on disk vs much larger
  full history). Switching modes requires deleting `.repo` and re-running
  `--init-only`.
- `repo sync -c -j<n> --retry-fetches=<n> --no-tags --no-clone-bundle
  --optimized-fetch --prune`. googlesource throttles bursts of fetches with
  HTTP 429; `--retry-fetches` retries inline and a re-run fetches the repos
  that still failed. On a heavily throttled link, lower `--jobs`.
- The job script starts with `exec 9>$REMOTE_TREE_LOCK; flock 9`, so the lock is
  held for the whole sync. Builds/patches that use `box_sh_locked` simply block
  until it finishes. `doctor.sh` probes the lock **non-blockingly**.
- Re-running is resumable: an interrupted sync continues where it stopped.
  `scripts/sync.sh` refuses to start a second job while one is running
  (`--force` overrides) and `--wait` still works on a running job.
- `manifests/*.xml` from this repo is rsynced to `$REMOTE_ROOT/manifests` and
  mirrored **exactly** into `$REMOTE_SRC/.repo/local_manifests/` before every
  sync (`scripts/remote/manifests.sh`): files deleted here are also removed
  there, so `repo` never keeps applying a stale project definition.
- While a job is running, `scripts/sync.sh --force` restarts it (the old tmux
  session is killed and a fresh sync starts); without `--force` it refuses.
- The job name is `sync`; `scripts/remote/job.sh status sync` reports it.

## Remote jobs (`scripts/remote/job.sh`)

Every long remote command runs detached in tmux inside the box, never in an
SSH session:

```bash
scripts/remote/job.sh start build 'cd ~/ashfall/src/lineage && lunch ...'
scripts/remote/job.sh status build
scripts/remote/job.sh log build -n 100     # or -f to follow
scripts/remote/job.sh wait build --timeout 3600   # exit 2 on timeout
scripts/remote/job.sh kill build
scripts/remote/job.sh list
```

State under `$REMOTE_ROOT/jobs/<name>/`:

| File | Meaning |
|---|---|
| `cmd.sh` | uploaded command (`bash`, `set -euo pipefail` prepended) |
| `status` | `running` -> `done` / `failed` / `killed` |
| `exit` | exit code of the command |
| `pid`, `started_at`, `finished_at` | bookkeeping |
| `log` | symlink (default: the job's own log; sync: `$REMOTE_LOGS/sync-*.log`) |

Exit codes are captured, so `job.sh wait` can gate a build pipeline. Jobs
survive SSH disconnects, but **not** a container restart (`podman` stop/reboot
kills the tmux server): re-run the job; sync resumes, builds restart.

## Doctor (`scripts/host/doctor.sh`)

Read-only health check you can run any time:

```bash
scripts/host/doctor.sh
```

Checks SSH reachability, CPU/RAM/disk, distrobox/podman, box reachability,
all apt deps + tools (`repo`, `tmux`, `flock`, `ccache`, `git-lfs`, `rsync`,
`schedtool`, `lzop`, `pngcrush`, `python3`), git identity, ccache config,
tree presence/size/project count, manifest branch, tree-lock state and the
`sync` job status. Exit code 1 means a real failure; warnings do not fail.

## Disk budget

A cold depth-1 sync of LineageOS 24.0 lands at ~160 GB on disk including
`.repo/` (~40 GB for the checkout itself), plus ~150 GB for `out/` and up to
80 GB for `ccache`. Keep at least 200 GB free before a build (`doctor.sh` fails
below 200 GB free).
