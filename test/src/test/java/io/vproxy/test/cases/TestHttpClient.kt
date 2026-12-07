package io.vproxy.test.cases

import io.vproxy.lib.http1.CoroutineHttp1ClientConnection
import org.junit.Assert.assertEquals
import org.junit.Test

class TestHttpClient {
  @Test
  fun simpleClient() {
    assertEquals(
      197645,
      CoroutineHttp1ClientConnection.simpleGet("https://raw.giteeusercontent.com/wkgcass/gfwlist/raw/master/gfwlist.txt").block().length()
    )
  }
}
