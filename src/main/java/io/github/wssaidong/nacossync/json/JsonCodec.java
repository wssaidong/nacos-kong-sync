package io.github.wssaidong.nacossync.json;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * SQLite JSON 列与 API 请求里的结构化字段共用的小工具。
 */
public final class JsonCodec {

    public static final JsonMapper MAPPER = JsonMapper.builder().build();

    private JsonCodec() {}

    public static String write(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    public static <T> T read(String json, Class<T> type) {
        return MAPPER.readValue(json, type);
    }

    public static <T> T read(String json, TypeReference<T> type) {
        return MAPPER.readValue(json, type);
    }
}
