# Manual release workflow

Normal releases are built locally, installed and verified file-by-file, then uploaded
with `gh release create`/`gh release upload`. Pushing a version tag must not start a
GitHub Actions build or overwrite those verified assets.

`.github/workflows/release.yml` is kept only as a manual verification/emergency route.
It can build the Windows Rust DLL, both Java JARs, and the `en-US` / `zh-Hans`
installable ZIPs, but it is never triggered by tag pushes.

## Triggers

- Run the workflow manually with `dry_run=true` (the default) to build and retain
  workflow artifacts without creating or changing a Release.
- Run it manually with `dry_run=false` only for an intentional emergency publish. The
  tag must start with `v` and match `sector_bourse/build.gradle`; the workflow can
  create a missing tag at the checked-out commit.

Manual runs use the `prerelease` input. An existing Release is updated by uploading
assets with `--clobber`, so do not use this route after a verified local release.

Prerelease tags such as `v0.9.12-preview` are published with the title suffix
`[Pre-release / 测试版]` and a warning that the build has not passed the real-game test
plan, is test-only, and must not be used with a formal save. Stable tags do not receive
that warning.

## Private Starsector API input

The original `starfarer.api.jar` is not stored in this repository. The workflow reads it
from the separate private repository `DCRimbaud/SectorBourse-build-deps` using the
`BUILD_DEPS_SSH_KEY` Actions secret (read-only Deploy Key). The dependency checkout
contains:

- `starfarer.api.jar`
- `manifest.json` with `gameVersion` and the expected `sha256`

The workflow verifies the manifest and SHA-256 before Gradle runs. Never add the game JAR
to the public source repository or convert this dependency into a public artifact.

## Outputs

- `SectorBourse-<version>-en-US.zip`
- `SectorBourse-<version>-zh-Hans.zip`
- `SHA256SUMS.txt`

The two ZIPs use the same `id = "sector_bourse"` and are alternative installations; only
one should be installed at a time.
