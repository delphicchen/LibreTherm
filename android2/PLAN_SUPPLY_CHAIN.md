# Supply chain hardening (2026-12-16)

Vendor SDKs reach us from module vendors and from users; a poisoned one would run inside
the app with its permissions, signed with our key. A read-only scan of every vendor binary
(12-16: 58 arm64 .so, 7 AARs) found nothing suspicious: the network imports come from the
OpenSSL inside Tiny2C's `libencrypt_comm.so` and the porting layer of Guide's
`libguide_sdk_zm04c.so`, no host or IP is written into any of them, and `EloHelper` only runs
`mount`. A static scan cannot prove a binary clean, so the user picked (items 1, 4, 5 of the
review) plus dropping the INTERNET permission. How-to: `docs/SUPPLY_CHAIN.md`.

## Steps
1. **No INTERNET** — remove the permission and the only code that used it, the `sr-models`
   download (`SrModelDownloader.kt`, `checkSrRemote`/`downloadSrModel` in `SrModels.kt`, its
   drawer block and strings ×3). Importing a model package stays. Without the permission
   Android refuses every socket the app opens, vendor code included.
2. **Vendor hash list** — `vendor-blobs.sha256` (sha256, path, source per group); the
   `verifyVendorBlobs` task runs before every build and stops it on a changed or unlisted
   `.aar/.so/.a/.jar` under `app/libs`, `lib`, `app/src/main/jniLibs`, `app/qnn/jniLibs`.
   Listed files not in git (MAG160 SDK, QNN) are checked when present.
3. **Permission list** — `app/permissions.txt`; a task per variant compares the merged
   manifest with it before `assemble`, and names INTERNET outright if a library adds it.
4. **Dev machine** — `tools/sdk_sandbox.sh`: bwrap with no network and no home directory, for
   unpacking and reading an SDK someone sent; vendor .exe/installers never run on the host.
5. **Release key** — `tools/key_vault.sh`: the keystore and its passwords in one
   gpg-encrypted file (`~/keys/libretherm-release.vault.gpg`, AES-256, passphrase typed into
   pinentry at release time); `sign_release.sh` decrypts into a private RAM dir, signs, removes
   it, and the agent forgets the passphrase after the build. The plaintext keystore and the
   two password lines in `~/.gradle/gradle.properties` go only after the vault verifies and the
   user says so. No gocryptfs/LUKS: not installed (needs sudo); one encrypted file does the
   same job here.
6. Docs (README ×3 privacy line, CHANGELOG ×3, `sr_train/README.md` download notes), build
   both APKs, check the merged permissions with aapt2.

## Progress
- 12-16: plan written, branch `feat/supply-chain`.
- 12-16: steps 1–6 done, not committed. 2.17.20 (versionCode 104) builds; aapt2: no INTERNET,
  9 permissions. Both checks fail as they should (a changed hash; INTERNET put back) and pass on
  debug/beta. The listing found `lib/arm64-v8a/*.so` (Elo SDK, source of the MAG160 coresdk) —
  listed. Sandbox: no /home, no DNS/TCP, unzip + javap work, home and ~/keys refused. Vault
  tested end to end with a throwaway key (create, check, sign, RAM dir removed, wrong passphrase
  stops). Waiting on the user: `key_vault.sh create` + `check` with the real key (pinentry),
  offline backup, then removing the plaintext keystore and password lines.
- 12-16: `verifyVendorBlobs` also stops on build-time code in an `.aar`/`.jar` (`lint.jar`,
  annotation-processor or lint-registry service files), listed or not; none of the 7 vendor
  AARs has any. Tested with a copy of libirutils plus a `lint.jar` (stopped), then clean.
  SUPPLY_CHAIN.md now says packaging does not run vendor code; the key's real exposure is
  SDK extras (demo projects, exe), Gradle plugins/Maven libraries reading gradle.properties,
  and other programs.
- 12-16: user chose to keep the release key in plain text. Vault dropped: `sign_release.sh` and
  `build_release_apks.sh` back to main's version, `key_vault.sh` moved out of the repo to
  `~/.cache/mv_work/supply-chain/`; SUPPLY_CHAIN.md section 4 says the key is plain text by choice.
