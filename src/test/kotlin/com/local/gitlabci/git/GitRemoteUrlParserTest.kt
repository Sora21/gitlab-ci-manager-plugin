package com.local.gitlabci.git

import org.junit.Assert.*
import org.junit.Test

class GitRemoteUrlParserTest {

    @Test
    fun `parses https remote with git suffix and subgroups`() {
        val parsed = GitRemoteUrlParser.parse("https://gitlab.com/my-org/sub-group/my-repo.git")
        assertNotNull(parsed)
        assertEquals("https", parsed!!.scheme)
        assertEquals("gitlab.com", parsed.host)
        assertNull(parsed.port)
        assertEquals("my-org/sub-group/my-repo", parsed.pathWithNamespace)
        assertEquals("https://gitlab.com", parsed.suggestedInstanceUrl())
    }

    @Test
    fun `parses https remote with credentials and custom port`() {
        val parsed = GitRemoteUrlParser.parse("https://oauth2:secret@git.company.local:8443/team/service")
        assertNotNull(parsed)
        assertEquals("https", parsed!!.scheme)
        assertEquals("git.company.local", parsed.host)
        assertEquals(8443, parsed.port)
        assertEquals(8443, parsed.httpPort())
        assertEquals("team/service", parsed.pathWithNamespace)
        assertEquals("https://git.company.local:8443", parsed.suggestedInstanceUrl())
    }

    @Test
    fun `parses scp-style ssh remote`() {
        val parsed = GitRemoteUrlParser.parse("git@gitlab.example.com:platform/infra/ci-tools.git")
        assertNotNull(parsed)
        assertEquals("ssh", parsed!!.scheme)
        assertEquals("gitlab.example.com", parsed.host)
        assertNull(parsed.port)
        assertNull(parsed.httpPort())
        assertEquals("platform/infra/ci-tools", parsed.pathWithNamespace)
        assertEquals("https://gitlab.example.com", parsed.suggestedInstanceUrl())
    }

    @Test
    fun `parses ssh uri with custom ssh port without constraining httpPort`() {
        val parsed = GitRemoteUrlParser.parse("ssh://git@gitlab.example.com:2222/group/repo.git")
        assertNotNull(parsed)
        assertEquals("ssh", parsed!!.scheme)
        assertEquals("gitlab.example.com", parsed.host)
        assertEquals(2222, parsed.port)
        assertNull(parsed.httpPort())
        assertEquals("group/repo", parsed.pathWithNamespace)
        assertEquals("https://gitlab.example.com", parsed.suggestedInstanceUrl())
    }

    @Test
    fun `strips relative url root prefix when instance has base path`() {
        val parsed = GitRemoteUrlParser.parse("https://company.com/gitlab/team/app.git")!!
        assertEquals("team/app", parsed.projectPathForInstance("gitlab"))
        assertEquals("gitlab/team/app", parsed.projectPathForInstance(""))
    }

    @Test
    fun `rejects local file paths`() {
        assertNull(GitRemoteUrlParser.parse("/Users/dev/repo"))
        assertNull(GitRemoteUrlParser.parse("file:///Users/dev/repo"))
        assertNull(GitRemoteUrlParser.parse("C:\\repos\\project"))
    }
}
