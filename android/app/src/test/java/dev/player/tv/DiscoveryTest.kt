package dev.player.tv

import dev.player.tv.data.DiscoveredServer
import dev.player.tv.data.ServerDiscovery
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {
    private fun ip(s: String) = s.split(".").fold(0L) { acc, p -> acc shl 8 or p.toLong() }

    @Test fun scansOwnSlash24() {
        val hosts = ServerDiscovery.hostsNear(ip("192.168.3.57"), 24)
        assertEquals(254, hosts.size)
        assertEquals("192.168.3.57", hosts.first())
        assertTrue("192.168.3.1" in hosts && "192.168.3.254" in hosts)
        assertTrue("192.168.3.0" !in hosts && "192.168.3.255" !in hosts)
    }

    @Test fun narrowsLargeSubnets() {
        val hosts = ServerDiscovery.hostsNear(ip("10.1.20.5"), 16)
        assertEquals(254, hosts.size)
        assertTrue(hosts.all { it.startsWith("10.1.20.") })
    }

    @Test fun skipsPublicAndPointToPoint() {
        assertTrue(ServerDiscovery.hostsNear(ip("8.8.8.8"), 24).isEmpty())
        assertTrue(ServerDiscovery.hostsNear(ip("192.168.3.57"), 32).isEmpty())
        assertTrue(ServerDiscovery.hostsNear(ip("100.101.1.2"), 24).isEmpty())
    }

    @Test fun recognisesServers() {
        assertEquals("MatriX.152", ServerDiscovery.parseEcho("MatriX.152\n"))
        assertNull(ServerDiscovery.parseEcho("<html>router</html>"))
        assertEquals("player-sync v1", ServerDiscovery.parseHealth("""{"ok": true, "version": 1, "seq": 24}"""))
        assertNull(ServerDiscovery.parseHealth("""{"status": "up"}"""))
    }

    @Test fun tellsSyncFromCatalog() {
        assertEquals(setOf(DiscoveredServer.Kind.Sync), ServerDiscovery.features("""{"ok": true, "version": 1, "seq": 24}"""))
        assertEquals(setOf(DiscoveredServer.Kind.Sync, DiscoveredServer.Kind.Catalog), ServerDiscovery.features("""{"ok": true, "seq": 1, "sync": true, "catalog": true}"""))
        assertEquals(setOf(DiscoveredServer.Kind.Catalog), ServerDiscovery.features("""{"ok": true, "seq": 0, "sync": false, "catalog": true}"""))
    }

    @Test fun findsServersAmongHosts() = runBlocking {
        val found = ServerDiscovery.scan(listOf("10.0.0.2", "10.0.0.3", "10.0.0.4")) { url ->
            when (url) {
                "http://10.0.0.3:8090/echo" -> "MatriX.152"
                "http://10.0.0.3:8095/v1/health" -> """{"ok":true,"version":1,"seq":3}"""
                else -> null
            }
        }.toList()
        assertEquals(setOf("10.0.0.3:8090", "10.0.0.3:8095"), found.map { it.address }.toSet())
        assertEquals("MatriX.152", found.first { it.kind == DiscoveredServer.Kind.TorrServer }.detail)
    }
}
