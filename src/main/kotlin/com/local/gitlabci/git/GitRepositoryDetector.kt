package com.local.gitlabci.git

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes

data class GitRemoteInfo(
    val name: String,
    val rawUrl: String,
    val parsed: ParsedGitRemote
)

data class DetectedGitRepo(
    val rootPath: Path,
    val displayName: String,
    val currentBranch: String?,
    val remotes: List<GitRemoteInfo>
)

object GitRepositoryDetector {

    private val SKIP_DIRS = setOf(
        ".git",
        ".idea",
        ".gradle",
        ".kotlin",
        ".intellijPlatform",
        "node_modules",
        "build",
        "target",
        "out",
        "dist",
        ".venv",
        "venv",
        "__pycache__",
        ".cache"
    )

    private val REMOTE_SECTION_REGEX = Regex("^\\[\\s*remote\\s+\"([^\"]+)\"\\s*]$", RegexOption.IGNORE_CASE)
    private val OTHER_SECTION_REGEX = Regex("^\\[.+]$")

    fun detectRepositories(workspaceRoot: Path, maxDepth: Int = 4): List<DetectedGitRepo> {
        if (!Files.exists(workspaceRoot) || !Files.isDirectory(workspaceRoot)) {
            return emptyList()
        }

        val repoRoots = linkedSetOf<Path>()

        // 1. Scan workspace root and nested subdirectories for .git files/directories.
        try {
            Files.walkFileTree(
                workspaceRoot,
                setOf(FileVisitOption.FOLLOW_LINKS),
                maxDepth,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        val name = dir.fileName?.toString() ?: ""
                        if (dir != workspaceRoot && name in SKIP_DIRS) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        val dotGit = dir.resolve(".git")
                        if (Files.exists(dotGit)) {
                            repoRoots.add(dir.toAbsolutePath().normalize())
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                        return FileVisitResult.CONTINUE
                    }
                }
            )
        } catch (_: Exception) {
            // Best-effort traversal; continue with whatever was discovered.
        }

        // 2. If workspaceRoot itself is a subfolder inside an enclosing Git repository,
        // walk up parent directories so sub-projects are recognized automatically too.
        val normalizedRoot = workspaceRoot.toAbsolutePath().normalize()
        if (!Files.exists(normalizedRoot.resolve(".git"))) {
            var parent = normalizedRoot.parent
            while (parent != null) {
                if (Files.exists(parent.resolve(".git"))) {
                    repoRoots.add(parent.toAbsolutePath().normalize())
                    break
                }
                parent = parent.parent
            }
        }

        return repoRoots.mapNotNull { inspectRepository(it) }
    }

    fun inspectRepository(repoRoot: Path): DetectedGitRepo? {
        val normalizedRoot = repoRoot.toAbsolutePath().normalize()
        val (gitDir, commonDir) = resolveGitDirs(normalizedRoot) ?: return null

        val headFile = gitDir.resolve("HEAD")
        val currentBranch = if (Files.isRegularFile(headFile)) parseHead(headFile) else null

        val configFile = when {
            Files.isRegularFile(commonDir.resolve("config")) -> commonDir.resolve("config")
            Files.isRegularFile(gitDir.resolve("config")) -> gitDir.resolve("config")
            else -> null
        }
        val remotes = if (configFile != null) parseConfigRemotes(configFile) else emptyList()

        return DetectedGitRepo(
            rootPath = normalizedRoot,
            displayName = normalizedRoot.fileName?.toString() ?: normalizedRoot.toString(),
            currentBranch = currentBranch,
            remotes = remotes
        )
    }

    private fun resolveGitDirs(repoRoot: Path): Pair<Path, Path>? {
        val dotGit = repoRoot.resolve(".git")
        if (!Files.exists(dotGit)) return null

        if (Files.isDirectory(dotGit)) {
            return dotGit to dotGit
        }

        if (Files.isRegularFile(dotGit)) {
            val content = runCatching { Files.readString(dotGit, StandardCharsets.UTF_8) }.getOrNull() ?: return null
            val gitDirLine = content.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("gitdir:", ignoreCase = true) }
                ?: return null
            val rawTarget = gitDirLine.substringAfter(':').trim()
            if (rawTarget.isBlank()) return null

            val resolvedGitDir = repoRoot.resolve(rawTarget).normalize()
            if (!Files.isDirectory(resolvedGitDir)) return null

            val commonDirFile = resolvedGitDir.resolve("commondir")
            val commonDir = if (Files.isRegularFile(commonDirFile)) {
                val rel = runCatching { Files.readString(commonDirFile, StandardCharsets.UTF_8).trim() }.getOrNull()
                if (!rel.isNullOrBlank()) resolvedGitDir.resolve(rel).normalize() else resolvedGitDir
            } else {
                resolvedGitDir
            }
            return resolvedGitDir to commonDir
        }

        return null
    }

    internal fun parseHead(headFile: Path): String? {
        val line = runCatching { Files.readString(headFile, StandardCharsets.UTF_8).trim() }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return null

        if (line.startsWith("ref:", ignoreCase = true)) {
            val ref = line.substringAfter(':').trim()
            return when {
                ref.startsWith("refs/heads/") -> ref.removePrefix("refs/heads/")
                ref.startsWith("refs/tags/") -> ref.removePrefix("refs/tags/")
                else -> ref
            }.takeIf { it.isNotBlank() }
        }

        // Detached HEAD SHA
        return if (line.length >= 8) line.take(8) else line
    }

    internal fun parseConfigRemotes(configFile: Path): List<GitRemoteInfo> {
        val lines = runCatching { Files.readAllLines(configFile, StandardCharsets.UTF_8) }.getOrNull()
            ?: return emptyList()

        val remotes = mutableListOf<GitRemoteInfo>()
        var currentRemoteName: String? = null

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) continue

            val remoteMatch = REMOTE_SECTION_REGEX.matchEntire(trimmed)
            if (remoteMatch != null) {
                currentRemoteName = remoteMatch.groupValues[1]
                continue
            }

            if (OTHER_SECTION_REGEX.matches(trimmed)) {
                currentRemoteName = null
                continue
            }

            val remoteName = currentRemoteName ?: continue
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue

            val key = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (key.equals("url", ignoreCase = true) && value.isNotBlank()) {
                val parsed = GitRemoteUrlParser.parse(value) ?: continue
                remotes.add(GitRemoteInfo(name = remoteName, rawUrl = value, parsed = parsed))
            }
        }

        return remotes.sortedWith(
            compareBy<GitRemoteInfo> {
                when (it.name) {
                    "origin" -> 0
                    "upstream" -> 1
                    else -> 2
                }
            }.thenBy { it.name }
        )
    }
}
