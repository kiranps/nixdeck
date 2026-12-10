package com.kiran.nixdeck

import com.kiran.nixdeck.data.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ComputerStatusTest {
    @Test fun olderServicesAndDesktopsNeedNoBatteryField() {
        assertNull(parseComputerCheck(JSONObject("""{"commands":["Lock"]}""")).battery)
        assertNull(parseComputerCheck(JSONObject("""{"commands":["Lock"],"battery":null}""")).battery)
    }

    @Test fun batteryPercentageAndChargingStateAreParsed() {
        val check = parseComputerCheck(JSONObject("""{"commands":["Lock"],"battery":{"percentage":73,"status":"charging"}}"""))
        assertEquals(DeviceStatus.Online, check.status)
        assertEquals(listOf("Lock"), check.commands)
        assertEquals(BatteryInfo(73, BatteryStatus.Charging), check.battery)
        val empty = parseComputerCheck(JSONObject("""{"commands":[],"battery":{"percentage":0,"status":"discharging"}}"""))
        assertEquals(BatteryInfo(0, BatteryStatus.Discharging), empty.battery)
        val full = parseComputerCheck(JSONObject("""{"commands":[],"battery":{"percentage":100,"status":"full"}}"""))
        assertEquals(BatteryInfo(100, BatteryStatus.Full), full.battery)
    }

    @Test fun malformedBatteryDoesNotBreakCommands() {
        for (percentage in listOf<Any>(-1, 101, 2.5, "bad", JSONObject.NULL)) {
            val json = JSONObject().put("commands", org.json.JSONArray().put("Lock"))
                .put("battery", JSONObject().put("percentage", percentage))
            val check = parseComputerCheck(json)
            assertNull(check.battery)
            assertEquals(listOf("Lock"), check.commands)
        }
    }
}
