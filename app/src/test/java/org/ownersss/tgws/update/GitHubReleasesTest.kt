package org.ownersss.tgws.update

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeUnit

class GitHubReleasesTest {
    private val server = MockWebServer()
    private val checker = GitHubReleases(server.url("/releases/latest").toString())

    @After fun close() = server.shutdown()

    private fun release(tag: String, draft: Boolean = false, preview: Boolean = false) =
        MockResponse().setBody("""{"tag_name":"$tag","draft":$draft,"prerelease":$preview}""")

    private fun check(response: MockResponse, installed: String = "2.2.0"): UpdateState = runBlocking {
        server.enqueue(response)
        checker.check(installed)
    }

    @Test fun picksOnlyTheExactApkAndRequiresSha256() {
        val hash = "a".repeat(64)
        fun response(digest: String) = MockResponse().setBody("""
            {"tag_name":"v3.0","draft":false,"prerelease":false,"assets":[
                {"name":"other.apk","digest":"sha256:${"b".repeat(64)}"},
                {"name":"TGWS.apk","digest":"$digest"}
            ]}
        """)
        assertEquals(UpdateState.Available("v3.0", hash), check(response("sha256:$hash")))
        assertEquals(UpdateState.Available("v3.0"), check(response("sha256:abcd")))
    }

    @Test fun queriesOnlyPublicReleaseMetadata() {
        assertEquals(
            "https://api.github.com/repos/royalowners/tg-ws-proxy-android/releases/latest",
            LATEST_RELEASE_API
        )
        assertEquals(UpdateState.Available("v2.2.1"), check(release("v2.2.1")))
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("GET", request.method)
        assertEquals("/releases/latest", request.path)
        assertEquals("application/vnd.github+json", request.getHeader("Accept"))
        assertNull(request.getHeader("Authorization"))
        assertEquals(0L, request.bodySize)
    }

    @Test fun comparesNumericComponentsAndNeverSuggestsDowngrades() {
        assertEquals(UpdateState.Current("v1.0.0"), check(release("v1.0.0"), "1.0.0"))
        assertEquals(UpdateState.Available("v1.0.1"), check(release("v1.0.1"), "1.0.0"))
        assertEquals(UpdateState.Available("2.10.0"), check(release("2.10.0")))
        assertEquals(UpdateState.Available("v3.0"), check(release("v3.0")))
        assertEquals(UpdateState.Available("v2.1.10"), check(release("v2.1.10"), "2.1.9"))
        assertEquals(UpdateState.Current("v2.2"), check(release("v2.2")))
        assertEquals(UpdateState.Current("2.2.0"), check(release("2.2.0")))
        assertEquals(UpdateState.Current("v2.1.9"), check(release("v2.1.9")))
    }

    @Test fun rejectsDraftsPreviewsAndInvalidResponses() {
        for (response in listOf(
            release("v3.0.0", draft = true),
            release("v3.0.0", preview = true),
            release("v3.0.0-rc.1"),
            release("v3.0.0/extra"),
            release("v9999999999999.1"),
            MockResponse().setBody("{}"),
            MockResponse().setBody("not JSON")
        )) assertEquals(UpdateState.Invalid, check(response))
        assertEquals(UpdateState.Invalid, check(release("v3.0.0"), "unknown"))
    }

    @Test fun distinguishesMissingReleaseRateLimitsAndServerErrors() {
        assertEquals(UpdateState.Unavailable, check(MockResponse().setResponseCode(404)))
        assertEquals(UpdateState.Unavailable, check(MockResponse().setResponseCode(403)))
        assertEquals(UpdateState.RateLimited, check(MockResponse().setResponseCode(429)))
        assertEquals(UpdateState.RateLimited,
            check(MockResponse().setResponseCode(403).setHeader("X-RateLimit-Remaining", "0")))
        assertEquals(UpdateState.RateLimited,
            check(MockResponse().setResponseCode(403).setHeader("Retry-After", "60")))
        assertEquals(UpdateState.Error, check(MockResponse().setResponseCode(503)))
        assertEquals(UpdateState.Error,
            check(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)))
    }

    @Test fun cancellationDoesNotTurnIntoAnErrorState() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val task = async(start = CoroutineStart.UNDISPATCHED) { checker.check("2.1.0") }
        assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        task.cancelAndJoin()
        assertTrue(task.isCancelled)
    }
}
