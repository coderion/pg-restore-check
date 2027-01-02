# Changelog

## [1.9.2](https://github.com/coderion/pg-restore-check/compare/v1.9.1...v1.9.2) (2027-01-02)


### Documentation

* link to mongo-restore-check in README ([1a5a91b](https://github.com/coderion/pg-restore-check/commit/1a5a91b1a1c01d7b14b3fd8b95417c5c31541c24))

## [1.9.1](https://github.com/coderion/pg-restore-check/compare/v1.9.0...v1.9.1) (2026-12-29)


### Bug Fixes

* port image build, Dependabot and documentation fixes from mongo-restore-check ([#64](https://github.com/coderion/pg-restore-check/issues/64)) ([9a2e98a](https://github.com/coderion/pg-restore-check/commit/9a2e98ab2cb13ac11fecae4791d26429adea585f))

## [1.9.0](https://github.com/coderion/pg-restore-check/compare/v1.8.1...v1.9.0) (2026-12-29)


### Features

* initial release ([20d087b](https://github.com/coderion/pg-restore-check/commit/20d087bb14903655160ee9c1d4436b8a90acf34b))


### Bug Fixes

* wait until the exec tunnel stops listening on close ([64bb944](https://github.com/coderion/pg-restore-check/commit/64bb9441a448ddacfb7111574ef5c1a5c741c544))
* wait until the exec tunnel stops listening on close ([8000f1e](https://github.com/coderion/pg-restore-check/commit/8000f1e417cf450f4e014d988e10f19ab465e087))

## [1.8.1](https://github.com/coderion/pg-restore-check/compare/v1.8.0...v1.8.1) (2026-12-28)


### Bug Fixes

* pin the age build, build the image in pull requests and ship the age licences ([818d130](https://github.com/coderion/pg-restore-check/commit/818d130776f06e494052199c706a0f97abc1a54b))
* remove known vulnerabilities from the Docker image ([418a11c](https://github.com/coderion/pg-restore-check/commit/418a11c4068c15b736506a5814336e1871f23579))

## [1.8.0](https://github.com/coderion/pg-restore-check/compare/v1.7.0...v1.8.0) (2026-12-28)


### Features

* run the database container without a network ([e855ed0](https://github.com/coderion/pg-restore-check/commit/e855ed01d3025fac7e633e73d2154dfadedf48a6))
* run the database container without a network ([3c18cce](https://github.com/coderion/pg-restore-check/commit/3c18cce4c0febad94abc866709395d0c1ba25736))


### Bug Fixes

* address review findings of the no-network database container ([3e330b7](https://github.com/coderion/pg-restore-check/commit/3e330b7b98a39d93a3600d3719df63724632a92d))
* keep the server running when a tunnel connection ends ([c1cd6fa](https://github.com/coderion/pg-restore-check/commit/c1cd6fa038e5620f2dc4da8b88f274730fdf56d0))

## [1.7.0](https://github.com/coderion/pg-restore-check/compare/v1.6.0...v1.7.0) (2026-12-28)


### Features

* default to the local source in /backups ([c093f34](https://github.com/coderion/pg-restore-check/commit/c093f348a1a7fa180a30b834f235bc72225a0512))
* default to the local source in /backups ([b8fce06](https://github.com/coderion/pg-restore-check/commit/b8fce06d9b43bf890111c2b5c79fa9fffca76a91))


### Bug Fixes

* do not check local files when a remote source has no type ([8d94a78](https://github.com/coderion/pg-restore-check/commit/8d94a784e9d9d69c5d4c4e52fc955a6362366a9a))

## [1.6.0](https://github.com/coderion/pg-restore-check/compare/v1.5.0...v1.6.0) (2026-12-28)


### Features

* notifications by Slack, e-mail and generic webhook ([6b1f4de](https://github.com/coderion/pg-restore-check/commit/6b1f4dec887daadd37e5f6805a323d755baf63c0))
* notifications by Slack, e-mail and generic webhook ([cd4341c](https://github.com/coderion/pg-restore-check/commit/cd4341ceb1afce34fd153b4104163b49e39d8ce4))


### Bug Fixes

* harden notification delivery, error messages and the plain http webhook ([0d11cf8](https://github.com/coderion/pg-restore-check/commit/0d11cf858aaef8b5cc2b90ae5814084f11846aa4))

## [1.5.0](https://github.com/coderion/pg-restore-check/compare/v1.4.0...v1.5.0) (2026-12-28)


### Features

* copy the backup into the restore container instead of bind-mounting it ([fb5f227](https://github.com/coderion/pg-restore-check/commit/fb5f2273399a76b594ee208899ac385b5b1afade))
* copy the backup into the restore container instead of bind-mounting it ([07d8820](https://github.com/coderion/pg-restore-check/commit/07d8820a74479600501d3348db7025f20b50c51b))


### Bug Fixes

* fail on incomplete backup copies, bound the copy time and copy only the needed WAL ([4823a12](https://github.com/coderion/pg-restore-check/commit/4823a125e0acd7c8827d9e3b3f3a41e4291fc479))


### Documentation

* simplify the Quick Start ([db9bb86](https://github.com/coderion/pg-restore-check/commit/db9bb86c1d3ea5b1c5b94828c1313d492c270e66))

## [1.4.0](https://github.com/coderion/pg-restore-check/compare/v1.3.0...v1.4.0) (2026-12-28)


### Features

* fail on truncated plain SQL and tar dumps and on backups without tables ([a420320](https://github.com/coderion/pg-restore-check/commit/a420320f2cbce659422d823c5b458ee0760bf5cf))

## [1.3.0](https://github.com/coderion/pg-restore-check/compare/v1.2.1...v1.3.0) (2026-12-28)


### Features

* add shm-size per target, default 256MB ([b446202](https://github.com/coderion/pg-restore-check/commit/b446202806412208da95ba3d0fe90cca784677c5))
* add shm-size per target, default 256MB ([e783d70](https://github.com/coderion/pg-restore-check/commit/e783d70de9fc360436b7928d5da07cfe7e104158))


### Bug Fixes

* reject shm-size below 1MB and document its format ([936d8f4](https://github.com/coderion/pg-restore-check/commit/936d8f4e05147617ff77af817a5d24b26eb3f392))

## [1.2.1](https://github.com/coderion/pg-restore-check/compare/v1.2.0...v1.2.1) (2026-12-23)


### Documentation

* replace the story gif ([5d20918](https://github.com/coderion/pg-restore-check/commit/5d20918be6b111ab419cf1d10b50354923f7e672))
* replace the story gif ([55e2e1e](https://github.com/coderion/pg-restore-check/commit/55e2e1e4c91e8ac54527f50ce65e39522e6a36d6))

## [1.2.0](https://github.com/coderion/pg-restore-check/compare/v1.1.0...v1.2.0) (2026-12-23)


### Features

* restore gzip-compressed dumps ([e41f4ed](https://github.com/coderion/pg-restore-check/commit/e41f4ed9ed404c482ce07f66a61e4a8c2865796a))

## [1.1.0](https://github.com/coderion/pg-restore-check/compare/v1.0.1...v1.1.0) (2026-12-23)


### Features

* verify pg_basebackup backups with point-in-time recovery from WAL ([37569b9](https://github.com/coderion/pg-restore-check/commit/37569b9d928ac1b273c5a8b7704126232693b4e0))
* verify pg_basebackup backups with point-in-time recovery from WAL ([d9ecf67](https://github.com/coderion/pg-restore-check/commit/d9ecf678bc249a2416dffec6a4b9419c10d1858f))

## [1.0.1](https://github.com/coderion/pg-restore-check/compare/v1.0.0...v1.0.1) (2026-12-22)


### Documentation

* add a report screenshot, Docker badges and a cron script comparison to the README ([af09246](https://github.com/coderion/pg-restore-check/commit/af09246fc9ab8adfcfbd5982989c06c03696effe))
* add a report screenshot, Docker badges and a cron script comparison to the README ([14f9397](https://github.com/coderion/pg-restore-check/commit/14f9397723b02d05134ae955f71ccf1e2233db5d))

## [1.0.0](https://github.com/coderion/pg-restore-check/compare/v0.12.0...v1.0.0) (2026-12-22)


### Miscellaneous Chores

* release 1.0.0 ([c5c1215](https://github.com/coderion/pg-restore-check/commit/c5c1215f9e028980eb22a34c558388cc0fb04e7b))

## [0.12.0](https://github.com/coderion/pg-restore-check/compare/v0.11.0...v0.12.0) (2026-12-22)


### Features

* **web:** add a web UI with run history and report retention ([#15](https://github.com/coderion/pg-restore-check/issues/15)) ([08b1aa3](https://github.com/coderion/pg-restore-check/commit/08b1aa39c3f0afdf7f9557d2d184f0ac15620310))

## [0.11.0](https://github.com/coderion/pg-restore-check/compare/v0.10.1...v0.11.0) (2026-12-22)


### Features

* **source:** decrypt age-encrypted backups with source.decryption ([e288535](https://github.com/coderion/pg-restore-check/commit/e2885359e520e4d0d63edfd5608c1d802d742d77))
* **source:** decrypt age-encrypted backups with source.decryption ([12cc587](https://github.com/coderion/pg-restore-check/commit/12cc587b345d7a24358621483753278287e6fe73))

## [0.10.1](https://github.com/coderion/pg-restore-check/compare/v0.10.0...v0.10.1) (2026-12-22)


### Bug Fixes

* **deps:** bump bouncycastle, httpclient5, httpcore5 and guava to fix known CVEs ([83304a6](https://github.com/coderion/pg-restore-check/commit/83304a6a146fb3317b3745e7eeeaf8513010e44e))
* **deps:** bump bouncycastle, httpclient5, httpcore5 and guava to fix known CVEs ([244bba2](https://github.com/coderion/pg-restore-check/commit/244bba2c59928d2d09fc528c7f5a83858706bd81))

## [0.10.0](https://github.com/coderion/pg-restore-check/compare/v0.9.2...v0.10.0) (2026-12-22)


### Features

* **metrics:** expose row counts of configured tables as pg_restore_check_table_rows ([2faf769](https://github.com/coderion/pg-restore-check/commit/2faf7698b06106a264ee189593e3cb1ba4c44c51))


### Bug Fixes

* **ci:** drop the component name from release-please tags so they are plain vX.Y.Z ([653dd33](https://github.com/coderion/pg-restore-check/commit/653dd339dcf297a965dce7372e2daeb5a9e5ed82))


### Documentation

* use the Docker Hub image in the quick start and link sample reports ([6782f75](https://github.com/coderion/pg-restore-check/commit/6782f754204d2ceab27b11e5da8986e367a40047))
* use the Docker Hub image in the quick start and link sample reports ([18f95ea](https://github.com/coderion/pg-restore-check/commit/18f95ead41ab595f8ac185e352a533a219083ae0))

## [0.9.2](https://github.com/coderion/pg-restore-check/compare/pg-restore-check-v0.9.1...pg-restore-check-v0.9.2) (2026-12-22)


### Documentation

* use the Docker Hub image in the quick start and link sample reports ([6782f75](https://github.com/coderion/pg-restore-check/commit/6782f754204d2ceab27b11e5da8986e367a40047))
* use the Docker Hub image in the quick start and link sample reports ([18f95ea](https://github.com/coderion/pg-restore-check/commit/18f95ead41ab595f8ac185e352a533a219083ae0))
