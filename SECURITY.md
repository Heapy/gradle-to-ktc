# Security

Report vulnerabilities privately through [GitHub security advisories](https://github.com/Heapy/gradle-to-ktc/security/advisories/new). Include the converter version, operating system, Gradle and KTC versions, a minimal reproducer and the impact. Remove credentials, private repository URLs and source code you cannot share. Use public issues for ordinary conversion differences.

## Running a migration

* Use a trusted build or a disposable environment without production credentials. Gradle configuration can run arbitrary project code. This includes `inspect` and a live `convert --dry-run`. Verification executes Gradle and KTC builds, plugins and tests.
* Review build logic and wrappers before executing a downloaded project. Replay with `convert --from-snapshot` avoids Gradle execution but still reads project files. Review the generated build before running it.
* Choose a new output directory. Review sources, resources, generated configuration, reports and logs before sharing or committing them. Secret filtering cannot recognize every credential or private value.
* Download artifacts from [Heapy releases](https://github.com/Heapy/gradle-to-ktc/releases), and verify [checksums and provenance](docs/distribution.md). Treat mirrors and writable launcher caches as trusted inputs. Keep the cache private.

The CLI does not send source code to a model service. If you use the optional skill, your agent's normal permissions, network access and data handling apply.
