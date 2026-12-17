package com.local.gitlabci.git

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class GitRepositoryDetectorTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `detects standard git repo branch and prefers origin remote`() {
        val root = tempFolder.newFolder("my-app").toPath()
        val dotGit = Files.createDirectory(root.resolve(".git"))
        Files.writeString(dotGit.resolve("HEAD"), "ref: refs/heads/feature/pipelines\n")
        Files.writeString(
            dotGit.resolve("config"),
            """
            [core]
                repositoryformatversion = 0
            [remote "upstream"]
                url = https://gitlab.com/upstream-org/my-app.git
            [remote "origin"]
                url = git@gitlab.com:my-team/my-app.git
            """.trimIndent()
        )

        val repos = GitRepositoryDetector.detectRepositories(root)
        assertEquals(1, repos.size)
        val repo = repos.first()
        assertEquals("my-app", repo.displayName)
        assertEquals("feature/pipelines", repo.currentBranch)
        assertEquals(2, repo.remotes.size)
        assertEquals("origin", repo.remotes[0].name)
        assertEquals("my-team/my-app", repo.remotes[0].parsed.pathWithNamespace)
    }

    @Test
    fun `detects git worktree via gitdir and commondir`() {
        val container = tempFolder.newFolder("workspace").toPath()
        val mainGitDir = Files.createDirectories(container.resolve("main/.git"))
        val worktreeGitDir = Files.createDirectories(mainGitDir.resolve("worktrees/wt-1"))
        Files.writeString(worktreeGitDir.resolve("HEAD"), "ref: refs/heads/hotfix\n")
        Files.writeString(worktreeGitDir.resolve("commondir"), "../..\n")
        Files.writeString(
            mainGitDir.resolve("config"),
            """
            [remote "origin"]
                url = https://gitlab.internal.org/core/service.git
            """.trimIndent()
        )

        val worktreeRoot = Files.createDirectories(container.resolve("wt-1"))
        Files.writeString(worktreeRoot.resolve(".git"), "gitdir: ../main/.git/worktrees/wt-1\n")

        val repos = GitRepositoryDetector.detectRepositories(worktreeRoot)
        assertEquals(1, repos.size)
        val repo = repos.first()
        assertEquals("hotfix", repo.currentBranch)
        assertEquals("gitlab.internal.org", repo.remotes.single().parsed.host)
        assertEquals("core/service", repo.remotes.single().parsed.pathWithNamespace)
    }

    @Test
    fun `detects enclosing parent repo when opening a subproject folder`() {
        val monoRoot = tempFolder.newFolder("monorepo").toPath()
        val dotGit = Files.createDirectory(monoRoot.resolve(".git"))
        Files.writeString(dotGit.resolve("HEAD"), "ref: refs/heads/main\n")
        Files.writeString(
            dotGit.resolve("config"),
            """
            [remote "origin"]
                url = git@gitlab.com:acme/monorepo.git
            """.trimIndent()
        )
        val subProject = Files.createDirectories(monoRoot.resolve("services/billing"))

        val repos = GitRepositoryDetector.detectRepositories(subProject)
        assertEquals(1, repos.size)
        assertEquals(monoRoot.toRealPath(), repos.first().rootPath.toRealPath())
        assertEquals("acme/monorepo", repos.first().remotes.single().parsed.pathWithNamespace)
    }
}
