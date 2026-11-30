package io.github.wssaidong.nacossync.naming;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/**
 * upstream 命名与校验(设计第 11 节)。
 * 默认名:nacos.<注册中心名>.<namespace>[.<group>].<服务名>,逐段归一化;
 * 显式名按 Kong validate_name 校验:字母、数字、-、.、_(大写、下划线合法),
 * 按点分段,每段不能以 - 开头或结尾,除末段外不能有空段,不能是 IP,不能带端口。
 */
public final class UpstreamNaming {

    private static final int LABEL_MAX = 63;
    private static final int HASH_LENGTH = 6;
    private static final String DEFAULT_GROUP = "DEFAULT_GROUP";
    private static final String PREFIX = "nacos";

    private UpstreamNaming() {}

    public static String derive(String registryName, String namespace, String group, String service) {
        StringBuilder name = new StringBuilder(PREFIX);
        append(name, normalizeSegment(registryName));
        append(name, normalizeSegment(namespace));
        if (group != null && !DEFAULT_GROUP.equals(group)) {
            append(name, normalizeSegment(group));
        }
        append(name, normalizeSegment(service));
        return name.toString();
    }

    static String normalizeSegment(String raw) {
        String cleaned = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]", "-");
        cleaned = trimHyphens(cleaned);
        if (cleaned.isEmpty()) {
            throw new NameValidationException("segment [" + raw + "] normalizes to an empty label");
        }
        if (cleaned.length() > LABEL_MAX) {
            cleaned = cleaned.substring(0, LABEL_MAX - HASH_LENGTH) + shortHash(raw);
        }
        return cleaned;
    }

    public static void validateExplicit(String name) {
        if (name == null || name.isEmpty()) {
            throw new NameValidationException("upstream name must not be empty");
        }
        if (!name.matches("[A-Za-z0-9._-]+")) {
            throw new NameValidationException("upstream name [" + name + "] has illegal characters");
        }
        checkLabels(name);
        if (looksLikeIpv4(name)) {
            throw new NameValidationException("upstream name [" + name + "] must not be an IP address");
        }
    }

    private static void checkLabels(String name) {
        String[] labels = name.split("\\.", -1);
        for (int i = 0; i < labels.length; i++) {
            String label = labels[i];
            if (label.isEmpty()) {
                if (i < labels.length - 1) {
                    throw new NameValidationException("upstream name [" + name + "] has an empty label");
                }
                continue;
            }
            if (label.startsWith("-") || label.endsWith("-")) {
                throw new NameValidationException(
                        "upstream name [" + name + "] has a label starting or ending with '-'");
            }
        }
    }

    private static boolean looksLikeIpv4(String name) {
        String[] parts = name.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String part : parts) {
            if (!isValidIpv4Part(part)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidIpv4Part(String part) {
        if (part.isEmpty() || part.length() > 3) {
            return false;
        }
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return Integer.parseInt(part) <= 255;
    }

    private static String trimHyphens(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && value.charAt(start) == '-') {
            start++;
        }
        while (end > start && value.charAt(end - 1) == '-') {
            end--;
        }
        return value.substring(start, end);
    }

    private static String shortHash(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes).substring(0, HASH_LENGTH);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static void append(StringBuilder name, String segment) {
        name.append('.').append(segment);
    }
}
