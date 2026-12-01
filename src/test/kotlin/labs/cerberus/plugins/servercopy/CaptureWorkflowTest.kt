package labs.cerberus.plugins.servercopy

import labs.cerberus.ts.voice.*
import java.nio.file.Path
import java.util.concurrent.TimeoutException
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class CaptureWorkflowTest {
    @TempDir lateinit var directory: Path
    private val visible = VoiceServerStructure(emptyMap(), listOf(mapOf("cid" to "1", "pid" to "0", "channel_order" to "0", "channel_name" to "Lobby")), emptyList(), emptyList(), emptyList(), emptyList())
    private inner class Client(val readFailure: Exception? = null, val closeFailure: Exception? = null) : VoiceConnection {
        var closed = 0
        override val isConnected get() = closed == 0
        override val clientId = 7
        override var paused = false
        override val bufferedPackets = 0
        override fun move(channelId: Int, password: String?) { error("No movement during capture") }
        override fun sendOpus(packet: ByteArray) {}
        override fun clearAudio() {}
        override fun onOpus(listener: (Int, ByteArray) -> Unit): AutoCloseable = AutoCloseable {}
        override fun privateMessage(clientId: Int, message: String) {}
        override fun readServerStructure(): VoiceServerStructure { readFailure?.let { throw it }; return visible }
        override fun close() { closed++; closeFailure?.let { throw it } }
    }
    @Test fun `disconnect timeout preserves and saves captured structure with a warning`() {
        val client = Client(closeFailure = TimeoutException("private error details"))
        val stages = mutableListOf<CaptureStep>()
        val store = SnapshotStore(directory.resolve("snapshots"))
        val result = captureSource("Saved", "source.invalid", 9987, { client }, {}, stages::add, store::save)
        assertEquals(1, client.closed)
        assertEquals(listOf(CaptureStep.CONNECT, CaptureStep.READ, CaptureStep.VALIDATE, CaptureStep.SAVE), stages)
        assertEquals(result, store.load(result.id))
        assertTrue(result.warnings.any { "Abmelden" in it && "TimeoutException" in it })
        assertFalse(result.warnings.any { "private error details" in it })
    }
    @Test fun `read rejection keeps its stage and cause when disconnect also times out`() {
        val rejection = IllegalStateException("private details")
        val cleanup = TimeoutException()
        val client = Client(readFailure = rejection, closeFailure = cleanup)
        var saved = false
        val error = assertFailsWith<CaptureFailure> {
            captureSource("Saved", "source.invalid", 9987, { client }, {}, {}, { saved = true })
        }
        assertEquals(CaptureStep.READ, error.step); assertSame(rejection, error.cause)
        assertContentEquals(listOf(cleanup), error.suppressed.toList())
        assertFalse(saved); assertEquals(1, client.closed)
        val message = captureFailureMessage(error)
        assertContains(message, "Struktur auslesen"); assertFalse("private details" in message); assertFalse("Importprotokoll" in message)
    }
    @Test fun `connection timeout explains voice port password and framework update without claiming an import`() {
        val timeout = TimeoutException("secret password")
        var saved = false
        val error = assertFailsWith<CaptureFailure> {
            captureSource("Saved", "source.invalid", 9987, { throw timeout }, { fail("Not connected") }, {}, { saved = true })
        }
        assertEquals(CaptureStep.CONNECT, error.step); assertSame(timeout, error.cause); assertFalse(saved)
        val message = captureFailureMessage(error)
        assertContains(message, "Voice-UDP-Port"); assertContains(message, "Passwort"); assertContains(message, "Framework")
        assertFalse("secret password" in message); assertFalse("Importprotokoll" in message)
    }
    @Test fun `storage errors are identified after the source client has been closed`() {
        val client = Client()
        val error = assertFailsWith<CaptureFailure> {
            captureSource("Saved", "source.invalid", 9987, { client }, {}, {}, { assertEquals(1, client.closed); throw java.io.IOException() })
        }
        assertEquals(CaptureStep.SAVE, error.step); assertContains(captureFailureMessage(error), "Schreibrechte")
    }
    @Test fun `known server refusal takes precedence over a nested library timeout without exposing its details`() {
        val message=captureFailureMessage(CaptureFailure(CaptureStep.CONNECT, java.io.IOException("VOICE_IDENTITY_REJECTED", TimeoutException("private error details"))))
        assertContains(message,"Client-Identität");assertContains(message,"Sicherheitsstufe")
        assertFalse("Voice-UDP-Port" in message);assertFalse("private error details" in message)
        assertContains(captureFailureMessage(CaptureFailure(CaptureStep.CONNECT,java.io.IOException("VOICE_PASSWORD_REJECTED"))),"Passwort abgelehnt")
    }

}
