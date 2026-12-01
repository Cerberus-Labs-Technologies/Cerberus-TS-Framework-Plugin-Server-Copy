package labs.cerberus.plugins.servercopy

import labs.cerberus.ts.configuration.YamlConfiguration
import labs.cerberus.ts.voice.VoiceServerStructure
import java.nio.file.*
import java.time.Instant
import java.util.UUID

typealias Row = Map<String, String>
data class CopyGroup(val kind: String, val id: Int, val name: String, val properties: Row, val permissions: List<Row>)
data class Snapshot(val id: String, val name: String, val createdAt: String, val source: String, val channels: List<Row>, val groups: List<CopyGroup>, val warnings: List<String>) {
    fun values(): Map<String, Any?> = mapOf("version" to 1, "id" to id, "name" to name, "createdAt" to createdAt, "source" to source,
        "channels" to channels, "groups" to groups.map { mapOf("kind" to it.kind, "id" to it.id, "name" to it.name, "properties" to it.properties, "permissions" to it.permissions) }, "warnings" to warnings)
    fun summary() = mapOf("id" to id, "name" to name, "createdAt" to createdAt, "source" to source, "channels" to channels.size,
        "serverGroups" to groups.count { it.kind == "server" }, "channelGroups" to groups.count { it.kind == "channel" }, "warnings" to warnings)
    fun validated(): Snapshot {
        require(id.matches(Regex("[a-f0-9-]{36}")) && UUID.fromString(id).toString() == id) { "Ungültige Vorlagen-ID." }
        require(name.isNotBlank() && name.length <= 80 && name.none(Char::isISOControl)) { "Vorlagenname: 1–80 Zeichen." }
        require(channels.size in 1..512 && groups.size <= 256) { "Vorlage zu groß oder ohne Channels." }
        val ids = channels.map { it["cid"]?.toIntOrNull()?.also { id -> require(id > 0) } ?: error("Channel-ID fehlt.") }
        require(ids.distinct().size == ids.size) { "Doppelte Channel-ID." }
        channels.forEach { require(!it["channel_name"].isNullOrBlank() && it.getValue("channel_name").length <= 40) { "Channelname fehlt oder ist zu lang." } }
        orderedChannels() // Validate parent and predecessor graphs before writing anything to the destination.
        require(groups.map { it.kind to it.id }.distinct().size == groups.size)
        groups.forEach { require(it.kind in setOf("server", "channel") && it.id > 0 && it.name.isNotBlank()) }
        return this
    }
    fun orderedChannels(): List<Row> {
        val byId = channels.associateBy { it.getValue("cid").toInt() }
        fun parent(row: Row) = (row["pid"] ?: row["cpid"] ?: "0").toInt()
        require(channels.all { parent(it) == 0 || parent(it) in byId }) { "Ein Parent-Channel fehlt in der lesbaren Struktur. Vorlage kann nicht vollständig angelegt werden." }
        val result = mutableListOf<Row>()
        val visited = mutableSetOf<Int>()
        fun children(parentId: Int, depth: Int) {
            require(depth <= 30) { "Channel-Struktur zu tief oder zyklisch." }
            val siblings = channels.filter { parent(it) == parentId }
            val remaining = siblings.associateBy { it.getValue("cid").toInt() }.toMutableMap()
            var previous = 0
            while (remaining.isNotEmpty()) {
                val next = remaining.values.filter { (it["channel_order"] ?: "0").toInt() == previous }
                require(next.size == 1) { "Channel-Anordnung ist unvollständig oder mehrdeutig." }
                val row = next.single(); val id = row.getValue("cid").toInt()
                require(visited.add(id)) { "Zyklische Channel-Struktur." }
                remaining.remove(id); result += row; children(id, depth + 1); previous = id
            }
        }
        children(0, 0)
        require(result.size == channels.size) { "Zyklische Channel-Struktur." }
        return result
    }
    companion object {
        fun capture(name: String, host: String, port: Int, visible: VoiceServerStructure): Snapshot {
            val groups = listOf("server" to visible.serverGroups, "channel" to visible.channelGroups).flatMap { (kind, rows) -> rows.map { row ->
                val id = row.getValue(if (kind == "server") "sgid" else "cgid").toInt()
                CopyGroup(kind, id, row.getValue("name"), row.filterKeys { it in setOf("sortid", "namemode") },
                    visible.groupPermissions.firstOrNull { it.kind == kind && it.id == id }?.permissions.orEmpty())
            } }
            return Snapshot(UUID.randomUUID().toString(), name, Instant.now().toString(), "$host:$port", visible.channels, groups,
                visible.warnings + listOf("Channel-Passwörter und Benutzer-/Gruppenzuweisungen sind nicht Bestandteil der Kopie.", "Icons und Dateien werden nicht übertragen; kopierte Beschreibungen können externe oder servergebundene Links enthalten.")).validated()
        }
        fun read(get: (String) -> Any?): Snapshot {
            require((get("version") as? Number)?.toInt() == 1) { "Unbekanntes Vorlagenformat." }
            fun row(value: Any?): Row = (value as? Map<*, *>)?.entries?.associate { (k,v) -> require(k is String && v is String); k to v } ?: error("Ungültiger Datensatz.")
            val channels = (get("channels") as? List<*>)?.map(::row) ?: error("Channels fehlen.")
            val groups = (get("groups") as? List<*>)?.map { value ->
                val item = value as? Map<*, *> ?: error("Ungültige Gruppe.")
                CopyGroup(item["kind"] as String, (item["id"] as Number).toInt(), item["name"] as String, row(item["properties"]), (item["permissions"] as List<*>).map(::row))
            } ?: error("Gruppen fehlen.")
            return Snapshot(get("id") as String, get("name") as String, get("createdAt") as String, get("source") as String, channels, groups,
                (get("warnings") as? List<*>)?.map { it as String }.orEmpty()).validated()
        }
    }
}
class SnapshotStore(private val directory: Path) {
    init { Files.createDirectories(directory) }
    private fun path(id: String): Path { require(id.matches(Regex("[a-f0-9-]{36}"))); return directory.resolve("$id.yml") }
    @Synchronized fun list(): List<Snapshot> = Files.list(directory).use { paths -> paths.filter { it.fileName.toString().matches(Regex("[a-f0-9-]{36}\\.yml")) }.map { load(it.fileName.toString().removeSuffix(".yml")) }.toList().sortedByDescending { it.createdAt } }
    @Synchronized fun load(id: String): Snapshot { val file=path(id); require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) { "Vorlage nicht gefunden." }; return Snapshot.read(YamlConfiguration.loadConfiguration(file)::get) }
    @Synchronized fun save(snapshot: Snapshot) {
        snapshot.validated(); require(list().size < 50) { "Maximal 50 gespeicherte Vorlagen." }
        val temporary=Files.createTempFile(directory, ".snapshot-", ".yml")
        try {
            val config=YamlConfiguration.loadConfiguration(temporary); snapshot.values().forEach(config::set); config.save(temporary)
            require(Files.size(temporary) <= 1024*1024) { "Vorlage überschreitet 1 MiB." }
            require(!Files.exists(path(snapshot.id)))
            try { Files.move(temporary,path(snapshot.id),StandardCopyOption.ATOMIC_MOVE) } catch (_: AtomicMoveNotSupportedException) { Files.move(temporary,path(snapshot.id)) }
        } finally { Files.deleteIfExists(temporary) }
    }
    @Synchronized fun delete(id: String) { require(Files.deleteIfExists(path(id))) { "Vorlage nicht gefunden." } }
}
