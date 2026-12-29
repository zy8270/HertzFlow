package com.rnzhy.powerview

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DeviceRoomsTest {
    @Test fun roomsMatchByDeviceAndHomeAcrossPages() {
        val first = JSONObject("""{
            "homelist":[{"id":1,"name":"家","dids":["unassigned"],"roomlist":[
                {"id":7,"name":"厕所","dids":["heater"]},
                {"id":8,"name":null,"dids":["unknown"]}
            ]}],
            "share_home_list":[{"id":2,"roomlist":[{"id":7,"name":"客厅","dids":["lamp"]}]}],
            "has_more":true,"max_id":"next"
        }""")
        val result = readDeviceRooms(first) { cursor ->
            assertEquals("next", cursor)
            JSONObject("""{"info":[{"id":"1","roomlist":[{"id":"7","dids":["fan"]}]}]}""")
        }
        assertEquals(mapOf("heater" to "厕所", "lamp" to "客厅", "fan" to "厕所"), result)
    }

    @Test fun incompletePagesDoNotReplaceCachedRooms() {
        val first = JSONObject("""{"homelist":[],"has_more":true,"max_id":"x"}""")
        assertNull(readDeviceRooms(first) { null })
        assertNull(readDeviceRooms(first) { JSONObject("""{"info":[],"has_more":true,"max_id":"x"}""") })
        assertNull(readDeviceRooms(JSONObject()) { null })
        assertEquals(emptyMap<String, String>(), readDeviceRooms(JSONObject("""{"homelist":[]}""")) { null })
    }
}
