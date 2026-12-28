# Changelog

## [0.2.2](https://github.com/Cloudeko/cloudeko-supervisor/compare/v0.2.1...v0.2.2) (2026-12-28)


### Fixes

* the windows binary builds with graalvm community 25.6 ([2cc8277](https://github.com/Cloudeko/cloudeko-supervisor/commit/2cc827753f89894a730ac161df63746e55ceac28))

## [0.2.1](https://github.com/Cloudeko/cloudeko-supervisor/compare/v0.2.0...v0.2.1) (2026-12-24)


### Fixes

* the native image uses the settings of cloudeko-parent ([75cd235](https://github.com/Cloudeko/cloudeko-supervisor/commit/75cd235cf5fdb1790f85e5e2a5971687284b2869))

## [0.2.0](https://github.com/Cloudeko/cloudeko-supervisor/compare/v0.1.0...v0.2.0) (2026-12-19)


### Features

* a process restarts after it exits, by its restart policy ([6d5c4eb](https://github.com/Cloudeko/cloudeko-supervisor/commit/6d5c4eb2e3be8a9aa7fba9a8a5da92721a582f93))

## 0.1.0 (2026-12-19)


### Features

* cloudeko-supervisor runs processes and keeps their logs ([cf6dd25](https://github.com/Cloudeko/cloudeko-supervisor/commit/cf6dd250a429db9dfe43bfc79e3f423448240c67))
* cloudeko-supervisor starts the services of services.yaml ([72837ea](https://github.com/Cloudeko/cloudeko-supervisor/commit/72837ea63bcbc57cd71626e96c5e1be14de6258e))


### Fixes

* a line of a process ends at a newline or a carriage return and newline ([446e668](https://github.com/Cloudeko/cloudeko-supervisor/commit/446e668e38670e503e13e67939d692d4d937c870))
* a process starts without blocking the event loop ([a798647](https://github.com/Cloudeko/cloudeko-supervisor/commit/a798647d02839a946bdf1ff8ebeac35f191d0314))
* a program that exits at once starts ([c2739be](https://github.com/Cloudeko/cloudeko-supervisor/commit/c2739beaa249340ba1964c6f08ca7df10022b64a))


### Dependencies

* update dependency dev.cloudeko:cloudeko-parent to v0.1.1 ([#2](https://github.com/Cloudeko/cloudeko-supervisor/issues/2)) ([8bc52cd](https://github.com/Cloudeko/cloudeko-supervisor/commit/8bc52cdc3d2a72dfe52f36bbbca3a35ca64918f0))
