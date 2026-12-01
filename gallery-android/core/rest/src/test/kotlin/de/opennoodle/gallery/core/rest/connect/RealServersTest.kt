package de.opennoodle.gallery.core.rest.connect

import de.opennoodle.gallery.core.api.SessionEnd
import de.opennoodle.gallery.core.http.ApiRequest
import de.opennoodle.gallery.core.model.AppError
import de.opennoodle.gallery.core.model.Capability
import de.opennoodle.gallery.core.model.SessionState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Against the servers of `tools/testserver.sh up`, when `GNA_TESTSERVERS` is set. */
@RunWith(Parameterized::class)
class RealServersTest(private val variant: String, private val address: String) {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun `sign in, start again, sign out, another user`() = runBlocking {
    assumeTrue(System.getenv("GNA_TESTSERVERS") != null)
    val session = Rig(folder.root).use { rig ->
      val server = (rig.signIn.find(address) as FindResult.Found).server
      assertTrue(server.facts.isComplete)
      assertEquals(variant != "immich", Capability.SharedSpaces in server.facts.capabilities())
      assertEquals(variant == "gallery", Capability.DeclaredSyncTypes in server.facts.capabilities())
      assertEquals(SignInResult.Failed(AppError.Unauthorized), rig.signIn.withPassword(server, "alice@test.local", "wrong"))
      assertEquals(SignInResult.SignedIn, rig.signIn.withPassword(server, "alice@test.local", "password"))
      rig.sessions.state.value as SessionState.Active
    }
    Rig(folder.root).use { rig ->
      assertEquals(session, rig.sessions.state.value)
      assertEquals("Alice", rig.sessions.secret?.user?.name)
      assertTrue("alice@test.local" in rig.connection.transport.execute(ApiRequest("GET", listOf("users", "me"))))
      val token = rig.sessions.secret!!.token
      rig.signIn.signOut()
      assertEquals("the server forgot it too", 401, me(token))
      val server = (rig.signIn.find(rig.signIn.lastServer.first()!!) as FindResult.Found).server
      assertEquals(SignInResult.SignedIn, rig.signIn.withPassword(server, "bob@test.local", "password"))
      assertNotEquals(session.session.account, (rig.sessions.state.value as SessionState.Active).session.account)
    }
  }

  @Test
  fun `a session ended on the server ends here`() = runBlocking {
    assumeTrue(System.getenv("GNA_TESTSERVERS") != null)
    Rig(folder.root).use { rig ->
      val server = (rig.signIn.find(address) as FindResult.Found).server
      rig.signIn.withPassword(server, "bob@test.local", "password")
      val token = rig.sessions.secret!!.token
      OkHttpClient().newCall(
        Request.Builder().url("$address/api/auth/logout").header("Authorization", "Bearer $token").post(FormBody.Builder().build()).build(),
      ).execute().close()
      runCatching { rig.connection.transport.execute(ApiRequest("GET", listOf("server", "about"))) }
      withTimeout(10_000) { rig.sessions.state.first { it is SessionState.Expired } }
      withTimeout(5_000) { while (rig.ended.isEmpty()) delay(10) }
      assertEquals(SessionEnd.Expired, rig.ended.single().second)
    }
  }

  @Test
  fun `OAuth through the identity provider`() = runBlocking {
    assumeTrue(System.getenv("GNA_TESTSERVERS") != null)
    Rig(folder.root).use { rig ->
      val server = (rig.signIn.find(address) as FindResult.Found).server
      assertEquals("Sign in with Test IdP", server.facts.config?.oauthButtonText)
      val denied = (rig.signIn.startOAuth(server) as OAuthStart.Ready).request
      assertEquals(SignInResult.Cancelled, rig.signIn.finishOAuth(server, denied, decide(denied.url, "deny")))
      val request = (rig.signIn.startOAuth(server) as OAuthStart.Ready).request
      val callback = decide(request.url, "allow")
      assertEquals(SignInResult.SignedIn, rig.signIn.finishOAuth(server, request, callback))
      assertEquals("oliver@oauth.test", rig.sessions.secret?.user?.email)
      assertTrue("a code works once", rig.signIn.finishOAuth(server, request, callback) is SignInResult.Failed)
    }
  }

  private fun me(token: String) =
    OkHttpClient().newCall(Request.Builder().url("$address/api/users/me").header("Authorization", "Bearer $token").build()).execute().use { it.code }

  private fun decide(url: String, decision: String): String {
    val client = OkHttpClient.Builder().followRedirects(false).build()
    client.newCall(Request.Builder().url(url).build()).execute().use { assertEquals(200, it.code) }
    val form = FormBody.Builder().add("decision", decision).build()
    return client.newCall(Request.Builder().url(url.replace("/authorize?", "/decide?")).post(form).build()).execute().use { it.header("Location")!! }
  }

  private companion object {
    @JvmStatic
    @Parameterized.Parameters(name = "{0}")
    fun variants() = listOf("gallery" to 24811, "old" to 24812, "immich" to 24813).map { arrayOf(it.first, "http://127.0.0.1:${it.second}") }
  }
}
