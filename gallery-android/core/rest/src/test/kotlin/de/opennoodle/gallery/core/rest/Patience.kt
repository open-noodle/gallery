package de.opennoodle.gallery.core.rest

import de.opennoodle.gallery.core.http.ServerWaits
import okhttp3.OkHttpClient
import org.junit.Assert.fail
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Longer than anything takes, however busy the machine is: to be at its end is to have failed. In milliseconds. */
internal const val LONG = 120_000L

/** For whatever is not about how long is waited. */
internal val patient = ServerWaits(patience = LONG, probe = LONG, discovery = LONG, signIn = LONG, signOut = LONG)

internal fun OkHttpClient.patient(): OkHttpClient = newBuilder()
  .connectTimeout(Duration.ofMillis(LONG)).readTimeout(Duration.ofMillis(LONG)).writeTimeout(Duration.ofMillis(LONG)).build()

internal fun CountDownLatch.awaitLong(): Boolean = await(LONG, TimeUnit.MILLISECONDS)

internal fun eventually(what: String, condition: () -> Boolean) {
  val deadline = System.nanoTime() + LONG * 1_000_000
  while (!condition()) {
    if (System.nanoTime() > deadline) fail(what)
    Thread.sleep(10)
  }
}
