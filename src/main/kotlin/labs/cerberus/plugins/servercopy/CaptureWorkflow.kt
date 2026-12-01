package labs.cerberus.plugins.servercopy

import labs.cerberus.ts.voice.VoiceConnection
import java.util.concurrent.TimeoutException

internal enum class CaptureStep(val label: String) {
    CONNECT("Verbindung zur Quelle"), READ("Struktur auslesen"), VALIDATE("Struktur prüfen"), SAVE("Vorlage speichern")
}
internal class CaptureFailure(val step: CaptureStep, cause: Exception) : Exception(cause)

/** A disconnect failure must not discard an otherwise successful capture or mask a read failure. */
internal fun captureSource(
    name: String, host: String, port: Int,
    connect: () -> VoiceConnection,
    connected: (VoiceConnection) -> Unit,
    progress: (CaptureStep) -> Unit,
    save: (Snapshot) -> Unit
): Snapshot {
    fun <T> step(stage: CaptureStep, action: () -> T): T {
        progress(stage)
        return try { action() } catch (failure: Exception) { throw CaptureFailure(stage, failure) }
    }
    val client = step(CaptureStep.CONNECT, connect)
    var primary: Exception? = null
    var closeWarning: String? = null
    var snapshot: Snapshot
    try {
        connected(client)
        val visible = step(CaptureStep.READ, client::readServerStructure)
        snapshot = step(CaptureStep.VALIDATE) { Snapshot.capture(name, host, port, visible) }
    } catch (failure: Exception) {
        primary = failure
        throw failure
    } finally {
        try { client.close() } catch (failure: Exception) {
            if (primary != null) { if (primary !== failure) primary.addSuppressed(failure) }
            else closeWarning = "Quelle wurde gelesen; sauberes Abmelden nicht bestätigt (${failure.javaClass.simpleName})."
        }
    }
    closeWarning?.let { snapshot = snapshot.copy(warnings = snapshot.warnings + it) }
    step(CaptureStep.SAVE) { save(snapshot) }
    return snapshot
}

internal fun captureFailureMessage(failure: CaptureFailure): String {
    val reason = failure.cause!!
    val rejection = generateSequence(reason) { it.cause }.take(12).firstNotNullOfOrNull { cause ->
        when (cause.message) {
            "VOICE_IDENTITY_REJECTED" -> "Die Quelle lehnt die Client-Identität ab. Framework aktualisieren; die gespeicherte Identität benötigt möglicherweise eine höhere Sicherheitsstufe."
            "VOICE_PASSWORD_REJECTED" -> "Der Quellserver hat das Server-Passwort abgelehnt."
            "VOICE_BANNED" -> "Der Quellserver hat den Client gesperrt. Eine Freigabe durch seine Serververwaltung ist erforderlich."
            "VOICE_FLOOD_REJECTED" -> "Der Quellserver begrenzt die Verbindungen. Vor einem erneuten Versuch warten."
            "VOICE_VERSION_REJECTED" -> "Der Quellserver lehnt die Client-Version ab. Framework aktualisieren."
            "VOICE_CLONES_REJECTED" -> "Der Quellserver erlaubt keine weitere Verbindung mit dieser Identität. Vorherigen Client trennen."
            else -> null
        }
    }
    if (rejection != null) return rejection
    val timeout = generateSequence(reason) { it.cause }.take(12).any { it is TimeoutException }
    if (failure.step == CaptureStep.CONNECT && timeout) return "Zeitüberschreitung beim Verbinden mit der Quelle. Voice-UDP-Port und Erreichbarkeit prüfen. Bei geschützten Servern das Server-Passwort eingeben und das Framework auf den Stand mit Passwortkorrektur aktualisieren."
    return "${failure.step.label} fehlgeschlagen (${reason.javaClass.simpleName}). " + when (failure.step) {
        CaptureStep.CONNECT -> "Voice-UDP-Port, Erreichbarkeit und Server-Passwort prüfen."
        CaptureStep.READ -> "Verbindung, Sichtbarkeit und Leserechte des Clients prüfen."
        CaptureStep.VALIDATE -> "Die gelesene Channel-Struktur ist unvollständig oder ungültig."
        CaptureStep.SAVE -> "Schreibrechte und freien Speicher im Plugin-Datenverzeichnis prüfen."
    }
}
