package labs.cerberus.plugins.servercopy

import labs.cerberus.ts.query.*

data class ImportOptions(val rootName: String, val parentId: Int = 0, val copyPermissions: Boolean = false) {
    fun validated() = apply { require(rootName.isNotBlank() && rootName.length <= 25 && rootName.none(Char::isISOControl)) { "Zielname: 1–25 Zeichen." }; require(parentId >= 0) }
}
data class ImportResult(val rootId: Int, val channels: Map<Int,Int>, val groups: Map<String,Int>, val warnings: List<String>)
class CopyEngine(private val execute: (QueryCommand)->QueryResponse) {
    private fun query(name: String, parameters: Row = emptyMap()) = execute(QueryCommand(name,parameters)).checked().rows
    fun plan(snapshot: Snapshot, options: ImportOptions): Map<String,Any> {
        snapshot.validated(); options.validated()
        val channels=query("channellist")
        require(options.parentId == 0 || channels.any { it["cid"] == "${options.parentId}" }) { "Ziel-Parent existiert nicht." }
        require(channels.none { (it["pid"] ?: "0") == "${options.parentId}" && it["channel_name"] == options.rootName }) { "Ein Channel dieses Namens existiert bereits im Ziel. Anderen Zielnamen wählen." }
        for (kind in listOf("server","channel")) {
            val existing=query("${kind}grouplist").map { it["name"] }.toSet()
            val names=snapshot.groups.filter { it.kind == kind }.map { groupName(options,it) }
            require(names.distinct().size == names.size && names.none { it in existing }) { "Gruppennamen kollidieren im Ziel. Anderen Zielnamen wählen." }
        }
        return mapOf("rootName" to options.rootName,"parentId" to options.parentId,"channels" to snapshot.channels.size,"groups" to snapshot.groups.size,
            "copyPermissions" to options.copyPermissions,"channelNames" to snapshot.orderedChannels().map { it.getValue("channel_name") },
            "groupNames" to snapshot.groups.map { groupName(options,it) },"warnings" to (snapshot.warnings + "Es werden ausschließlich neue Objekte angelegt. Bestehende Default-Channels und Gruppenzuweisungen bleiben erhalten."))
    }
    private fun groupName(options: ImportOptions,group: CopyGroup) = "${options.rootName} · ${group.name}".take(30)
    fun apply(snapshot: Snapshot, options: ImportOptions, progress: (String)->Unit = {}, journal: (String,Int)->Unit = {_,_->}): ImportResult {
        plan(snapshot,options)
        val uid=query("serverinfo").single()["virtualserver_unique_identifier"] ?: error("Zielserver-Identität fehlt.")
        fun sameServer() { check(query("serverinfo").single()["virtualserver_unique_identifier"] == uid) { "Zielserver hat sich geändert. Import abgebrochen." } }
        val warnings=mutableListOf<String>(); val channels=linkedMapOf<Int,Int>(); val groups=linkedMapOf<String,Int>()
        sameServer()
        val lastSibling=query("channellist").filter { (it["pid"] ?: "0") == "${options.parentId}" }.let { siblings ->
            val predecessors=siblings.mapNotNull { it["channel_order"]?.toIntOrNull() }.toSet()
            siblings.mapNotNull { it["cid"]?.toIntOrNull() }.singleOrNull { it !in predecessors } ?: 0
        }
        val root=query("channelcreate",mapOf("channel_name" to options.rootName,"cpid" to "${options.parentId}","channel_order" to "$lastSibling","channel_flag_permanent" to "1")).single().getValue("cid").toInt()
        journal("root",root)
        for (row in snapshot.orderedChannels()) {
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            sameServer()
            val sourceId=row.getValue("cid").toInt(); val parent=(row["pid"] ?: row["cpid"] ?: "0").toInt(); val predecessor=(row["channel_order"] ?: "0").toInt()
            val properties=row.filterKeys { it in CHANNEL_SETTINGS } + mapOf("channel_name" to row.getValue("channel_name"),"cpid" to "${if(parent==0)root else channels.getValue(parent)}",
                "channel_order" to "${if(predecessor==0)0 else channels.getValue(predecessor)}","channel_flag_permanent" to "1")
            val id=query("channelcreate",properties).single().getValue("cid").toInt(); channels[sourceId]=id; journal("channel",id)
            progress("Channel ${channels.size}/${snapshot.channels.size}: ${row.getValue("channel_name")}")
            if(row["channel_flag_password"]=="1")warnings+="${row.getValue("channel_name")}: Quell-Passwort war nicht lesbar; Ziel-Channel hat kein Passwort."
        }
        val knownPermissions = if(options.copyPermissions) query("permissionlist").mapNotNull { it["permname"] ?: it["permsid"] }.toSet() else emptySet()
        for(group in snapshot.groups) {
            if(Thread.currentThread().isInterrupted)throw InterruptedException()
            sameServer()
            val key=if(group.kind=="server")"sgid" else "cgid"
            val id=query("${group.kind}groupadd",mapOf("name" to groupName(options,group),"type" to "1")).single().getValue(key).toInt()
            groups["${group.kind}:${group.id}"]=id; journal("${group.kind}-group",id)
            val permissions=if(options.copyPermissions)group.permissions else emptyList()
            val presentation=mapOf("sortid" to "i_group_sort_id","namemode" to "i_group_show_name_in_tree").mapNotNull { (field,name) -> group.properties[field]?.let { mapOf("permsid" to name,"permvalue" to it,"permnegated" to "0","permskip" to "0") } }
            for(permission in (permissions+presentation).associateBy { it["permsid"] }.values) {
                val name=permission["permsid"].orEmpty()
                if(name=="i_icon_id" && permission["permvalue"]!="0") { warnings+="${group.name}: Servergebundener Icon-Verweis wurde ausgelassen.";continue }
                if(!name.matches(Regex("[bi]_[a-z0-9_]+")) || (options.copyPermissions && name !in knownPermissions)) { warnings+="${group.name}: Recht $name auf dem Ziel nicht bekannt.";continue }
                val values=permission.filterKeys { it in if(group.kind=="server")setOf("permsid","permvalue","permnegated","permskip") else setOf("permsid","permvalue") }
                try { query("${group.kind}groupaddperm",values+(key to "$id")) }
                catch(failure: QueryException) { warnings+="${group.name}: Recht $name nicht gesetzt (TS ${failure.error.id})." }
            }
            progress("Gruppe ${groups.size}/${snapshot.groups.size}: ${group.name}")
        }
        return ImportResult(root,channels,groups,warnings)
    }
    companion object {
        private val CHANNEL_SETTINGS=setOf("channel_topic","channel_description","channel_codec","channel_codec_quality","channel_maxclients","channel_maxfamilyclients",
            "channel_flag_maxclients_unlimited","channel_flag_maxfamilyclients_unlimited","channel_flag_maxfamilyclients_inherited","channel_needed_talk_power","channel_name_phonetic","channel_codec_is_unencrypted")
    }
}
