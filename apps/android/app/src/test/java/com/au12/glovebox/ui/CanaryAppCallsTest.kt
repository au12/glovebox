package com.au12.glovebox.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone fetches only CANary-style releases from GitHub for a device without internet. */
class CanaryAppCallsTest {
    @Test fun fetchesReleasesOnly() {
        assertTrue(CanaryAppCalls.allowed("https://api.github.com/repos/au12/CANary/releases/latest"))
        assertTrue(CanaryAppCalls.allowed("https://github.com/au12/CANary/releases/download/v0.7.0/canary-wican-pro-0.7.0.bin"))
        assertTrue(CanaryAppCalls.allowed("https://github.com/au12/CANary/releases/download/v0.7.0/SHA256SUMS"))
        assertFalse(CanaryAppCalls.allowed("http://github.com/au12/CANary/releases/download/v0.7.0/SHA256SUMS"))
        assertFalse(CanaryAppCalls.allowed("https://api.github.com/user"))
        assertFalse(CanaryAppCalls.allowed("https://api.github.com/repos/au12/CANary/releases/latest?x=1"))
        assertFalse(CanaryAppCalls.allowed("https://github.com/au12/CANary/archive/main.zip"))
        assertFalse(CanaryAppCalls.allowed("https://github.com.evil.example/au12/CANary/releases/download/v1/a.bin"))
        assertFalse(CanaryAppCalls.allowed("https://github.com/au12/CANary/releases/download/../../x/a.bin"))
        assertFalse(CanaryAppCalls.allowed("https://192.168.1.5/au12/CANary/releases/download/v1/a.bin"))
    }
}
