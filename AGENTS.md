# AGENTS.md

- Run every build and test on the AWS remote host (`aws`), through `./dev` or over SSH; see
  [docs/BUILD_MUTAGEN.md](docs/BUILD_MUTAGEN.md).
- Do not build or test on the laptop. If `aws` cannot be reached, stop and ask the user; do not
  fall back to local builds.
- The local repository is the source of truth. Mutagen syncs it to `aws:~/keepick-dev` with
  `./dev setup`; use `./dev status` to check the sync.
- Use `./dev android`, `./dev android release`, `./dev core`, `./dev daemon` or `./dev all`.
  Artifacts download to `build/remote-artifacts/`.
- Keep signing files, `local.properties` and keystores out of git and out of the Mutagen sync.
- Do not modify GitHub Actions workflows unless explicitly requested.
