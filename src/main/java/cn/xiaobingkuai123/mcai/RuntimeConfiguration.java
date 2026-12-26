package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.*;
import com.google.gson.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.util.*;
import java.util.function.Predicate;

/** Validated configuration generation. All maps retain administrator order. */
final class RuntimeConfiguration {
    static final List<String> FILES = List.of("config.yml", "groups.yml", "permissions.yml", "gui/java.yml", "gui/bedrock.yml");
    static void requireFiles(File folder) {
        var missing = FILES.stream().filter(name -> !new File(folder, name).isFile()).toList();
        if (!missing.isEmpty()) throw error(folder.toString(), "missing configuration files " + missing
                + "; rebuild all five configuration files manually; preserve sessions.db, SQLite history and dayuse.yml");
    }
    record Option(String group, String id, String name, List<String> description, String adapter,
                  String model, int cost, String state, String display, String parameters) {
        String key() { return group + "/" + id; }
    }
    record Group(String id, String name, List<String> description, Map<String, Option> options) {}
    record Connection(String id, String provider, String protocol, String key, String base, String version,
                      Map<String,String> headers, String authentication) {
        @Override public String toString() { return "Connection[" + id + ", " + protocol + "]"; }
    }
    record Plan(String id, int priority, String permission, ConfigurationSection values) {}
    final long version;
    ConversationTitleService.Settings titles;
    LanguageManager languages;
    SoundManager sounds;
    PublicAiManager.Settings publicSettings;
    java.net.http.HttpClient http;
    GeminiCachedContentManager cache;
    // One publication owner plus one lease per accepted request/title task.
    private int owners = 1;
    private boolean retired;
    private boolean resourcesClosed;
    private Runnable closedCallback = () -> {};
    synchronized void onClose(Runnable callback) { closedCallback = callback; if (resourcesClosed) callback.run(); }
    synchronized Lease retain() {
        if (resourcesClosed) throw new IllegalStateException("Configuration resources already closed");
        owners++;
        return new Lease(this);
    }
    synchronized void retire() {
        if (retired) return;
        retired = true;
        javaMenus.retire();bedrockMenus.retire();
        release();
    }
    private synchronized void release() {
        if (--owners == 0) closeResources();
    }
    synchronized void shutdown() {
        retired = true;
        javaMenus.retire();bedrockMenus.retire();
        closeResources();
    }
    private void closeResources() {
        if (resourcesClosed) return;
        resourcesClosed = true;
        if (cache != null) cache.close();
        // shutdownNow does not wait for network threads on a server/entity thread.
        if (http != null) http.shutdownNow();
        closedCallback.run();
    }
    synchronized boolean resourcesClosed() { return resourcesClosed; }
    synchronized int owners() { return owners; }
    static final class Lease implements AutoCloseable {
        private RuntimeConfiguration generation;
        private Lease(RuntimeConfiguration generation) { this.generation = generation; }
        RuntimeConfiguration configuration() { return generation; }
        @Override public synchronized void close() {
            if (generation == null) return;
            var owned = generation;
            generation = null;
            owned.release();
        }
    }
    void requireComplete() {
        Objects.requireNonNull(configuration, "configuration");
        Objects.requireNonNull(languages, "languages");
        Objects.requireNonNull(sounds, "sounds");
        Objects.requireNonNull(publicSettings, "publicSettings");
        Objects.requireNonNull(titles, "titles");
        Objects.requireNonNull(http, "http");
        Objects.requireNonNull(cache, "cache");
    }
    String redact(String text) {
        String safe = Objects.toString(text, "");
        for (var connection : connections.values()) {
            if (!connection.key().isBlank()) safe = safe.replace(connection.key(), "[REDACTED]");
            for (String value : connection.headers().values())
                if (!value.isBlank()) safe = safe.replace(value, "[REDACTED]");
        }
        return ChatManager.redactCredentials(safe);
    }
    private org.bukkit.configuration.file.FileConfiguration configuration;
    private Map<String,McAI.PersonalMode> requests=Map.of();
    void prepare(org.bukkit.configuration.file.FileConfiguration config,Map<String,McAI.PersonalMode> requests){
        if(configuration!=null)throw new IllegalStateException("Configuration already prepared");
        this.configuration=config;this.requests=ordered(requests);
    }
    org.bukkit.configuration.file.FileConfiguration configuration(){return configuration;}
    Map<String,McAI.PersonalMode> requests(){return requests;}
    final Map<String, Connection> connections;
    final Map<String, Group> groups;
    final Map<String, Option> options;
    final List<Plan> plans;
    final String defaultPlan;
    final YamlConfiguration javaGui, bedrockGui;
    final GuiSelection guiSelection;
    private final Map<String,ChestLayout> layouts;
    ChestLayout layout(String menu) {
        return layouts.getOrDefault(menu,layouts.get(menu.startsWith("options-")?"options":""));
    }
    final MenuPresentationCache javaMenus, bedrockMenus;

    private RuntimeConfiguration(long version, Map<String,Connection> connections, Map<String,Group> groups,
            Map<String,Option> options, List<Plan> plans, String defaultPlan, YamlConfiguration javaGui, YamlConfiguration bedrockGui, ConfigurationSection groupDefinitions) {
        this.version=version; this.connections=ordered(connections); this.groups=ordered(groups); this.options=ordered(options);
        this.plans=List.copyOf(plans); this.defaultPlan=defaultPlan; this.javaGui=javaGui; this.bedrockGui=bedrockGui;
        this.layouts=ChestConfig.load(javaGui,groupDefinitions,this.plans);
        this.guiSelection=GuiSelection.parse(bedrockGui);
        this.javaMenus=new MenuPresentationCache(javaGui); this.bedrockMenus=new MenuPresentationCache(bedrockGui);
        javaMenus.registerGroups(this.groups);bedrockMenus.registerGroups(this.groups);
    }
    static <K,V> Map<K,V> ordered(Map<K,V> map) { return Collections.unmodifiableMap(new LinkedHashMap<>(map)); }
    static String id(String id, String path) {
        if (!id.matches("[a-z0-9][a-z0-9_-]*")) throw error(path, "ID must use lowercase ASCII letters, digits, _ or -");
        return id;
    }
    static IllegalArgumentException error(String path, String message) { return new IllegalArgumentException(path + ": " + message); }
    static ConfigurationSection section(ConfigurationSection root,String path) {
        var result=root.getConfigurationSection(path);
        if(result==null) throw error(path,"required section missing"); return result;
    }
    static String text(ConfigurationSection root,String path) {
        String value=root.getString(path,""); if(value.isBlank()) throw error(path,"required value missing"); return value;
    }
    static YamlConfiguration load(File folder,String file) throws Exception {
        var result=new YamlConfiguration();
        var source=new File(folder,file);
        var options=new org.yaml.snakeyaml.LoaderOptions();options.setAllowDuplicateKeys(false);
        try(var reader=java.nio.file.Files.newBufferedReader(source.toPath())) {
            new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(options)).load(reader);
        } catch(Exception failure) {throw error(file,"invalid YAML (including duplicate mapping keys)");}
        result.load(source);
        return result;
    }
    static String provider(String connection, String explicit) {
        if(explicit!=null && !explicit.isBlank()) return explicit.toLowerCase(Locale.ROOT);
        return List.of("anthropic","deepseek","openai","gemini","ollama").stream()
            .filter(p->connection.equals(p)||connection.startsWith(p+"-"))
            .max(Comparator.comparingInt(String::length)).orElse("generic");
    }
    static RuntimeConfiguration read(File folder, ConfigurationSection config, long generation) throws Exception {
        requireFiles(folder);
        validateRuntimeScalars(config);
        var connections=new LinkedHashMap<String,Connection>();
        var adapters=section(config,"ai.adapters");
        for(String key:adapters.getKeys(false)) {
            connections.put(key, readConnection(key, section(adapters, key)));
        }
        var groupFile=load(folder,"groups.yml"); var groupRoot=section(groupFile,"groups");
        var groups=new LinkedHashMap<String,Group>(); var options=new LinkedHashMap<String,Option>();
        for(String key:groupRoot.getKeys(false)) {
            id(key,"groups.yml:groups."+key); var g=section(groupRoot,key); if(!g.getBoolean("enabled",true)) continue;
            var entries=new LinkedHashMap<String,Option>(); var opts=section(g,"options");
            for(String option:opts.getKeys(false)) {
                id(option,opts.getCurrentPath()+"."+option); var s=section(opts,option); if(!s.getBoolean("enabled",true)) continue;
                String path="groups.yml:"+s.getCurrentPath(); String adapter=text(s,"adapter");
                if(!connections.containsKey(adapter)) throw error(path+".adapter","unknown connection "+adapter);
                Object cost=s.get("cost-points"); if(!(cost instanceof Integer n)||n<0) throw error(path+".cost-points","required nonnegative integer");
                String state=s.getString("thinking-state","provider-default"), display=s.getString("thinking-display","none");
                if(!Set.of("enabled","disabled","provider-default").contains(state)) throw error(path+".thinking-state","invalid state");
                if(!Set.of("none","summary","reasoning").contains(display)) throw error(path+".thinking-display","invalid display");
                if (s.contains("parameters") && !s.isConfigurationSection("parameters")) throw error(path+".parameters", "expected YAML mapping");
                String model = text(s,"model");
                if (model.contains("REPLACE_WITH_ACTUAL_MODEL_ID")) throw error(path+".model", "enabled option requires an actual model ID");
                var parameters=s.getConfigurationSection("parameters"); JsonObject json=parameters==null?new JsonObject():json(parameters).getAsJsonObject();
                if(s.contains("thinking-control")&&!s.isConfigurationSection("thinking-control"))throw error(path+".thinking-control","expected mapping");
                NativeParameters.validate(connections.get(adapter).protocol(),connections.get(adapter).provider(),json,state,path+".parameters",s.isConfigurationSection("thinking-control")?json(s.getConfigurationSection("thinking-control")).getAsJsonObject():null);
                var value=new Option(key,option,s.getString("name",option),List.copyOf(s.getStringList("description")),adapter,text(s,"model"),(Integer)cost,state,display,json.toString());
                entries.put(option,value); options.put(value.key(),value);
            }
            groups.put(key,new Group(key,g.getString("name",key),List.copyOf(g.getStringList("description")),ordered(entries)));
        }
        var permissions=load(folder,"permissions.yml"); var planRoot=section(permissions,"plans");
        String fallback=text(permissions,"default-plan"); var resolved=new LinkedHashMap<String,ConfigurationSection>();
        for(String key:planRoot.getKeys(false)) resolvePlan(key,planRoot,resolved,new LinkedHashSet<>());
        if(!resolved.containsKey(fallback)) throw error("permissions.yml:default-plan","unknown plan");
        var plans=new ArrayList<Plan>(); var priorities=new HashSet<Integer>();
        for(var e:resolved.entrySet()) {
            var s=e.getValue();
            for(String number:List.of("priority","daily-free-points","purchase.min","purchase.max","purchase.daily-limit","request.max-question-length","request.per-minute","sessions.max-count","sessions.context-rounds"))
                if(s.contains(number)&&!(s.get(number) instanceof Integer))throw error("permissions.yml:plans."+e.getKey()+"."+number,"expected integer");
            if(!Set.of("sliding","accumulate").contains(s.getString("sessions.mode","sliding")))throw error("permissions.yml:plans."+e.getKey()+".sessions.mode","expected sliding or accumulate");
            int priority=s.getInt("priority",0);
            if(!priorities.add(priority)) throw error("permissions.yml:plans."+e.getKey()+".priority","duplicate priority");
            if(s.contains("purchase.price-per-point")&&!(s.get("purchase.price-per-point") instanceof Number))throw error("permissions.yml:plans."+e.getKey()+".purchase.price-per-point","expected number");
            for(String key:List.of("purchase.enabled","access.public","sessions.operations.new","sessions.operations.open","sessions.operations.view","sessions.operations.rename","sessions.operations.delete","sessions.operations.clear"))if(s.contains(key)&&!(s.get(key) instanceof Boolean))throw error("permissions.yml:plans."+e.getKey()+"."+key,"expected boolean");
            if(!(s.get("access.groups") instanceof List<?> rules)||rules.stream().anyMatch(item->!(item instanceof String)))throw error("permissions.yml:plans."+e.getKey()+".access.groups","expected string list");
            int points=s.getInt("daily-free-points",10);
            double price=s.getDouble("purchase.price-per-point",100);
            if(points < -1 || s.getInt("sessions.max-count",10)<1 || s.getInt("sessions.context-rounds",5)<0 || s.getInt("request.per-minute",3)<0 || s.getInt("purchase.daily-limit",20)<-1 || !Double.isFinite(price)||price<=0 || s.getInt("purchase.min",1)<1 || s.getInt("purchase.max",100)<s.getInt("purchase.min",1)) throw error("permissions.yml:plans."+e.getKey(),"invalid allowance or purchase range/price");
            for(String group:s.getStringList("access.groups")) if(!group.equals("*")&&!groupRoot.contains(group.startsWith("!")?group.substring(1):group)) throw error("permissions.yml:plans."+e.getKey()+".access.groups","unknown group "+group);
            var optionRules=s.getConfigurationSection("access.options");
            if(optionRules!=null)for(String group:optionRules.getKeys(false)) {
                if(!groupRoot.isConfigurationSection(group))throw error("permissions.yml:plans."+e.getKey()+".access.options."+group,"unknown group");
                Object list=optionRules.get(group);
                if(!(list instanceof List<?>))throw error("permissions.yml:plans."+e.getKey()+".access.options."+group,"expected list");
                for(String option:optionRules.getStringList(group))if(!option.equals("*")&&!groupRoot.contains(group+".options."+(option.startsWith("!")?option.substring(1):option)))throw error("permissions.yml:plans."+e.getKey()+".access.options."+group,"unknown option "+option);
            }
            plans.add(new Plan(e.getKey(),priority,s.getString("permission",""),s));
        }
        plans.sort(Comparator.comparingInt(Plan::priority).reversed());
        var javaGui=load(folder,"gui/java.yml"); var bedrockGui=load(folder,"gui/bedrock.yml");
        validateGui(javaGui,false);validateGui(bedrockGui,true);
        return new RuntimeConfiguration(generation,connections,groups,options,plans,fallback,javaGui,bedrockGui,groupRoot);
    }
    static Connection readConnection(String key, ConfigurationSection s) {
        id(key,"config.yml:ai.adapters."+key);
            String type=text(s,"api-type");
            if(!Set.of("chat","responses","messages","generate-content").contains(type)) throw error("config.yml:"+s.getCurrentPath()+".api-type","unsupported protocol");
            String base=text(s,"base-url");try {McAI.validateBaseUrl(base);}catch(IllegalArgumentException invalid){throw error("config.yml:"+s.getCurrentPath()+".base-url","expected HTTPS URL or loopback HTTP URL");}
            if(s.contains("headers")&&!s.isConfigurationSection("headers"))throw error("config.yml:"+s.getCurrentPath()+".headers","expected mapping");
            var headers=new LinkedHashMap<String,String>(); var h=s.getConfigurationSection("headers");
            if(h!=null) for(String name:h.getKeys(false)) {
                if(!(h.get(name) instanceof String))throw error("config.yml:"+s.getCurrentPath()+".headers."+name,"expected string");
                String value=h.getString(name,"");
                if(!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")||value.contains("\r")||value.contains("\n")) throw error(s.getCurrentPath()+".headers","invalid HTTP header");
                headers.put(name,value);
            }
            String auth=s.getString("authentication","default");
            if(!Set.of("default","none","bearer","x-api-key","x-goog-api-key").contains(auth)) throw error(s.getCurrentPath()+".authentication","unsupported authentication");
        return new Connection(key,provider(key,s.getString("provider")),type,s.getString("api-key",""),base,s.getString("api-version","2023-06-01"),ordered(headers),auth);
    }
    private static void validateRuntimeScalars(ConfigurationSection config) {
        for(String key:List.of("ai.request.timeout-seconds","ai.request.max-retries","ai.personal.console.max-context-rounds","ai.personal.streaming.answer-delay-ticks","ai.personal.streaming.update-ticks","ai.personal.streaming.preview-code-points","ai.personal.streaming.bossbar-hold-ticks","ai.public.cost-points","ai.public.context.max-rounds","ai.sessions.database.busy-timeout-ms","ai.sessions.context.max-sessions-per-owner")) {
            if(!config.contains(key))continue;
            Object value=config.get(key);
            if(!(value instanceof Integer n)||n<0||Set.of("ai.request.timeout-seconds","ai.sessions.context.max-sessions-per-owner").contains(key)&&n==0)throw error("config.yml:"+key,"expected integer in supported nonnegative range");
        }
        for(String key:List.of("ai.request.streaming","ai.personal.enabled","ai.public.enabled","ai.personal.streaming.enabled","ai.public.streaming.enabled","daily-limit.enabled","rate-limit.enabled","sounds.enabled"))if(config.contains(key)&&!(config.get(key) instanceof Boolean))throw error("config.yml:"+key,"expected boolean");
        if(!Set.of("sliding","accumulate").contains(config.getString("ai.sessions.context.mode","sliding")))throw error("config.yml:ai.sessions.context.mode","expected sliding or accumulate");
        if(!Set.of("all","asker").contains(config.getString("ai.public.streaming.audience","all")))throw error("config.yml:ai.public.streaming.audience","expected all or asker");
        var sounds=config.getConfigurationSection("sounds");if(sounds!=null)validateAppearance(sounds,true,"config.yml");
    }
    private static void validateGui(ConfigurationSection gui,boolean bedrock) {
        String file=bedrock?"gui/bedrock.yml":"gui/java.yml";
        var menus=gui.getConfigurationSection("menus");
        if(menus==null)throw error(file+":menus","expected mapping");
        if(gui.contains("defaults")&&!gui.isConfigurationSection("defaults"))throw error(file+":defaults","expected mapping");
        for(String key:menus.getKeys(false))if(!menus.isConfigurationSection(key))throw error(file+":menus."+key,"expected mapping");
        validateAppearance(gui,bedrock,file);
    }
    private static void validateAppearance(ConfigurationSection section,boolean bedrock,String file) {
        for(String key:section.getKeys(false)) {
            Object value=section.get(key);String path=file+":"+section.getCurrentPath()+(section.getCurrentPath().isEmpty()?"":".")+key;
            if(key.equals("page-size")&&file.startsWith("gui/")&&(!(value instanceof Integer n)||n<(bedrock?0:1)))
                throw error(path,bedrock?"expected nonnegative integer (0 disables pagination)":"expected positive integer");
            if(Set.of("glow","show-close","direct-groups","enabled").contains(key)&&!(value instanceof Boolean))throw error(path,"expected boolean");
            if(value instanceof ConfigurationSection child){if(!key.equals("layout"))validateAppearance(child,bedrock,file);continue;}
            if(key.equals("material")&&!bedrock) {
                if(!(value instanceof String))throw error(path,"expected material name");
                var material=org.bukkit.Material.matchMaterial((String)value);
                if(material==null||Set.of("AIR","CAVE_AIR","VOID_AIR").contains(material.name()))throw error(path,"expected non-air item material");
                if(org.bukkit.Bukkit.getServer()!=null && org.bukkit.Bukkit.getServer().getItemFactory()!=null) {
                    if(!material.isItem()||new org.bukkit.inventory.ItemStack(material).getItemMeta()==null)throw error(path,"material cannot create item metadata");
                }
            }
            if(key.equals("type")&&section.getName().equals("image")&&(!Set.of("none","path","url").contains(value)))throw error(path,"expected none, path or url");
            if(key.equals("button-order")&&(!(value instanceof List<?> list)||list.stream().anyMatch(item->!(item instanceof String))||new HashSet<>((List<?>)value).size()!=((List<?>)value).size()))throw error(path,"expected unique string list");
            if(key.equals("value")&&section.getName().equals("image")) {
                if(!(value instanceof String))throw error(path,"expected string");
                String type=section.getString("type","none");
                if(!type.equals("none")&&((String)value).isBlank())throw error(path,"image requires nonempty value");
                if(type.equals("url"))try {var uri=java.net.URI.create((String)value);if(!Set.of("https","http").contains(uri.getScheme())||uri.getHost()==null)throw new IllegalArgumentException();}catch(IllegalArgumentException invalid){throw error(path,"expected HTTP image URL");}
            }
            if(key.equals("lore")&&(!(value instanceof List<?> list)||list.stream().anyMatch(item->!(item instanceof String))))throw error(path,"expected string list");
            if(Set.of("page-size","min-rows","max-rows","amount","custom-model-data").contains(key)&&!(value instanceof Integer))throw error(path,"expected integer");
            if(key.equals("amount")&&value instanceof Integer n&&(n<1||n>64))throw error(path,"expected 1..64");
            if(key.equals("sound")) {
                try{org.bukkit.Sound.valueOf(String.valueOf(value));}catch(IllegalArgumentException invalid){throw error(path,"unknown sound");}
            }
            if(Set.of("volume","pitch","global-volume","global-pitch").contains(key)&&(!(value instanceof Number n)||!Double.isFinite(n.doubleValue())||n.doubleValue()<0))throw error(path,"expected finite nonnegative number");
        }
    }
    static ConfigurationSection resolvePlan(String key,ConfigurationSection root,Map<String,ConfigurationSection> resolved,Set<String> stack) {
        id(key,"permissions.yml:plans."+key);
        if(resolved.containsKey(key)) return resolved.get(key);
        if(!stack.add(key)) throw error("permissions.yml:plans."+key+".extends","inheritance cycle");
        var own=section(root,key); var merged=new YamlConfiguration(); String parent=own.getString("extends","");
        if(!parent.isBlank()) copy(resolvePlan(parent,root,resolved,stack),merged);
        copy(own,merged); stack.remove(key); resolved.put(key,merged); return merged;
    }
    static void copy(ConfigurationSection from,ConfigurationSection to) {
        for(String key:from.getKeys(false)) { Object value=from.get(key); if(value instanceof ConfigurationSection child) { var dest=to.getConfigurationSection(key); if(dest==null) dest=to.createSection(key); copy(child,dest); } else to.set(key,value); }
    }
    Plan plan(Predicate<String> permission) { return plans.stream().filter(p->!p.permission().isBlank()&&permission.test(p.permission())).findFirst().orElseGet(()->plans.stream().filter(p->p.id().equals(defaultPlan)).findFirst().orElseThrow()); }
    boolean accessible(Plan plan,Option option) {
        if(option==null) return false;
        var allowed=plan.values().getStringList("access.groups");
        if(!(allowed.contains("*")||allowed.contains(option.group()))||allowed.contains("!"+option.group())) return false;
        String path="access.options."+option.group();
        if(!plan.values().contains(path)) return true;
        var opts=plan.values().getStringList(path);
        return (opts.contains("*")||opts.contains(option.id()))&&!opts.contains("!"+option.id());
    }
    static JsonElement json(Object value) {
        if(value instanceof ConfigurationSection section) { var object=new JsonObject(); for(String key:section.getKeys(false)) object.add(key,json(section.get(key))); return object; }
        if(value instanceof Map<?,?> map) {var object=new JsonObject();map.forEach((k,v)->object.add(k.toString(),json(v)));return object;}
        if(value instanceof List<?> list) {var array=new JsonArray();list.forEach(v->array.add(json(v)));return array;}
        if(value==null)return JsonNull.INSTANCE; if(value instanceof Number n)return new JsonPrimitive(n); if(value instanceof Boolean b)return new JsonPrimitive(b);return new JsonPrimitive(value.toString());
    }
}
