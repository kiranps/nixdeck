package com.kiran.nixdeck

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.kiran.nixdeck.data.AndroidDeviceRepository
import com.kiran.nixdeck.data.DeviceKind
import com.kiran.nixdeck.data.DeviceStatus
import com.kiran.nixdeck.data.bindWakeSocketToLan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in hardware diagnostic. Normal test runs never wake physical TVs. */
class SamsungTvWakeTest {
    @Test fun wakesSavedTvFromPhone() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("wakeTv") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AndroidDeviceRepository(
            context.getSharedPreferences("paired_devices", Context.MODE_PRIVATE),
            bindWakeSocket = { socket -> bindWakeSocketToLan(context, socket) },
        )
        val tv = repository.load().devices.first { it.kind == DeviceKind.SamsungTv && it.canWake }
        withContext(Dispatchers.IO) { repository.wake(tv) }
        var status = DeviceStatus.Unknown
        for (attempt in 1..15) {
            delay(2_000)
            status = repository.check(tv, null).status
            if (status == DeviceStatus.Online) break
        }
        assertEquals("TV should leave standby after phone sends Wake-on-LAN", DeviceStatus.Online, status)
    }
}
