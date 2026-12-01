package labs.cerberus.plugins.servercopy

import labs.cerberus.ts.query.*
import java.nio.file.Path
import org.junit.jupiter.api.io.TempDir
import kotlin.test.*

class CopyEngineTest {
    @TempDir lateinit var directory: Path
    private fun row(id: Int,parent: Int,order: Int,name: String)=mapOf("cid" to "$id","pid" to "$parent","channel_order" to "$order","channel_name" to name,"channel_description" to "[b]$name[/b]")
    private fun snapshot()=Snapshot("11111111-1111-4111-8111-111111111111","Example","2026-12-01T12:00:00Z","source:9987",listOf(
        row(3,0,9,"Last"),row(4,9,0,"Child"),row(9,0,0,"First")+("channel_flag_default" to "1")+("channel_flag_password" to "1")),
        listOf(CopyGroup("server",7,"Member",mapOf("sortid" to "20"),listOf(mapOf("permsid" to "b_client_info_view","permvalue" to "1","permskip" to "1","permnegated" to "0")))),emptyList())
    private class Target {
        val commands=mutableListOf<QueryCommand>(); var sequence=100;var uid="target";var failAt:String?=null;var duplicateChannel=false;var duplicateGroup=false
        fun execute(command: QueryCommand): QueryResponse {
            commands+=command
            if(command.name==failAt)throw QueryException(QueryError(2568,"permission denied"))
            val rows=when(command.name) {
                "channellist" -> listOf(mapOf("cid" to "1","pid" to "0","channel_order" to "0","channel_name" to if(duplicateChannel)"Imported" else "Lobby"))
                "servergrouplist","channelgrouplist" -> if(duplicateGroup)listOf(mapOf("name" to "Imported · Member")) else emptyList()
                "serverinfo" -> listOf(mapOf("virtualserver_unique_identifier" to uid))
                "channelcreate" -> listOf(mapOf("cid" to "${sequence++}"))
                "servergroupadd" -> listOf(mapOf("sgid" to "${sequence++}"))
                "channelgroupadd" -> listOf(mapOf("cgid" to "${sequence++}"))
                "permissionlist" -> listOf(mapOf("permname" to "b_client_info_view"),mapOf("permname" to "i_group_sort_id"))
                else -> emptyList()
            }
            return QueryResponse(rows,QueryError(0,"ok"))
        }
    }
    @Test fun `import remaps parents predecessors and permission names and never changes the default or existing objects`() {
        val target=Target();val recorded=mutableListOf<Pair<String,Int>>()
        val result=CopyEngine(target::execute).apply(snapshot(),ImportOptions("Imported",copyPermissions=true),journal={kind,id->recorded+=kind to id})
        assertEquals(100,result.rootId);assertEquals(mapOf(9 to 101,4 to 102,3 to 103),result.channels)
        val creates=target.commands.filter { it.name=="channelcreate" }
        assertEquals("1",creates[0].parameters["channel_order"])
        assertEquals("100",creates[1].parameters["cpid"]);assertEquals("101",creates[2].parameters["cpid"])
        assertEquals("101",creates[3].parameters["channel_order"])
        assertEquals("[b]Child[/b]",creates[2].parameters["channel_description"])
        assertTrue(creates.none { "channel_flag_default" in it.parameters || "channel_password" in it.parameters })
        assertTrue(target.commands.none { it.name.endsWith("del") || it.name in setOf("channeledit","servergroupaddclient","channeldelete","serveredit") })
        val rights=target.commands.single { it.name=="servergroupaddperm" && it.parameters["permsid"]=="b_client_info_view" }
        assertEquals("104",rights.parameters["sgid"]);assertEquals("1",rights.parameters["permskip"])
        assertEquals(5,recorded.size);assertTrue(result.warnings.any { "kein Passwort" in it })
    }
    @Test fun `name collisions and malformed order graphs fail before any writes`() {
        for(target in listOf(Target().also { it.duplicateChannel=true },Target().also { it.duplicateGroup=true })) {
            assertFailsWith<IllegalArgumentException> { CopyEngine(target::execute).apply(snapshot(),ImportOptions("Imported")) }
            assertTrue(target.commands.none { it.name.endsWith("create") || it.name.endsWith("add") })
        }
        val target=Target()
        assertFailsWith<IllegalArgumentException> { CopyEngine(target::execute).apply(snapshot().copy(channels=listOf(row(1,0,2,"A"),row(2,0,1,"B"))),ImportOptions("Imported")) }
        assertTrue(target.commands.isEmpty())
        assertFailsWith<IllegalArgumentException> { snapshot().copy(channels=listOf(row(1,99,0,"A"))).validated() }
    }
    @Test fun `failed imports retain an exact created object journal and never perform destructive rollback`() {
        val target=Target();val journal=mutableListOf<Pair<String,Int>>();target.failAt="servergroupadd"
        assertFailsWith<QueryException> { CopyEngine(target::execute).apply(snapshot(),ImportOptions("Imported"),journal={kind,id->journal+=kind to id}) }
        assertEquals(listOf("root","channel","channel","channel"),journal.map { it.first })
        assertFalse(target.commands.any { "del" in it.name })
    }
    @Test fun `permission failures are explicit and disabling permission copy only applies group presentation`() {
        val target=Target();target.failAt="servergroupaddperm"
        val result=CopyEngine(target::execute).apply(snapshot(),ImportOptions("Imported",copyPermissions=true))
        assertTrue(result.warnings.any { "TS 2568" in it })
        val other=Target();CopyEngine(other::execute).apply(snapshot(),ImportOptions("Imported",copyPermissions=false))
        assertFalse(other.commands.any { it.parameters["permsid"]=="b_client_info_view" })
        assertTrue(other.commands.any { it.parameters["permsid"]=="i_group_sort_id" })
    }
    @Test fun `server bound icon IDs are not copied onto unrelated destination icons`() {
        val original=snapshot();val group=original.groups.single()
        val source=original.copy(groups=listOf(group.copy(permissions=group.permissions+mapOf("permsid" to "i_icon_id","permvalue" to "12345"))))
        val target=Target();val result=CopyEngine(target::execute).apply(source,ImportOptions("Imported",copyPermissions=true))
        assertFalse(target.commands.any { it.parameters["permsid"]=="i_icon_id" })
        assertTrue(result.warnings.any { "Icon-Verweis" in it })
    }
    @Test fun `destination identity change aborts further creations`() {
        val target=Target();var reads=0
        val engine=CopyEngine { command -> if(command.name=="serverinfo" && ++reads==3)target.uid="other";target.execute(command) }
        assertFailsWith<IllegalStateException> { engine.apply(snapshot(),ImportOptions("Imported")) }
        assertEquals(1,target.commands.count { it.name=="channelcreate" })
    }
    @Test fun `snapshots survive reload export roundtrip and deletion without trusting filesystem paths`() {
        val snapshot=snapshot().validated();val store=SnapshotStore(directory)
        store.save(snapshot);val reloaded=SnapshotStore(directory)
        assertEquals(snapshot,reloaded.load(snapshot.id));assertEquals(snapshot,Snapshot.read(snapshot.values()::get))
        assertEquals(listOf(9,4,3),reloaded.load(snapshot.id).orderedChannels().map { it.getValue("cid").toInt() })
        assertFailsWith<IllegalArgumentException> { store.load("../../config") }
        assertFailsWith<IllegalArgumentException> { store.save(snapshot) }
        store.delete(snapshot.id);assertTrue(store.list().isEmpty())
    }
}
