package cn.xiaobingkuai123.mcai.adapter;

import com.google.gson.*;
import java.math.BigDecimal;
import java.util.*;

/** Field-specific native controls. Never infers capabilities from a model name. */
public final class NativeParameters {
    private NativeParameters() {}
    public static void validate(String protocol,String provider,JsonObject p,String state,String path) {
        if (!Set.of("disabled","enabled","provider-default").contains(state)) fail(path,"invalid thinking-state");
        for(String key:Set.of("model","messages","input","contents","system","systemInstruction","stream","metadata","cachedContent","continuationToken","previous_response_id","instructions","conversation","title"))
            if(p.has(key)) fail(path+"."+key,"field is managed by the plugin");
        for(String key:List.of("thinking","reasoning","output_config","generationConfig","generationConfig.thinkingConfig")) {
            JsonElement node=node(p,key); if(node!=null&&!node.isJsonObject()) fail(path+"."+key,"expected JSON object");
        }
        for(String control:List.of("thinking.type","reasoning_effort","reasoning.effort","thinking.budget_tokens","output_config.effort","generationConfig.thinkingConfig.thinkingBudget","generationConfig.thinkingConfig.thinkingLevel")) {
            if(node(p,control)==null)continue;
            boolean supported=switch(protocol){case "chat"->Set.of("thinking.type","reasoning_effort").contains(control);case "responses"->control.equals("reasoning.effort");case "messages"->Set.of("thinking.type","thinking.budget_tokens","output_config.effort").contains(control);case "generate-content"->control.startsWith("generationConfig.");default->false;};
            if(!supported)fail(path+"."+control,"known thinking control belongs to another protocol; use that protocol's native field");
        }
        boolean off=false,on=false,explicit=false;
        switch(protocol) {
            case "chat" -> {
                String type=string(p,"thinking.type",path);
                String effort=string(p,"reasoning_effort",path);
                if(type!=null) {
                    if(!Set.of("disabled","enabled").contains(type)) fail(path+".thinking.type","expected disabled or enabled");
                    off=type.equals("disabled");on=type.equals("enabled");explicit=true;
                }
                if(effort!=null) {
                    if(effort.isBlank()) fail(path+".reasoning_effort","expected nonempty string");
                    explicit=true;
                    // DeepSeek's switch gates effort; effort may remain configured while disabled.
                    // Other compatible services need an unambiguous single control mechanism.
                    if(type!=null&&!"deepseek".equals(provider)) fail(path,"thinking.type and reasoning_effort require an explicitly supported combination (DeepSeek)");
                    if(type==null) {off=effort.equals("none");on=!off;}
                }
            }
            case "responses" -> {
                String effort=string(p,"reasoning.effort",path);
                string(p,"reasoning.summary",path);
                if(effort!=null) {if(effort.isBlank())fail(path+".reasoning.effort","expected nonempty string");explicit=true;off=effort.equals("none");on=!off;}
            }
            case "messages" -> {
                String type=string(p,"thinking.type",path),effort=string(p,"output_config.effort",path);
                Long budget=integer(p,"thinking.budget_tokens",path),max=integer(p,"max_tokens",path);
                string(p,"thinking.display",path);
                explicit=type!=null||effort!=null||budget!=null;
                if(type!=null&&!Set.of("disabled","enabled","adaptive").contains(type))fail(path+".thinking.type","expected disabled, enabled or adaptive");
                off="disabled".equals(type);on="enabled".equals(type)||"adaptive".equals(type);
                if(budget!=null) {
                    if(!"enabled".equals(type)||budget<1)fail(path+".thinking.budget_tokens","positive budget requires thinking.type enabled");
                    if(max!=null&&budget>=max)fail(path+".thinking.budget_tokens","must be below max_tokens");
                }
                if("enabled".equals(type)&&budget==null)fail(path+".thinking.budget_tokens","required with enabled thinking");
                // output_config.effort controls effort, not the thinking switch.
            }
            case "generate-content" -> {
                String base="generationConfig.thinkingConfig.";
                Long budget=integer(p,base+"thinkingBudget",path);String level=string(p,base+"thinkingLevel",path);
                JsonElement thoughts=node(p,base+"includeThoughts");
                if(thoughts!=null&&(!thoughts.isJsonPrimitive()||!thoughts.getAsJsonPrimitive().isBoolean()))fail(path+"."+base+"includeThoughts","expected boolean");
                if(budget!=null&&level!=null)fail(path+".generationConfig.thinkingConfig","select budget or level");
                if(budget!=null&&budget< -1)fail(path+"."+base+"thinkingBudget","expected -1 or nonnegative integer");
                if(level!=null&&level.isBlank())fail(path+"."+base+"thinkingLevel","expected nonempty string");
                explicit=budget!=null||level!=null;off=budget!=null&&budget==0;on=explicit&&!off;
            }
            default -> fail(path,"unsupported protocol");
        }
        if("disabled".equals(state)&&!off)fail(path,"disabled requires an explicit native disable parameter; omission or low effort is not disabled");
        if("enabled".equals(state)&&(!on||off))fail(path,"enabled requires explicit native thinking control and cannot conflict with disable");
        if("provider-default".equals(state)&&explicit)fail(path,"provider-default conflicts with explicit thinking control");
    }
    /** Explicit semantics for a gateway extension. Values compare with their original JSON types. */
    public static void validate(String protocol,String provider,JsonObject parameters,String state,String path,JsonObject declaration) {
        if(declaration==null||declaration.isEmpty()){validate(protocol,provider,parameters,state,path);return;}
        String parameter=string(declaration,"parameter",path+".thinking-control");
        if(parameter==null||parameter.isBlank())fail(path+".thinking-control.parameter","required JSON parameter path");
        if(Set.of("thinking.type","reasoning_effort","reasoning.effort","thinking.budget_tokens","output_config.effort","generationConfig.thinkingConfig.thinkingBudget","generationConfig.thinkingConfig.thinkingLevel").contains(parameter))fail(path+".thinking-control.parameter","known native fields use their native semantics");
        JsonElement configured=node(parameters,parameter);
        String valueKey=switch(state){case "enabled"->"enabled-value";case "disabled"->"disabled-value";default->null;};
        if(valueKey==null)fail(path+".thinking-control","provider-default cannot declare a thinking override");
        if(configured==null||!declaration.has(valueKey)||!sameTypedValue(configured,declaration.get(valueKey)))fail(path+"."+parameter,"does not match declared "+valueKey+" with its JSON type");
        if(declaration.has("enabled-value")&&declaration.has("disabled-value")&&sameTypedValue(declaration.get("enabled-value"),declaration.get("disabled-value")))fail(path+".thinking-control","enabled and disabled values must differ");
        // Known controls still must agree; custom declarations cannot hide an opposite native switch.
        var nativeOnly=parameters.deepCopy();
        String[] parts=parameter.split("\\.");JsonObject parent=nativeOnly;
        for(int i=0;i<parts.length-1;i++){if(!parent.has(parts[i])||!parent.get(parts[i]).isJsonObject())break;parent=parent.getAsJsonObject(parts[i]);}
        parent.remove(parts[parts.length-1]);
        try {validate(protocol,provider,nativeOnly,"provider-default",path);}
        catch(IllegalArgumentException knownControl){validate(protocol,provider,nativeOnly,state,path);}
    }
    private static boolean sameTypedValue(JsonElement a,JsonElement b) {
        if(a.isJsonPrimitive()&&b.isJsonPrimitive()) {
            var x=a.getAsJsonPrimitive();var y=b.getAsJsonPrimitive();
            if(x.isString()!=y.isString()||x.isBoolean()!=y.isBoolean()||x.isNumber()!=y.isNumber())return false;
        }
        return a.equals(b);
    }
    private static void fail(String path,String message){throw new IllegalArgumentException(path+": "+message);}
    private static JsonElement node(JsonObject root,String path) {
        JsonElement value=root;for(String key:path.split("\\.")){if(!value.isJsonObject())return null;value=value.getAsJsonObject().get(key);if(value==null)return null;}return value;
    }
    private static String string(JsonObject root,String key,String path) {
        JsonElement value=node(root,key);if(value==null)return null;
        if(!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isString())fail(path+"."+key,"expected JSON string");return value.getAsString();
    }
    private static Long integer(JsonObject root,String key,String path) {
        JsonElement value=node(root,key);if(value==null)return null;
        if(!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isNumber())fail(path+"."+key,"expected JSON integer");
        try{return new BigDecimal(value.getAsString()).longValueExact();}catch(ArithmeticException|NumberFormatException e){fail(path+"."+key,"expected JSON integer in range");return null;}
    }
    public static String value(JsonObject root,String path) {JsonElement value=node(root,path);return value!=null&&value.isJsonPrimitive()?value.getAsString():null;}
    /** Objects merge recursively; arrays and scalars replace the complete value. */
    public static void merge(JsonObject target,JsonObject source) {
        source.entrySet().forEach(e->{if(e.getValue().isJsonObject()&&target.has(e.getKey())&&target.get(e.getKey()).isJsonObject())merge(target.getAsJsonObject(e.getKey()),e.getValue().getAsJsonObject());else target.add(e.getKey(),e.getValue().deepCopy());});
    }
}
