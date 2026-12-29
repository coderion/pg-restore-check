# Contributing

Thanks for helping! The short version:

1. Fork, create a branch, make your change.
2. `mvn verify` must pass. It needs a running Docker daemon (integration tests start real Postgres and MinIO
   containers). `mvn test` runs the fast unit tests only.
3. Add tests for new behaviour. Use only fictional data and `example.com` domains in tests and examples.
4. Keep code, comments and commit messages in English. Small, focused pull requests are easiest to review.
5. Format code with `mvn spotless:apply`. The build runs `spotless:check` first, so unformatted code fails
   `mvn verify` (and CI) before any test starts.

## Commit messages

We use [Conventional Commits](https://www.conventionalcommits.org/): `<type>(<optional scope>): <description>`,
imperative mood, lower case, no trailing full stop, up to about 72 characters. Types: `feat`, `fix`, `docs`, `style`,
`refactor`, `perf`, `test`, `build`, `ci`, `chore`. Mark breaking changes with `!` (`feat!: ...`) or a
`BREAKING CHANGE:` footer. Examples:

```
feat(source): add SFTP backup source
fix(http): do not send the auth header on cross-origin redirects
build: add spotless-maven-plugin
```

## Adding a check

Implement `Check`, and register a `CheckProvider` bean that creates it from a `checks:` entry
(see `BuiltInCheckProvider`). Adding a notifier or a backup source works the same way via `Notifier` /
`BackupSource`.

## Releasing the Docker image

Releases are managed by release-please: it keeps a release PR open on `master`, built from the
[Conventional Commits](https://www.conventionalcommits.org/) since the last release. Merging the PR
`chore(master): release X.Y.Z` creates the `v*` tag and the GitHub release, and the `docker-publish` workflow publishes
`coderion/pg-restore-check` to Docker Hub. The `-SNAPSHOT` PR that follows only raises the version and publishes
nothing. A version tag pushed by hand publishes an image too.

For example, the tag `v1.0.0` produces the image tags `1.0.0`, `1.0`, `1` and `latest` (linux/amd64 and linux/arm64). One-time
setup: add the repository secrets `DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` (a Docker Hub access token with
read & write scope, never the account password). Running the workflow by hand from the Actions tab on a branch
publishes only an `sha-<commit>` tag; run on a version tag, it publishes that version's tags again and may move `latest`
back to it.
