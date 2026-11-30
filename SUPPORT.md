# Support

CompileFlow is maintained as an open source project. Use the channel that matches the kind of help you need so
maintainers can triage it quickly.

## Support Scope

Community support covers the documented features of the current `2.0.0-SNAPSHOT` main line. The latest published
GitHub release is `v1.2.0`; use the release tag for released artifacts and the main line for 2.0 development.
See [Supported Surfaces](docs/en/architecture/supported-surfaces.md) for product boundaries and
[SECURITY.md](SECURITY.md) for private vulnerability reporting.

## Where To Get Help

| Need                                 | Channel                                                                                                                                                |
| ------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------ |
| How-to questions and modeling advice | Search the [documentation](docs/README.md) and [existing issues](https://github.com/alibaba/compileflow/issues); no dedicated Q&A channel is available |
| Reproducible bugs                    | [Bug report issue form](https://github.com/alibaba/compileflow/issues/new?template=bug_report.yml)                                                     |
| Feature proposals                    | [Feature request issue form](https://github.com/alibaba/compileflow/issues/new?template=feature_request.yml)                                           |
| Documentation gaps                   | [GitHub Issues](https://github.com/alibaba/compileflow/issues) or a pull request                                                                       |
| Security vulnerabilities             | [GitHub Security Advisories](https://github.com/alibaba/compileflow/security/advisories/new)                                                           |

Do not report suspected vulnerabilities in public issues. Follow the private process
in [SECURITY.md](SECURITY.md).

## Before Opening An Issue

1. Search existing issues.
2. Check the relevant documentation under [docs/](docs/README.md).
3. Include the CompileFlow version or commit, Java version, operating system, process format, and the smallest
   reproduction you can provide.
4. For Workbench or Server issues, include the relevant browser errors, sanitized Server logs, execution target, and command or Docker profile used.
5. Before posting, remove credentials, Wait tokens, routing keys, personal data, and business payloads from logs, configuration, screenshots, and example definitions. Use synthetic values to reproduce the problem. Report suspected vulnerabilities privately.

## Response Expectations

Maintainers triage issues as time allows. Clear reproductions, targeted logs, and failing tests receive
priority. Commercial support and service level agreements are outside this repository's community support scope.
