# Contributing

Thanks for helping! The short version:

1. Fork, create a branch, make your change.
2. `mvn verify` must pass. It needs a running Docker daemon (integration tests start real Postgres and MinIO
   containers). `mvn test` runs the fast unit tests only.
3. Add tests for new behaviour. Use only fictional data and `example.com` domains in tests and examples.
4. Keep code, comments and commit messages in English. Small, focused pull requests are easiest to review.

## Adding a check

Implement `Check`, and register a `CheckProvider` bean that creates it from a `checks:` entry
(see `BuiltInCheckProvider`). Adding a notifier or a backup source works the same way via `Notifier` /
`BackupSource`.
