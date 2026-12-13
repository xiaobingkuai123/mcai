package cn.xiaobingkuai123.mcai;

import java.net.http.HttpRequest;
import java.util.Set;

final class RequestAuthentication {
    static HttpRequest apply(HttpRequest original,RuntimeConfiguration.Connection connection) {
        if(connection==null)return original;
        var builder=HttpRequest.newBuilder(original.uri()).method(original.method(),original.bodyPublisher().orElse(HttpRequest.BodyPublishers.noBody()));
        original.timeout().ifPresent(builder::timeout);
        original.headers().map().forEach((key,values)->{if(!Set.of("authorization","x-api-key","x-goog-api-key").contains(key.toLowerCase(java.util.Locale.ROOT)))values.forEach(value->builder.header(key,value));});
        String auth=connection.authentication();
        if("default".equals(auth)) auth=switch(connection.protocol()) {case "messages"->"x-api-key";case "generate-content"->"x-goog-api-key";default->"bearer";};
        if(!connection.key().isBlank()&&!"none".equals(auth))builder.setHeader("bearer".equals(auth)?"Authorization":auth,"bearer".equals(auth)?"Bearer "+connection.key():connection.key());
        connection.headers().forEach(builder::setHeader);
        return builder.build();
    }
}
