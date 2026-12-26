package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import cn.xiaobingkuai123.mcai.adapter.*;
import com.google.gson.*;
import java.nio.file.*;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;
import java.io.ByteArrayOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class NativeConfigurationTest {
    @TempDir Path directory;
    RuntimeConfiguration config(String language) throws Exception {
        Files.createDirectories(directory.resolve("gui"));
        Path source=Path.of(language.equals("en_US")?"src/main/config/en_US":"src/main/resources");
        for(String file:List.of("config.yml","groups.yml","permissions.yml","gui/java.yml","gui/bedrock.yml")) Files.copy(source.resolve(file),directory.resolve(file),StandardCopyOption.REPLACE_EXISTING);
        return RuntimeConfiguration.read(directory.toFile(),RuntimeConfiguration.load(directory.toFile(),"config.yml"),1);
    }
    @Test void bothDefaultVariantsResolveAllReferencesAndDenyNewExpensiveGroups() throws Exception {
        for(String language:List.of("zh_CN","en_US")) {
            var config=config(language);var plan=config.plan(p->false);
            assertTrue(config.accessible(plan,config.options.get("deepseek/low")));
            assertFalse(config.accessible(plan,config.options.get("high/chatgpt")));
            assertTrue(config.accessible(plan,config.options.get("openai/fast")));
            assertFalse(config.accessible(plan,config.options.get("deepseek/high")));
            assertTrue(config.options.values().stream().noneMatch(o->o.model().contains("REPLACE_")));
            assertEquals("openai",config.connections.get("openai-old-model").provider());
            assertEquals("",config.connections.get("ollama").key());
        }
    }
    @Test void providerInferenceUsesExactPrefixAndAllowsExplicitCustomNames() {
        assertEquals("generic",RuntimeConfiguration.provider("not-openai-gateway",null));
        assertEquals("openai",RuntimeConfiguration.provider("openai-backup",null));
        assertEquals("deepseek",RuntimeConfiguration.provider("custom","deepseek"));
        assertThrows(IllegalArgumentException.class,()->RuntimeConfiguration.id("High.Model","groups"));
    }
    @Test void inheritanceCycleAndMissingConnectionAreRejectedWithPaths() throws Exception {
        config("en_US");var groups=RuntimeConfiguration.load(directory.toFile(),"groups.yml");
        groups.set("groups.high.options.chatgpt.adapter","missing");groups.save(directory.resolve("groups.yml").toFile());
        var error=assertThrows(IllegalArgumentException.class,()->RuntimeConfiguration.read(directory.toFile(),RuntimeConfiguration.load(directory.toFile(),"config.yml"),2));
        assertTrue(error.getMessage().contains("groups.high.options.chatgpt.adapter"));
        var root=new YamlConfiguration();root.set("a.extends","b");root.set("b.extends","a");
        assertThrows(IllegalArgumentException.class,()->RuntimeConfiguration.resolvePlan("a",root,new LinkedHashMap<>(),new LinkedHashSet<>()));
    }
    @Test void nativeStatesNeverTurnLowIntoDisabledAndManagedFieldsFail() {
        for(String json:List.of("{}","{\"reasoning\":{\"effort\":\"low\"}}")) assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("responses","openai",JsonParser.parseString(json).getAsJsonObject(),"disabled","groups.x.parameters"));
        NativeParameters.validate("responses","openai",JsonParser.parseString("{\"reasoning\":{\"effort\":\"none\"}}").getAsJsonObject(),"disabled","groups.x.parameters");
        var error=assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("chat","generic",JsonParser.parseString("{\"messages\":[]}").getAsJsonObject(),"provider-default","groups.x.parameters"));
        assertTrue(error.getMessage().contains("groups.x.parameters.messages"));
    }
    @Test void enabledRequiresNativeControlAndMalformedObjectsFailWithPath() {
        assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("responses","openai",new JsonObject(),"enabled","groups.test.parameters"));
        var error=assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("responses","openai",JsonParser.parseString("{\"reasoning\":[]} ").getAsJsonObject(),"provider-default","groups.test.parameters"));
        assertTrue(error.getMessage().contains("groups.test.parameters.reasoning"));
    }

    @Test void arbitraryModelsAndNativeParametersArePreservedAcrossAllProtocols() throws Exception {
        for(ApiAdapter adapter:List.of(new OpenAIAdapter(10),new DeepSeekAdapter(10),new OpenAIResponsesAdapter(10),new AnthropicAdapter(10, "2023-06-01"),new GeminiAdapter(10))) {
            String json=adapter instanceof GeminiAdapter?"{\"generationConfig\":{\"thinkingConfig\":{\"thinkingBudget\":99999,\"includeThoughts\":false},\"maxOutputTokens\":100}}":"{\"max_tokens\":100,\"thinking\":{\"type\":\"disabled\"},\"reasoning_effort\":\"medium\"}";
            var options=cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("gemini", 100, 10, 0, false, false, 0, null, null, false, "none", false, json);
            var request=adapter.buildRequest("https://example.test/proxy", "", "unknown-admin-model", List.of(new ApiAdapter.Message("user","hello")), options);
            assertTrue(request.headers().firstValue("Authorization").isEmpty());
            assertTrue(request.headers().firstValue("x-api-key").isEmpty());
            assertTrue(request.headers().firstValue("x-goog-api-key").isEmpty());
            var body=body(request);
            if(!(adapter instanceof GeminiAdapter))assertEquals("unknown-admin-model",body.get("model").getAsString());
            for(var entry:JsonParser.parseString(json).getAsJsonObject().entrySet())assertEquals(entry.getValue(),body.get(entry.getKey()));
        }
    }
    @Test void controlsAreTypedAndCombinationsAreProtocolSpecific() {
        for(String json:List.of("{\"thinking\":{\"type\":\"none\"}}", "{\"thinking\":{\"type\":false}}", "{\"thinking\":{\"type\":\"disabled\"},\"reasoning_effort\":\"high\"}"))
            assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("chat","generic",JsonParser.parseString(json).getAsJsonObject(),"disabled","groups.test.parameters"));
        NativeParameters.validate("chat","deepseek",JsonParser.parseString("{\"thinking\":{\"type\":\"disabled\"},\"reasoning_effort\":\"high\"}").getAsJsonObject(),"disabled","test");
        for(String value:List.of("\"0\"","false","0.5","null"))
            assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("generate-content","gemini",JsonParser.parseString("{\"generationConfig\":{\"thinkingConfig\":{\"thinkingBudget\":"+value+"}}}").getAsJsonObject(),"disabled","test"));
        NativeParameters.validate("generate-content","gemini",JsonParser.parseString("{\"generationConfig\":{\"thinkingConfig\":{\"thinkingBudget\":0}}}").getAsJsonObject(),"disabled","test");
        assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("chat","deepseek",JsonParser.parseString("{\"reasoning_effort\":\"high\"}").getAsJsonObject(),"provider-default","test"));
        assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("generate-content","gemini",JsonParser.parseString("{\"generationConfig\":{\"thinkingConfig\":{\"thinkingBudget\":0,\"thinkingLevel\":\"low\"}}}").getAsJsonObject(),"disabled","test"));
    }

    @Test void customThinkingDeclarationPreservesTypesAndCannotOverrideKnownControls() {
        var p=JsonParser.parseString("{\"gateway\":{\"reasoning\":false}}").getAsJsonObject();
        var declaration=JsonParser.parseString("{\"parameter\":\"gateway.reasoning\",\"disabled-value\":false,\"enabled-value\":true}").getAsJsonObject();
        NativeParameters.validate("chat","generic",p,"disabled","test",declaration);
        assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("chat","generic",p,"enabled","test",declaration));
        assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("chat","generic",p,"provider-default","test",declaration));
        declaration.addProperty("disabled-value","false");
        assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("chat","generic",p,"disabled","test",declaration));
        declaration.addProperty("parameter","reasoning_effort");
        assertThrows(IllegalArgumentException.class,()->NativeParameters.validate("chat","generic",p,"disabled","test",declaration));
    }

    static JsonObject body(HttpRequest request) throws Exception {
        var result=new CompletableFuture<byte[]>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            final ByteArrayOutputStream out=new ByteArrayOutputStream();
            public void onSubscribe(Flow.Subscription subscription){subscription.request(Long.MAX_VALUE);}
            public void onNext(ByteBuffer buffer){byte[] bytes=new byte[buffer.remaining()];buffer.get(bytes);out.writeBytes(bytes);}
            public void onError(Throwable error){result.completeExceptionally(error);}
            public void onComplete(){result.complete(out.toByteArray());}
        });return JsonParser.parseString(new String(result.get(),java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
    }
}
