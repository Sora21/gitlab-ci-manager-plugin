# GitLab CI Manager (IntelliJ IDEA 2025 Plugin)

GitLab CI/CD pipeline manager built with **Kotlin 2.1**, **Java 21**, and **IntelliJ Platform Gradle Plugin 2.x** targeting IntelliJ IDEA `2025.1`–`2025.3.*`.

Works similarly to the GitLab VS Code extension: **sign in once** with your GitLab instance(s) and any project with `.git` files is recognized automatically.

## Features
- **Sign in once, auto-detect everywhere**: Global GitLab accounts (supports `gitlab.com`, self-hosted instances, and multiple accounts) stored securely via IntelliJ `PasswordSafe`
- **Automatic `.git` project detection**: Inspects `.git` directories, worktrees, and submodules in your workspace, matches remote URLs (`https://`, `git@host:path`, `ssh://`) to your signed-in GitLab accounts, and detects your current branch
- **Multi-repository support**: Switch between multiple `.git` repositories in the same workspace from the tool window
- View recent pipelines (ID, status, ref, commit SHA, duration, author)
- Inspect pipeline jobs and view job logs in an embedded monospace console
- Run new pipelines (pre-filled with your current Git branch) with optional `KEY=VALUE` CI/CD variables
- Retry or cancel pipelines and individual jobs, and play manual jobs
- Self-hosted GitLab support with optional self-signed SSL trust and HTTP proxy

## Build the Installable Plugin ZIP
```bash
# If you have Gradle 8.10+ installed:
gradle buildPlugin

# Or generate the Gradle wrapper first:
gradle wrapper && ./gradlew buildPlugin
```
The installable plugin archive will be created at:
`build/distributions/gitlab-ci-manager-1.0.0.zip`

## Install & Use in IntelliJ IDEA 2025
1. Open **Settings → Plugins → Gear icon → Install Plugin from Disk...**
2. Select `build/distributions/gitlab-ci-manager-1.0.0.zip` and restart the IDE.
3. Open the **GitLab CI** tool window at the bottom bar (or go to **Settings → Tools → GitLab CI Manager**) and click **Sign In** once to add your GitLab URL and Personal Access Token (`api` scope).
4. Open any project containing `.git` files — its GitLab project and pipelines will be detected and loaded automatically.
