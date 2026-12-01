import labs.cerberus.ts.*;
import labs.cerberus.ts.query.*;
import labs.cerberus.ts.voice.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.time.Duration;

/** Isolated real Framework; both source client and target Query are deterministic protocol partners. */
public class CopyIntegration {
 static class Target implements QueryConnection {
  boolean open=true;int next=100;final List<Map<String,String>> channels=new ArrayList<>();final Map<String,List<Map<String,String>>> groups=new HashMap<>();final List<String> operations=new CopyOnWriteArrayList<>();
  Target(){channels.add(new HashMap<>(Map.of("cid","1","pid","0","channel_order","0","channel_name","Lobby","channel_flag_default","1")));groups.put("server",new ArrayList<>());groups.put("channel",new ArrayList<>());}
  public boolean isOpen(){return open;}public boolean getSupportsNotifications(){return true;}
  public AutoCloseable onNotification(kotlin.jvm.functions.Function1<? super QueryNotification,kotlin.Unit> callback){return ()->{};}
  public AutoCloseable onDisconnect(kotlin.jvm.functions.Function1<? super Throwable,kotlin.Unit> callback){return ()->{};}
  public synchronized QueryResponse execute(QueryCommand command){
   var p=command.getParameters();List<Map<String,String>> rows=List.of();operations.add(command.getName());
   switch(command.getName()){
    case "version": rows=List.of(Map.of("version","6.0-fixture"));break;
    case "whoami":rows=List.of(Map.of("client_id","99","virtualserver_id","1","client_channel_id","1"));break;
    case "serverinfo":rows=List.of(Map.of("virtualserver_unique_identifier","copy-target","virtualserver_name","Copy QA","virtualserver_port","24871"));break;
    case "clientlist":rows=List.of();break;
    case "channellist":rows=channels.stream().map(Map::copyOf).toList();break;
    case "channelcreate":var row=new HashMap<>(p);row.put("cid",""+next++);row.put("pid",row.remove("cpid"));channels.add(row);rows=List.of(Map.of("cid",row.get("cid")));break;
    case "servergrouplist":rows=List.copyOf(groups.get("server"));break;
    case "channelgrouplist":rows=List.copyOf(groups.get("channel"));break;
    case "servergroupadd":case "channelgroupadd":String kind=command.getName().startsWith("server")?"server":"channel",key=kind.equals("server")?"sgid":"cgid";var group=Map.of(key,""+next++,"name",p.get("name"),"type","1");groups.get(kind).add(group);rows=List.of(group);break;
    case "permissionlist":rows=List.of(Map.of("permname","i_group_sort_id"),Map.of("permname","b_client_info_view"));break;
    case "servergroupaddperm":case "channelgroupaddperm":case "use":case "clientupdate":case "servernotifyregister":case "servernotifyunregister":break;
    default:throw new IllegalStateException("Unexpected fixture operation: "+command.getName());
   }return new QueryResponse(rows,new QueryError(0,"ok",Map.of()));
  }
  public void close(){open=false;}
 }
 static class Source implements VoiceProvider {
  int connects,closed;public String getId(){return "ts3j";}
  public VoiceConnection connect(String host,int port,String identity,String nickname,String password){
   if(!host.equals("source.invalid"))throw new IllegalArgumentException("Fixture host required");connects++;
   return new VoiceConnection(){
    boolean open=true;public boolean isConnected(){return open;}public int getClientId(){return 22;}public boolean getPaused(){return false;}public void setPaused(boolean value){}public int getBufferedPackets(){return 0;}
    public void move(int id,String pass){throw new AssertionError("Source client must never move");}public void sendOpus(byte[] packet){}public void clearAudio(){}public void privateMessage(int id,String message){}
    public AutoCloseable onOpus(kotlin.jvm.functions.Function2<? super Integer,? super byte[],kotlin.Unit> listener){return ()->{};}
    public VoiceServerStructure readServerStructure(){
     try{Thread.sleep(350);}catch(InterruptedException error){throw new IllegalStateException(error);}
     return new VoiceServerStructure(Map.of("virtualserver_name","Source"),List.of(
      Map.of("cid","3","pid","0","channel_order","9","channel_name","Second"),
      Map.of("cid","4","pid","9","channel_order","0","channel_name","Nested","channel_description","[b]Description[/b] <img src=x onerror=alert(1)>"),
      Map.of("cid","9","pid","0","channel_order","0","channel_name","First <unsafe>","channel_flag_default","1")),
      List.of(Map.of("sgid","7","name","Member","type","1","sortid","10")),List.of(Map.of("cgid","5","name","Guest","type","1")),
      List.of(new VoiceGroupPermissions("server",7,List.of(Map.of("permsid","b_client_info_view","permvalue","1","permnegated","0","permskip","0")))),List.of("Ein nicht lesbares Recht wurde ausgelassen."));
    }
    public void close(){if(open){open=false;closed++;}}
   };
  }
 }
 public static void main(String[] args)throws Exception{
  var base=Files.createTempDirectory("server-copy-integration-");var plugins=Files.createDirectory(base.resolve("plugins"));var target=new Target();var source=new Source();
  var env=new HashMap<>(System.getenv());env.put("CERBERUS_DATA_DIRECTORY",base.resolve("data").toString());env.put("CERBERUS_PLUGIN_DIRECTORY",plugins.toString());env.put("CERBERUS_PASSWORD","local-fixture-only");env.put("CERBERUS_TRANSPORT","SSH");env.put("CERBERUS_REST_HOST","127.0.0.1");env.put("CERBERUS_REST_PORT","5178");env.put("CERBERUS_WEB_ENABLED","true");
  var config=BotConfig.Companion.load(base.resolve("unused.properties"),env);
  try(var bot=new CerberusBot(config,source,connection->target)){
   bot.start();for(int i=0;i<200 && bot.getState()!=labs.cerberus.ts.event.BotState.CONNECTED;i++)Thread.sleep(25);
   var verbs=Set.of("GET","POST","PUT","DELETE","PATCH");var scopes=new HashSet<String>();for(var verb:verbs){scopes.add(verb+" /api/web/*");scopes.add(verb+" /api/plugins/*");}
   var admin=bot.getTokens().generate(scopes,Duration.ofHours(1));var read=bot.getTokens().generate(Set.of("GET /api/web/*","GET /api/plugins/*"),Duration.ofHours(1));
   var meta=base.resolve("metadata.json");var mapper=new ObjectMapper();Files.writeString(meta,mapper.writeValueAsString(Map.of("mode","fixture","url","http://127.0.0.1:5178","admin",admin,"read",read,"setup",bot.getWebAccounts().setupCode(),"data",base.resolve("data").toString())));Files.setPosixFilePermissions(meta,PosixFilePermissions.fromString("rw-------"));
   System.out.println("READY metadata="+meta);
   var input=new BufferedReader(new InputStreamReader(System.in));for(String line;(line=input.readLine())!=null;){if(line.equals("stop"))break;if(line.equals("dump"))System.out.println(mapper.writeValueAsString(Map.of("channels",target.channels,"groups",target.groups,"operations",target.operations,"connects",source.connects,"closed",source.closed)));}
  }
 }
}
