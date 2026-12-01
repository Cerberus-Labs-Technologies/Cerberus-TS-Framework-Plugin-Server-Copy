package labs.cerberus.plugins.servercopy

import labs.cerberus.ts.plugin.JavaPlugin
import labs.cerberus.ts.voice.*
import labs.cerberus.ts.web.WebPage
import labs.cerberus.ts.rest.*
import labs.cerberus.ts.configuration.YamlConfiguration
import java.nio.file.*
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ServerCopyPlugin : JavaPlugin() {
    private val worker=Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("cerberus-server-copy").factory())
    private val busy=AtomicBoolean(); private val stopping=AtomicBoolean()
    @Volatile private var connection: VoiceConnection?=null
    @Volatile private var job: Map<String,Any?> = mapOf("phase" to "idle","message" to "Bereit.")
    lateinit var snapshots: SnapshotStore; private set
    override fun onEnable() {
        check(VoiceConnection::class.java.methods.any { it.name == "readServerStructure" }) { "Framework aktualisieren: Die Client-Struktur-API fehlt." }
        saveDefaultConfig(); snapshots=SnapshotStore(dataFolder.toPath().resolve("snapshots"))
        own(AutoCloseable {
            stopping.set(true); try { connection?.close() } finally { worker.shutdownNow(); worker.awaitTermination(3,TimeUnit.SECONDS) }
        })
        getCommand("servercopy")!!.setExecutor { sender,_,_,args ->
            when(args.firstOrNull()?.lowercase()) {
                "status" -> sender.sendMessage(job["message"].toString())
                "list" -> snapshots.list().forEach { sender.sendMessage("${it.id}: ${it.name} (${it.channels.size} Channels)") }
                else -> sender.sendMessage("Server Copy im Webinterface öffnen: Quelle verbinden, Vorlage speichern, Import prüfen und starten. !servercopy status|list")
            }; true
        }
        if(server.web.isAvailable) {
            server.web.registerController(CopyController(this))
            server.web.registerPage(WebPage("control","Server Copy","Sichtbare Strukturen mit einem echten Client sichern und auf diesen Server übertragen.","index.js","style.css",70),
                mapOf("index.js" to "web/index.js","style.css" to "web/style.css"))
        }
    }
    fun status() = mapOf("busy" to busy.get(),"job" to job,"snapshots" to snapshots.list().map(Snapshot::summary))
    private fun submit(phase: String, action: ()->Map<String,Any?>): Map<String,Any?> {
        check(!stopping.get() && busy.compareAndSet(false,true)) { "Eine Kopieraktion läuft bereits." }
        job=mapOf("phase" to phase,"message" to if(phase=="capturing")"Client verbindet sich mit der Quelle …" else "Import wird vorbereitet …")
        try {
            worker.execute {
                try { val result=action(); job=mapOf("phase" to "done","message" to "Aktion abgeschlossen.","result" to result) }
                catch(failure: Exception) {
                    val message=when(failure) {
                        is CaptureFailure -> captureFailureMessage(failure)
                        is IllegalArgumentException,is IllegalStateException -> failure.message ?: "Ungültige Struktur."
                        is labs.cerberus.ts.query.QueryException -> "TeamSpeak hat die Aktion abgelehnt (TS ${failure.error.id}). Bereits angelegte Objekte stehen im Importprotokoll."
                        else -> "Aktion fehlgeschlagen (${failure.javaClass.simpleName}). Verbindung, Sichtbarkeit und Rechte prüfen." + if(phase=="importing") " Bereits angelegte Objekte stehen im Importprotokoll." else ""
                    }
                    job=mapOf("phase" to "error","message" to message); logger.warning(message)
                } finally { connection=null; busy.set(false) }
            }
        } catch(failure: Exception) { busy.set(false); throw failure }
        return status()
    }
    fun capture(values: Map<String,Any?>): Map<String,Any?> {
        require(values.keys.all { it in setOf("host","port","password","name","nickname") })
        val host=(values["host"] as? String)?.trim().orEmpty()
        require(host.isNotEmpty() && host.length<=253 && host.none { it.isWhitespace() || it.isISOControl() || it in "/\\@?#" } && !host.contains("://")) { "Server-Host ohne URL angeben." }
        val number=values["port"] as? Number ?: throw IllegalArgumentException("Voice-Port fehlt."); val port=number.toInt(); require(number.toDouble()==port.toDouble() && port in 1..65535) { "Voice-Port: ganze Zahl zwischen 1 und 65535." }
        val name=(values["name"] as? String)?.trim().orEmpty(); require(name.isNotEmpty() && name.length<=80 && name.none(Char::isISOControl)) { "Vorlagenname: 1–80 Zeichen." }
        val nickname=(values["nickname"] as? String)?.trim()?.takeIf(String::isNotEmpty) ?: "Cerberus Server Copy"
        require(nickname.length in 3..30 && nickname.none(Char::isISOControl)) { "Clientname: 3–30 Zeichen." }
        val password=(values["password"] as? String)?.takeIf(String::isNotEmpty); require(password==null || password.length<=128)
        return submit("capturing") {
            val identityKey=java.security.MessageDigest.getInstance("SHA-256").digest("${host.lowercase(java.util.Locale.ROOT)}:$port".toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
            val identity=dataFolder.toPath().resolve("identities").resolve("$identityKey.ini")
            val provider=getService(VoiceService::class.java).provider("ts3j")
            val snapshot=captureSource(name,host,port,
                connect={ provider.connect(host,port,identity.toString(),nickname,password) },
                connected={ client -> connection=client; check(!stopping.get()) { "Plugin wird deaktiviert." } },
                progress={ step -> job=mapOf("phase" to "capturing","step" to step.name.lowercase(),"message" to "${step.label} …") },
                save=snapshots::save)
            mapOf("snapshot" to snapshot.summary(),"warnings" to snapshot.warnings)
        }
    }
    fun options(values: Map<String,Any?>): ImportOptions {
        require(values.keys.all { it in setOf("rootName","parentId","copyPermissions","confirmation") })
        val parent=values["parentId"] as? Number ?: throw IllegalArgumentException("Parent-ID fehlt.")
        require(parent.toDouble() == parent.toInt().toDouble()) { "Parent-ID muss ganzzahlig sein." }
        val permissions=values["copyPermissions"] as? Boolean ?: throw IllegalArgumentException("Rechte-Option fehlt.")
        return ImportOptions(values["rootName"] as? String ?: "",parent.toInt(),permissions).validated()
    }
    fun plan(id: String,values: Map<String,Any?>): Map<String,Any> {
        check(!busy.get()) { "Eine Kopieraktion läuft bereits." }
        return CopyEngine(server.teamSpeak::execute).plan(snapshots.load(id),options(values))
    }
    fun apply(id: String,values: Map<String,Any?>): Map<String,Any?> {
        val snapshot=snapshots.load(id); val options=options(values)
        require(values["confirmation"] == options.rootName) { "Zum Import den Zielnamen als Bestätigung eingeben." }
        return submit("importing") {
            val log=dataFolder.toPath().resolve("imports").resolve("${Instant.now().toEpochMilli()}-${UUID.randomUUID()}.yml")
            val journal=YamlConfiguration.loadConfiguration(log)
            journal.set("snapshot",id); journal.set("root-name",options.rootName); journal.set("started-at",Instant.now().toString()); journal.save()
            val created=mutableListOf<Map<String,Any>>()
            try {
                val result=CopyEngine(server.teamSpeak::execute).apply(snapshot,options,{ message -> job=mapOf("phase" to "importing","message" to message) },{ kind,objectId ->
                    created+=mapOf("kind" to kind,"id" to objectId); journal.set("created",created.toList()); journal.save()
                })
                journal.set("complete",true); journal.set("warnings",result.warnings); journal.save()
                mapOf("rootId" to result.rootId,"channels" to result.channels.size,"groups" to result.groups.size,"warnings" to result.warnings,"journal" to log.fileName.toString())
            } catch(failure: Exception) { journal.set("complete",false); journal.set("failure",failure.javaClass.simpleName); journal.save();throw failure }
        }
    }
    fun delete(id: String): Map<String,Any?> { check(!busy.get()) { "Eine Kopieraktion läuft bereits." }; snapshots.delete(id);return status() }
}
@RestController("")
class CopyController(private val plugin: ServerCopyPlugin) {
    private fun <T> checked(action: ()->T): T = try { action() }
        catch(failure: IllegalArgumentException) { throw RestException(400,failure.message ?: "Ungültige Eingabe.") }
        catch(failure: IllegalStateException) { throw RestException(409,failure.message ?: "Aktion nicht möglich.") }
    @RequestMapping(RequestMethod.GET,"/status") fun status()=checked { plugin.status() }
    @RequestMapping(RequestMethod.GET,"/snapshots/{id}") fun detail(@PathParam("id") id: String)=checked { plugin.snapshots.load(id).values() }
    @RequestMapping(RequestMethod.POST,"/capture") fun capture(@RequestBody values: Map<String,Any?>)=checked { plugin.capture(values) }
    @RequestMapping(RequestMethod.POST,"/snapshots/{id}/plan") fun plan(@PathParam("id") id: String,@RequestBody values: Map<String,Any?>)=checked { plugin.plan(id,values) }
    @RequestMapping(RequestMethod.POST,"/snapshots/{id}/apply") fun apply(@PathParam("id") id: String,@RequestBody values: Map<String,Any?>)=checked { plugin.apply(id,values) }
    @RequestMapping(RequestMethod.DELETE,"/snapshots/{id}") fun delete(@PathParam("id") id: String)=checked { plugin.delete(id) }
}
