package com.rnzhy.powerview

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpeedSourcesTest {
    @Test fun directoryOnlyAcceptsSameSiteHttpsAndDeduplicates() {
        val entry = """{"id":1,"name":"Test","server":"https://test.example/backend","pingURL":"empty.php","dlURL":"garbage.php","ulURL":"empty.php"}"""
        val bad = entry.replace("https:", "http:")
        val escape = entry.replace("garbage.php", "../garbage.php")
        assertTrue(parseLibreServers("[$bad,$escape]").isEmpty())
        val node = parseLibreServers("[$entry,$entry]").single()
        assertEquals("https://test.example/backend/garbage.php", node.down)
    }

    @Test fun ndtRequiresBothSecureEndpoints() {
        val pair = listOf("download", "upload").joinToString(",") {
            """"wss:///ndt/v7/$it":"wss://test.measurement-lab.org/ndt/v7/$it?access_token=test""""
        }
        val response = """{"results":[{"urls":{$pair}}]}"""
        assertTrue(ndtSite(response).upload.endsWith("upload?access_token=test"))
        assertTrue(runCatching { ndtSite(response.replace("measurement-lab.org", "example.org")) }.isFailure)
        assertTrue(runCatching { ndtSite(response.replace("upload", "other")) }.isFailure)
    }

    @Test fun ndtMeasuresServerReceivedBytes() {
        assertNull(ndtUploadMbps(JSONObject()))
        assertEquals(8.0, ndtUploadMbps(JSONObject("""{"AppInfo":{"ElapsedTime":1000000,"NumBytes":1000000}}"""))!!, 0.001)
    }
}
