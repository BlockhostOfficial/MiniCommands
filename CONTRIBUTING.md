# Contribute to MiniCommands

Contributions can fix behavior, improve documentation, or add focused tests.

## Before you start

Read [the support guide](SUPPORT.md) for questions and issue routing.
Search existing issues and pull requests. Discuss larger API, architecture, or dependency changes before implementation.

Work from `main` and target that branch in your pull request.
Keep each change focused. Avoid unrelated formatting and dependency updates.

## Prepare a checkout

Use the latest Java LTS release (currently 25) for the Gradle daemon. Java compilation uses the Java 25 toolchain declared in the build.

Run the commands below from the repository root unless a command names another directory.
On Windows, use `gradlew.bat` in place of `./gradlew` for Gradle commands.

## Repository layout

- `src/main/`: Velocity commands and configuration.
- `build.gradle.kts`: build, formatting, and analysis conventions.

## Verify your change

```bash
./gradlew reloadTest spotlessCheck
./gradlew clean build
```

The clean build checks both SpotBugs targets and runs all reload cases. The
malformed-config test checks that failed reloads preserve registered names
and the replies those names produced before the edit.

Preserve configured command names, permission checks, and message formatting. Add focused tests for parsing and validation. Verify registration and permissions on a disposable Velocity proxy. The `runVelocity` task provides a local development proxy.

Run the relevant checks before review. State the command and result in the pull request.
If a check cannot run, explain the missing dependency or service. Do not claim it passed.
Keep generated artifacts consistent with their source and review their diff.

## Style and documentation

Follow the existing code conventions and repository formatter. Keep commit hooks enabled.
Add focused tests for changed logic when practical. Avoid tests that only assert source strings.
Update documentation when commands, APIs, configuration, or expected behavior change.
Keep examples small and reproducible. Preserve exact identifiers, commands, and error messages.

## Open a pull request

Explain the problem and resulting behavior. Link related issues without a placeholder issue number.
Describe command/configuration compatibility and runtime verification.
Include commands and results. State any runtime checks that remain necessary.
Respond to review with a correction or concrete evidence.

Use Conventional Commits: `type(scope): description`, for example `docs(contributing): explain local validation`.
Use a meaningful scope, or omit it. Keep the subject concise and imperative.
Add a body when the reason or compatibility impact is not obvious.

For vulnerabilities, follow [the security reporting instructions](SECURITY.md).
Remove credentials and private data from examples, logs, and screenshots.

## Java LTS updates

Renovate groups Java workflow, daemon, and compiler updates and limits them to LTS releases.
When updating the daemon version, run `./gradlew updateDaemonJvm` to refresh its download URLs.
