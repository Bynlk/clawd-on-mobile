package dev.clawd.companion

import com.google.zxing.BarcodeFormat
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.*
import org.junit.Test

class PairingUiTest {
    @Test fun qrDecodesFromImageAndRejectsBlankInput() {
        val text = "pairing test " + "a".repeat(256)
        val n = 480
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, n, n)
        val pixels = IntArray(n * n) { if (matrix[it % n, it / n]) 0 else -1 }
        assertEquals(text, readQr(RGBLuminanceSource(n, n, pixels)))
        assertNull(readQr(RGBLuminanceSource(n, n, IntArray(n * n))))
    }

    @Test fun disconnectionAndRevocationHideEvenStaleRows() {
        val device = LanDevice("a", "Desktop", "192.168.1.2", LanStatus.Online, true,
            listOf(LanSession("one", "agent", "project", "session", 1)))
        val other = device.copy(id = "b", host = "192.168.1.3")
        assertEquals(listOf("a", "b"), visibleSessions(listOf(device, other)).map { it.deviceId })
        for (status in LanStatus.entries.filterNot { it == LanStatus.Online }) {
            assertEquals(listOf("b"), visibleSessions(listOf(device.copy(status = status), other)).map { it.deviceId })
        }
        assertTrue(visibleSessions(listOf(device.copy(allowed = false))).isEmpty())
    }
}
