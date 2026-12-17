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

    @Test fun sharedReplyNeverEntersSearchOrCrossesDeviceAndTimeBoundaries() {
        val reply = LanReply("one", "private-body", true, 10, 200)
        val session = LanSession("one", "agent", "project", "title", 10, reply = reply)
        val pc = LanDevice("a", "PC", "192.168.1.2", LanStatus.Online, true, listOf(session))
        val other = pc.copy(id = "b", host = "192.168.1.3", sessions = listOf(session.copy(reply = null)))
        val devices = listOf(pc, other)
        val rows = visibleSessions(devices, 100)
        assertTrue(rows.first().hasSharedReply)
        assertFalse(rows.last().hasSharedReply)
        assertFalse(rows.toString().contains(reply.text))
        assertTrue(matchingSessions(rows, reply.text).isEmpty())
        assertSame(reply, sharedReplyFor(rows.first(), devices, 100))
        assertNull(sharedReplyFor(rows.last(), devices, 100))
        assertNull(sharedReplyFor(rows.first(), devices, 200))
        assertFalse(visibleSessions(devices, 200).first().hasSharedReply)
        assertNull(sharedReplyFor(rows.first(), listOf(pc.copy(allowed = false)), 100))
        assertNull(sharedReplyFor(rows.first(), listOf(pc.copy(status = LanStatus.Offline)), 100))
        val mismatch = pc.copy(sessions = listOf(session.copy(id = "other")))
        assertFalse(visibleSessions(listOf(mismatch), 100).single().hasSharedReply)
    }
}
