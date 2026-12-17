package com.local.gitlabci.git

import java.net.URI

data class ParsedGitRemote(
    val scheme: String,
    val host: String,
    val port: Int?,
    val pathWithNamespace: String,
    val rawUrl: String
) {
    /**
     * Returns the HTTP/HTTPS port only when the remote itself uses HTTP/HTTPS.
     * SSH ports (e.g. 2222) shouldn't constrain matching against an HTTPS GitLab account.
     */
    fun httpPort(): Int? = if (scheme == "http" || scheme == "https") port else null

    fun projectPathForInstance(instanceBasePathPrefix: String): String {
        val prefix = instanceBasePathPrefix.trim('/')
        if (prefix.isNotEmpty() && pathWithNamespace.startsWith("$prefix/", ignoreCase = true)) {
            return pathWithNamespace.substring(prefix.length + 1)
        }
        return pathWithNamespace
    }

    fun suggestedInstanceUrl(): String {
        return when (scheme) {
            "http", "https" -> if (port != null) "$scheme://$host:$port" else "$scheme://$host"
            else -> "https://$host"
        }
    }
}

object GitRemoteUrlParser {

    private val WINDOWS_DRIVE_REGEX = Regex("^[A-Za-z]:[\\\\/].*")
    private val SCP_SSH_REGEX = Regex("^(?:[^@/\\s]+@)?([^:/\\s]+):([^\\s]+)$")

    fun parse(rawUrl: String): ParsedGitRemote? {
        val trimmed = rawUrl.trim()
        if (trimmed.isBlank()) return null
        if (trimmed.startsWith("/") || trimmed.startsWith("./") || trimmed.startsWith("../")) return null
        if (WINDOWS_DRIVE_REGEX.matches(trimmed)) return null

        if (trimmed.contains("://")) {
            return parseUriRemote(trimmed)
        }

        return parseScpRemote(trimmed)
    }

    private fun parseUriRemote(trimmed: String): ParsedGitRemote? {
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme == "file") return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = uri.port.takeIf { it > 0 }
        val cleanPath = cleanRepoPath(uri.path ?: return null) ?: return null

        return ParsedGitRemote(
            scheme = scheme,
            host = host,
            port = port,
            pathWithNamespace = cleanPath,
            rawUrl = trimmed
        )
    }

    private fun parseScpRemote(trimmed: String): ParsedGitRemote? {
        val match = SCP_SSH_REGEX.matchEntire(trimmed) ?: return null
        val host = match.groupValues[1].lowercase().takeIf { it.isNotBlank() } ?: return null
        val rawPath = match.groupValues[2]
        val cleanPath = cleanRepoPath(rawPath) ?: return null

        return ParsedGitRemote(
            scheme = "ssh",
            host = host,
            port = null,
            pathWithNamespace = cleanPath,
            rawUrl = trimmed
        )
    }

    private fun cleanRepoPath(rawPath: String): String? {
        var path = rawPath.trim().trimStart('/').trimEnd('/')
        if (path.endsWith(".git", ignoreCase = true)) {
            path = path.dropLast(4).trimEnd('/')
        }
        return path.takeIf { it.isNotBlank() }
    }
}
