package cn.xiaobingkuai123.mcai;

import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.geysermc.cumulus.form.impl.simple.SimpleFormImpl;
import org.geysermc.cumulus.response.impl.SimpleFormResponseImpl;
import org.geysermc.cumulus.response.result.FormResponseResult;
import org.geysermc.floodgate.api.FloodgateApi;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class MenuReturnTest {
    @TempDir Path data;
    static class Plugin extends McAI {
        int resolutions;
        SimpleFormImpl form;
        @Override boolean shouldUseBedrockGui(Player player) {return ++resolutions==1;}
        @Override public FloodgateApi getFloodgateApi() {
            return proxy(FloodgateApi.class,(self,method,args)->{
                assertEquals("sendForm",method.getName());
                form=(SimpleFormImpl)args[1];return true;
            });
        }
    }
    private static <T> T proxy(Class<T> type,java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},handler));
    }
    private static void set(Class<?> type,Object target,String name,Object value) throws Exception {
        var field=type.getDeclaredField(name);field.setAccessible(true);field.set(target,value);
    }
    @ParameterizedTest @ValueSource(booleans={true,false})
    void returnsToClickedPageWithoutResolvingAgain(boolean direct) throws Exception {
        var field=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");field.setAccessible(true);
        var plugin=(Plugin)((sun.misc.Unsafe)field.get(null)).allocateInstance(Plugin.class);
        ConfigurationFixtures.initialize(plugin);
        set(McAI.class,plugin,"candidateConfiguration",new ThreadLocal<>());
        set(McAI.class,plugin,"sessionViews",new ConcurrentHashMap<>());
        set(JavaPlugin.class,plugin,"isEnabled",true);
        set(JavaPlugin.class,plugin,"logger",java.util.logging.Logger.getAnonymousLogger());
        set(JavaPlugin.class,plugin,"dataFolder",data.toFile());
        Files.createDirectory(data.resolve("gui"));
        for(String file:RuntimeConfiguration.FILES)Files.copy(Path.of("src/main/resources",file),data.resolve(file));
        var gui=RuntimeConfiguration.load(data.toFile(),"gui/bedrock.yml");
        String parent=direct?"main":"groups";
        gui.set("menus.main.direct-groups",direct);
        gui.set("menus.main.button-order",direct?List.of("deepseek","openai"):List.of("chat"));
        gui.set("menus.main.page-size",1);
        gui.set("menus.groups.page-size",1);
        gui.set("menus."+parent+".title","text:"+parent+" {page}");
        gui.set("navigation.next.text","text:Next");
        gui.set("navigation.back.text","text:Back");
        gui.save(data.resolve("gui/bedrock.yml").toFile());
        plugin.publishConfiguration(ConfigurationFixtures.prepare(plugin,RuntimeConfiguration.load(data.toFile(),"config.yml")));
        var replies=new LinkedBlockingQueue<Runnable>();
        plugin.schedulerAdapter=new SchedulerAdapter() {
            public void runTask(CommandSender sender,Runnable task){replies.add(task);}
            public void runTaskLater(CommandSender sender,Runnable task,long ticks){}
            public void runGlobalTask(Runnable task){replies.add(task);}
            public void runAsync(Runnable task){task.run();}
        };
        plugin.economyManager=new EconomyManager(plugin) {
            @Override boolean isPointPurchaseAvailable(){return false;}
        };
        UUID id=UUID.randomUUID();
        var permissions=new HashSet<>(Set.of("mcai.use"));
        Player player=proxy(Player.class,(self,method,args)->switch(method.getName()) {
            case "locale" -> Locale.US;
            case "getUniqueId" -> id;
            case "isOnline" -> true;
            case "hasPermission" -> permissions.contains(args[0]);
            default -> null;
        });
        try(var db=new ConversationRepository(data.resolve("sessions.db").toFile(),5000,100,uuid->CompletableFuture.completedFuture(100))) {
            plugin.sessions=db;
            GroupMenus.main(plugin,player);runReply(replies);
            if(!direct)click(plugin,0,replies);
            assertEquals(parent+" 1",plugin.form.title());
            click(plugin,index(plugin.form,"Next"),replies);
            assertEquals(parent+" 2",plugin.form.title());
            click(plugin,0,replies);
            assertNotEquals(parent+" 2",plugin.form.title());
            click(plugin,index(plugin.form,"Back"),replies);
            if(direct)runReply(replies);
            assertEquals(parent+" 2",plugin.form.title());
            assertEquals(1,plugin.resolutions);
            if(direct) {
                // A stale form may not take the player back into a retired configuration.
                var previous=plugin.runtime;
                plugin.publishConfiguration(ConfigurationFixtures.prepare(plugin,RuntimeConfiguration.load(data.toFile(),"config.yml")));
                assertNotSame(previous,plugin.runtime);
                var stale=plugin.form;
                click(plugin,0,replies);
                assertSame(stale,plugin.form);
            }
        } finally {plugin.runtime.retire();}
    }
    private static int index(SimpleFormImpl form,String label) {
        for(int i=0;i<form.buttons().size();i++)if(form.buttons().get(i).text().equals(label))return i;
        throw new AssertionError(form.buttons());
    }
    private static void click(Plugin plugin,int index,BlockingQueue<Runnable> replies) throws Exception {
        var form=plugin.form;
        form.callResultHandler(FormResponseResult.valid(SimpleFormResponseImpl.of(index,form.buttons().get(index))));
        runReply(replies);
    }
    private static void runReply(BlockingQueue<Runnable> replies) throws Exception {
        var action=replies.poll(5,TimeUnit.SECONDS);
        assertNotNull(action,"scheduled GUI action");action.run();
    }
}
