# GitLab CI Manager (IntelliJ IDEA 2025 Plugin)

GitLab CI/CD & GitHub Actions manager built with **Kotlin 2.1**, **Java 21**, and **IntelliJ Platform Gradle Plugin 2.x** targeting IntelliJ IDEA `2025.1`–`2025.3.*`.

Designed to look and work like the official **GitLab for VS Code** extension: **sign in once** with your GitLab and/or GitHub accounts, open any project with `.git` files, and inspect pipelines, workflows, jobs, and logs directly from the left sidebar.

## Features
- **Sign in once, auto-detect everywhere**: Global accounts for `gitlab.com`, self-hosted GitLab, `github.com`, and GitHub Enterprise stored securely via IntelliJ `PasswordSafe`
- **Automatic `.git` project detection**: Inspects `.git` directories, worktrees, and submodules in your workspace, matches remote URLs (`https://`, `git@host:path`, `ssh://`) to your signed-in GitLab/GitHub accounts, and detects your current branch
- **VS Code-style sidebar tree**: Left tool window showing **For current branch** (auto-expanded into Stages/Workflows → Jobs) and **Recent pipelines**
- **ANSI-colored Job Log editor tabs**: Double-click any job (or click **View Log**) to open its log in a dedicated editor tab with ANSI color rendering, auto-refresh for running jobs, **Restart**, **Abort**, **Play** (GitLab manual jobs), and **Open in GitLab / GitHub**
- **Quick Restart / Abort / Run**: Restart/rerun or abort/cancel jobs and pipeline/workflow runs from the right-click context menu, sidebar action bar, or log tab
- **Bottom Status Bar widget**: Shows the latest pipeline/workflow status for your current branch
- **Multi-repository support**: Switch between multiple `.git` repositories in the same workspace from the sidebar
- **Run new pipelines / workflows**: Trigger GitLab pipelines with `KEY=VALUE` variables or dispatch GitHub Actions workflows with inputs, pre-filled with your current Git branch
- **Self-hosted support**: Optional self-signed SSL trust and HTTP proxy

## Build the Installable Plugin ZIP
```bash
# If you have Gradle 9.0+ installed:
gradle buildPlugin

# Or generate the Gradle wrapper first:
gradle wrapper && ./gradlew buildPlugin
```
The installable plugin archive will be created at:
`build/distributions/gitlab-ci-manager-1.0.0.zip`

## Install & Use in IntelliJ IDEA 2025
1. Open **Settings → Plugins → Gear icon → Install Plugin from Disk...**
2. Select `build/distributions/gitlab-ci-manager-1.0.0.zip` and restart the IDE.
3. Open the **GitLab CI** tool window on the left sidebar (or go to **Settings → Tools → GitLab CI Manager**) and click **Sign In** once to add your GitLab URL and Personal Access Token (`api` scope).
4. Open any project containing `.git` files — its GitLab project, current branch pipeline, stages, and jobs load automatically.
