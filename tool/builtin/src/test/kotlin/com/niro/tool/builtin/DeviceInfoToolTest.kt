package com.niro.tool.builtin

import com.niro.core.contracts.ToolResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceInfoToolTest {

    @Test
    fun `device_info reports the safe subset as lines`() = runBlocking {
        val facts = DeviceFacts(
            androidRelease = "17",
            sdkInt = 37,
            locale = "en-ID",
            timeZone = "Asia/Jakarta",
            batteryPercent = 82,
            charging = true,
            connectivity = "wifi",
            freeStorageBytes = 12L * 1024 * 1024 * 1024,
            totalStorageBytes = 128L * 1024 * 1024 * 1024,
        )

        val result = DeviceInfoTool(DeviceInfoSource { facts }).execute("{}") as ToolResult.Success

        assertTrue(result.content.contains("android: 17 (sdk 37)"))
        assertTrue(result.content.contains("locale: en-ID"))
        assertTrue(result.content.contains("timezone: Asia/Jakarta"))
        assertTrue(result.content.contains("battery: 82%, charging"))
        assertTrue(result.content.contains("connectivity: wifi"))
        assertTrue(result.content.contains("storage: 12.0 GB free of 128.0 GB"))
    }

    @Test
    fun `device_info says not charging when the battery is discharging`() = runBlocking {
        val result = DeviceInfoTool(DeviceInfoSource { DeviceFacts(batteryPercent = 40, charging = false) })
            .execute("{}")

        assertTrue((result as ToolResult.Success).content.contains("battery: 40%, not charging"))
    }

    @Test
    fun `device_info refuses when the host never supplied a source`() = runBlocking {
        val result = DeviceInfoTool().execute("{}")

        assertTrue((result as ToolResult.Failure).message.contains("unavailable"))
    }

    @Test
    fun `device_info output never mentions identifiers or location`() = runBlocking {
        val result = DeviceInfoTool(DeviceInfoSource {
            DeviceFacts(androidRelease = "17", sdkInt = 37, locale = "en-ID", timeZone = "Asia/Jakarta")
        }).execute("{}") as ToolResult.Success

        for (forbidden in listOf("imei", "serial", "androidId", "advertising", "latitude", "longitude", "account")) {
            assertFalse("output must not contain $forbidden", result.content.contains(forbidden, ignoreCase = true))
        }
    }
}
