# Supply chain: vendor SDKs, permissions, the development machine

The camera SDKs LibreTherm links come from module vendors and, now and then, from users who
send a newer one. A tampered SDK would run inside the app with the app's permissions and go
out signed with LibreTherm's key. Four things keep that in check (since 2.17.20;
`PLAN_SUPPLY_CHAIN.md`).

## 1. No INTERNET permission

The app holds no INTERNET permission, so Android refuses every socket the app opens, its own
code and the vendor libraries alike: nothing in the app can send data off the phone. The one
feature that needed it, the in-app download of a Thermal SR model for another camera, is gone;
a package from the `sr-models` release is loaded with **Load SR model (.zip)…** instead.

Some vendor libraries can make network calls (12-16 scan: the OpenSSL inside the AC020 SDK's
`libencrypt_comm.so`, the porting layer of Guide's `libguide_sdk_zm04c.so`); none has a host
or address written into it, and without the permission those calls fail.

## 2. Vendor hash list — `android2/vendor-blobs.sha256`

Every `.aar`, `.so`, `.a` and `.jar` under `app/libs/`, `lib/`, `app/src/main/jniLibs/` and
`app/qnn/jniLibs/` is listed with its SHA-256 and where it came from. The `verifyVendorBlobs`
task runs before every build and stops it on a file that changed or is not listed. Files not
in git (the MAG160 SDK, the Qualcomm runtime) are checked when present.

Packaging only copies these files into the APK: their code runs on the phone, not on this
machine. An AAR has two ways to run code during the build itself, a `lint.jar` (lint loads
its checks in `lintVital`, part of `assembleRelease`) and an annotation processor; none of the
vendor SDKs carries either (12-16), and the same task stops the build if one turns up in an
`.aar` or `.jar`, listed or not.

**When an SDK arrives** (from a vendor or a user):
1. Unpack it in the sandbox, never on the host (section 4). The libraries themselves do not
   run when unpacked; what can run is everything else such a zip tends to hold: a demo
   project (opening it in Android Studio runs its Gradle scripts and `gradle-wrapper.jar`),
   an `.exe`, an installer, a script.
2. Compare it with a copy from somewhere else: the vendor's download page, or the same
   library inside the vendor's own app (`lib/arm64-v8a/` of its APK). A match means it is
   the vendor's file; no match, or no second copy, means it is the sender's word only.
3. Read it, still in the sandbox: what the AAR's manifest asks for, what the `.so` files
   import (`readelf --dyn-syms -W x.so | grep UND`: `socket`, `connect`, `exec*`, `system`),
   the host names and addresses in `strings`, and how all of that differs from the version
   it replaces.
4. Only then copy it in and put its hash and source in the list, in the same commit.

## 3. Permission list — `android2/app/permissions.txt`

The `check<Variant>Permissions` task compares the merged manifest (the app's own plus what
every library adds) with this list before `assemble`/`install`, and stops the build on any
difference; INTERNET gets its own message. A new library asking for a permission therefore
shows up at build time, not after release. Add a line only once you know which library asks
and why (`app/build/outputs/logs/manifest-merger-release-report.txt` names it).

## 4. The development machine and the release key

Whoever holds the release key can publish an update that installs over every LibreTherm, so
the key is the bigger prize than the APK. The vendor libraries cannot reach it: packaging does
not run them (section 2), and the desktop app runs the MAG160 SDK under an emulator whose
every outside call is a stub of ours. What does run on this machine with your rights:

- whatever comes with an SDK besides the libraries (demo projects, `.exe`, scripts);
- the Gradle plugins and Maven libraries of every build (AGP, Kotlin, AndroidX, LiteRT).
  Gradle hands `~/.gradle/gradle.properties` to every build, so a poisoned one could read
  passwords kept there in plain text;
- any other program on the machine.

- **Unknown SDKs go into the sandbox**: `tools/sdk_sandbox.sh <folder> [command]` runs the
  command under bubblewrap with no network, no home directory, an empty environment, and only
  that folder writable (it refuses your home or a folder among your keys). Vendor `.exe`
  files and installers are never run on the host.
- **The release key stays in plain text**, by choice (12-16): `~/keys/libretherm-release.p12`
  with its two passwords in `~/.gradle/gradle.properties`, used by `tools/sign_release.sh`.
  An encrypted vault (gpg, passphrase at every release) was tried and dropped: a passphrase
  to type at each release and to never lose weighed more than the gain. Anything in the list
  above can therefore copy the key; the sandbox and the hash checks are what keep foreign
  code from running.
- **Backup**: the keystore, its passwords and `~/keys/libretherm-release-lineage.bin` on
  offline storage. Without the key no future version can install over an installed
  LibreTherm.

## What this does not cover

A static read finds the obvious, not a library that looks up its functions or its strings at
run time. Maven dependencies (LiteRT, AndroidX, XZ for Java) are fetched by Gradle without hash pinning,
and the desktop app's MAG160 SDK is supplied by each user and runs under the emulator. The
release key is not protected against a program that already runs with your rights (section 4).
