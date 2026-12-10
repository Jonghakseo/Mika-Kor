# Sandbox native programs: origin, licenses and source release

Mika's sandbox carries three executables, all in `app/src/main/jniLibs/arm64-v8a/`, installed with the APK into `nativeLibraryDir`.
Mika only runs them as child processes and does not link them.

| File | What it is | Origin | Version | License |
|---|---|---|---|---|
| `libproot.so` | PRoot itself, statically linking talloc | PRoot: the `proot` source package in `sources.lock`, plus `patches/proot-*.patch`; talloc: the `talloc` source package in `sources.lock`, only `talloc.c` compiled, unmodified | PRoot 5.4.0, talloc 2.4.3 | GPL-2.0-or-later (PRoot), LGPL-3.0-or-later (talloc) |
| `libproot_loader.so` | PRoot's loader (static, `-nostdlib`) | The same PRoot source package | 5.4.0 | GPL-2.0-or-later |
| `libmikarun.so` | Mika's sandbox launcher (timeouts, network cutoff, cleanup, pseudo-terminal) | `app/src/main/cpp/mikarun/mikarun.c` | Follows Mika | MIT |

The full license texts and copyright notices (`licenses/THIRD_PARTY_NOTICES.md`) are all in `licenses/` at the repository root.

## The bundled runtime environment

The runtime environment (Alpine 3.22 minimal root filesystem + packages such as Python and Node) ships with the APK, at
`app/src/main/assets/runtime/rootfs.tar.xz`. The first time Mika starts on the phone, it is extracted in the background to `files/sandbox/rootfs`, without network access.

- `runtime/sources.lock`: the URL and SHA-256 of the minimal root filesystem, and for every package its repository, version, APKINDEX checksum and the SHA-256 of the `.apk`.
- `runtime/pip-requires.lock`: the wheels to bake into `site-packages` (name, version, file name, download URL, SHA-256, license). At build time each SHA-256 is checked
  and the wheel is then unpacked directly without running pip, so neither offline use nor rebuilding depends on PyPI; after changing the Python minor version, re-resolve according to each wheel's own tags. Like `sources.lock`, this file
  is a required build input, and the build fails without it. The lock must list all runtime dependencies of these wheels: for the runtime environment's Python and platform, the build evaluates in each wheel's
  `METADATA` the `Requires-Dist` entries (counting only those without an extra), and fails if one is missing, a version does not fit, or two dist-info copies of the same name appear,
  because unpacking a wheel does not install dependencies the way pip does. Wheels are also code shipped with the APK, so `license` is a required build field (it records the license declared by the wheel's
  own `METADATA`): for wheels licensed under GPL/LGPL/MPL, `runtime-sources.py` fetches the sdist of the same version and puts it into the source package.
- `build-runtime.py`: downloads and verifies according to `sources.lock`, then assembles `rootfs.tar.xz`. It never runs apk: it unpacks packages following apk's layout,
  and writes `/lib/apk/db/installed` from the packages' signed metadata, so the database seen by apk inside the runtime environment is consistent.
  Every `.apk` is checked: the SHA-256 in the lock file, its own RSA signature (public keys taken from the pinned minimal root filesystem), the control segment checksum matching APKINDEX,
  and the data segment matching `datahash` in the signed `.PKGINFO`. Install scripts and triggers that would execute on the phone must each be listed in `SCRIPTS_NOT_RUN`
  (pinned by the SHA-256 of their content, with a note on why not running them is still correct), otherwise the build fails.
  It also generates `app/src/main/java/com/wangzan101/mika/cap/sandbox/BundledRuntime.kt` (version, SHA-256, size) and
  `app/src/main/assets/runtime/packages.json` (all packages, versions, licenses; the app's open-source licenses page is generated from it).
- The output is byte-for-byte reproducible:

```bash
python3 tools/sandbox/build-runtime.py --resolve   # after changing the Alpine minor version or packages, re-resolve dependencies and rewrite runtime/sources.lock
python3 tools/sandbox/build-runtime.py             # generate rootfs.tar.xz, BundledRuntime.kt, packages.json
python3 tools/sandbox/build-runtime.py --check     # regenerate and compare with the outputs in the repository; exit 1 if they differ or an output is missing
```

`WANT` in `build-runtime.py` must match `SANDBOX_PACKAGES` in core (checked by `BundledRuntimeTest`).

`--resolve` computes the dependency closure from the branch index. When the minimal root filesystem is older than the index, that package in the runtime environment is still the root filesystem's version
(an `apk` entry in the lock file cannot replace a package that comes with the root filesystem), so when some package requires its exact version, `--resolve` fails outright
and points out which minirootfs version to switch to.

The runtime environment includes `tzdata`. Every time a command is started, `ProcRunner.env` writes the phone's current IANA time zone into `TZ`,
so that the local time of the command line, Python and Node matches the phone, keeping daylight saving time and historical offset rules; after the phone switches time zones, the next command follows.

## Files

- `sources.lock`: each line is `name version URL SHA-256`. Both compiling and building the source package use only the source packages listed here, and the SHA-256 is checked first after download.
- `patches/`: changes to the upstream sources, file name `<name>-<number>-<description>.patch`, applied in file name order with `patch -p1`. A patch follows the license of the component it modifies.
  - `proot-0001-exitkill.patch`: adds `PTRACE_O_EXITKILL` to PRoot's trace options. That way, when PRoot exits (even when killed by SIGKILL), the kernel kills all traced processes, and commands in the sandbox do not keep running in the background.
  - `proot-0002-seccomp-trap-enosys.patch`: the seccomp policy Android installs for apps sends SIGSYS for new system calls (io_uring, clone3, faccessat2, epoll_pwait2, rseq and others), and takes priority over any filter installed later, so a program in the sandbox is killed as soon as it probes for one. At the signal stop of such a SIGSYS (`si_code == SYS_SECCOMP`), PRoot changes the return value to `-ENOSYS` and cancels the signal, so the program takes its own fallback; on arm64, faccessat2 carrying only `AT_EACCESS` is reissued as faccessat (in an app process the real and effective identities are always the same, so the two are equivalent), and the permission decision is still made by the kernel.
  - `proot-0003-arm64-new-path-syscalls.patch`: PRoot 5.4.0's arm64 call number table only goes up to statx (291), so PRoot cannot recognize calls added after it; when the platform allows them, they reach the kernel with untranslated paths and are executed against host paths (for example, musl's `faccessat(…, AT_EACCESS)` tries faccessat2 first and checks the wrong file). These numbers are added and put into PRoot's seccomp trace list: faccessat2 and fchmodat2 get path translation just like faccessat and fchmodat; execveat (which would bypass the execve handling), openat2 (its `RESOLVE_*` rules target the directory tree inside the sandbox), io_uring_setup (path operations do not go through system calls), the new mount interfaces (open_tree, move_mount, fspick, mount_setattr, open_tree_attr), *xattrat such as setxattrat, and file_getattr/file_setattr all return `-ENOSYS`, so the caller falls back to the older calls, which PRoot translates normally. It also fixes the out-of-bounds check in the table lookup (`index > length` changed to `>=`).
  - `proot-0004-link2symlink-fstat-nonfile.patch`: when fstat returns, the link2symlink extension lstats the descriptor's `/proc` link as a path; for pipes, sockets and the like (`pipe:[…]`) that lstat fails, and the original code then went on to read an uninitialized stat structure, so depending on leftover values on the stack it sometimes turned a successful fstat into -1 (EPERM). Programs that check the standard descriptors at startup (node aborts outright) therefore failed randomly. Now nothing is done when lstat fails; the `" (deleted)"` suffix is checked only after the link has been read; when the link target has disappeared, -errno is returned instead of -1.
- `build-native.sh`: downloads the sources from `sources.lock`, checks SHA-256, applies the patches, and cross-compiles the three programs with NDK 28.2.13676358 (API 30).

## Reproducing the build

```bash
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.2.13676358
tools/sandbox/build-native.sh           # compile and overwrite the outputs in app/src/main/jniLibs/arm64-v8a/
tools/sandbox/build-native.sh --check   # only recompile and compare SHA-256 with the outputs in the repository; exit 1 if they differ
```

Compilation maps path prefixes and writes no build-id, so outputs built with the same NDK are byte-for-byte identical. Use `--check` to confirm that the binaries in the repository really come from these sources.

## Releasing the source package together with the APK

Every time an APK is released, the source packages listed in `sources.lock`, `patches/`, the build scripts and the licenses must be packed into `mika-<version>-gpl-sources.tar.gz` and put on the same release page as the APK. Run from the repository root:

```bash
set -euo pipefail   # stop if any step fails, so no package with missing sources is produced
VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
NAME=mika-$VERSION-gpl-sources
OUT=build/gpl-sources/$NAME
rm -rf "$OUT" && mkdir -p "$OUT"
while read -r name version url sum; do
  case "$name" in ''|'#'*) continue ;; esac
  curl -fsSL "$url" -o "$OUT/$name-$version.tar.gz"
  echo "$sum  $OUT/$name-$version.tar.gz" | shasum -a 256 -c -
done < tools/sandbox/sources.lock
cp -R tools/sandbox/patches tools/sandbox/sources.lock tools/sandbox/build-native.sh tools/sandbox/README.md "$OUT/"
cp licenses/GPL-2.0.txt licenses/GPL-3.0.txt licenses/LGPL-3.0.txt "$OUT/"
# every GPL/LGPL/MPL package in the runtime environment: Alpine's build recipe (pinned to the aports commit recorded for the package) and the upstream sources, each checked against SHA-512;
# for copyleft wheels baked into site-packages (license recorded in runtime/pip-requires.lock), fetch the sdist of the same version and check it against PyPI's SHA-256
python3 tools/sandbox/runtime-sources.py "$OUT/runtime"
cp tools/sandbox/build-runtime.py tools/sandbox/runtime-sources.py app/src/main/assets/runtime/packages.json "$OUT/runtime/"
cp -R tools/sandbox/runtime "$OUT/runtime/lock"
COPYFILE_DISABLE=1 tar -czf "build/gpl-sources/$NAME.tar.gz" -C build/gpl-sources "$NAME"
```

This produces `build/gpl-sources/mika-<version>-gpl-sources.tar.gz`. Before uploading, take a look with `tar -tzf` to confirm that it contains the two source packages, `patches/`,
and under `runtime/` a directory for every GPL/LGPL/MPL package, a directory for every copyleft wheel, and `runtime/SOURCES.txt` (sources such as gcc are large; the whole package is roughly several hundred MB).

<!-- Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md. -->
