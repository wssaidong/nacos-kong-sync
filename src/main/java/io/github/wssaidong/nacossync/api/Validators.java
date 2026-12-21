package io.github.wssaidong.nacossync.api;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 管理 API 参数校验(设计第 6、11 节)。
 */
final class Validators {

    private static final Pattern RESOURCE_NAME = Pattern.compile("[a-z0-9]([a-z0-9-]*[a-z0-9])?");
    private static final Pattern HOST_PORT = Pattern.compile("[A-Za-z0-9._-]+:\\d{1,5}");

    private Validators() {}

    static String resourceName(String name, String field) {
        if (name == null
                || name.isBlank()
                || name.length() > 100
                || !RESOURCE_NAME.matcher(name).matches()) {
            throw ApiException.badRequest(field + " must contain only lowercase letters, digits and hyphens");
        }
        return name;
    }

    static String adminUrl(String url) {
        if (url == null || url.isBlank()) {
            throw ApiException.badRequest("admin_url is required");
        }
        try {
            URI uri = new URI(url.trim());
            if (uri.getScheme() == null
                    || !(uri.getScheme().equals("http") || uri.getScheme().equals("https"))
                    || uri.getHost() == null) {
                throw ApiException.badRequest("admin_url must be an http(s) URL");
            }
        } catch (URISyntaxException e) {
            throw ApiException.badRequest("admin_url is not a valid URL");
        }
        String value = url.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    static List<String> addresses(List<String> addresses) {
        if (addresses == null || addresses.isEmpty()) {
            throw ApiException.badRequest("addresses must not be empty");
        }
        for (String address : addresses) {
            validateAddress(address);
        }
        return List.copyOf(addresses);
    }

    static void validateAddress(String address) {
        if (address == null || address.isBlank()) {
            throw ApiException.badRequest("registry address must not be blank");
        }
        String value = address.trim();
        if (value.startsWith("http://") || value.startsWith("https://")) {
            try {
                URI uri = new URI(value);
                if (uri.getHost() == null) {
                    throw ApiException.badRequest("registry address [" + address + "] is not valid");
                }
            } catch (URISyntaxException e) {
                throw ApiException.badRequest("registry address [" + address + "] is not valid");
            }
            return;
        }
        if (!HOST_PORT.matcher(value).matches()) {
            throw ApiException.badRequest("registry address [" + address + "] must be host:port");
        }
        int port = Integer.parseInt(value.substring(value.lastIndexOf(':') + 1));
        if (port < 1 || port > 65535) {
            throw ApiException.badRequest("registry address [" + address + "] has invalid port");
        }
    }

    static String contextPath(String path) {
        if (path == null || path.isBlank()) {
            return "/nacos";
        }
        String value = path.trim();
        if (!value.startsWith("/")) {
            value = "/" + value;
        }
        if (value.endsWith("/") && value.length() > 1) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    static String workspace(String workspace) {
        if (workspace == null || workspace.isBlank()) {
            return null;
        }
        String value = workspace.trim();
        if (!value.matches("[A-Za-z0-9._-]+") || value.contains("..")) {
            throw ApiException.badRequest("workspace must contain only letters, digits, dots, underscores and hyphens");
        }
        return value;
    }

    static int timeoutSec(Integer timeoutSec, int defaultValue) {
        int value = timeoutSec == null ? defaultValue : timeoutSec;
        if (value < 1 || value > 300) {
            throw ApiException.badRequest("timeout_sec must be between 1 and 300");
        }
        return value;
    }

    static String version(String version) {
        if (version == null || version.isBlank()) {
            return null;
        }
        String value = version.trim().toLowerCase(Locale.ROOT);
        if (!value.equals("1.x") && !value.equals("2.x") && !value.equals("3.x")) {
            throw ApiException.badRequest("version must be 1.x, 2.x or 3.x");
        }
        return value;
    }

    static String transport(String transport) {
        if (transport == null || transport.isBlank()) {
            return "auto";
        }
        String value = transport.trim().toLowerCase(Locale.ROOT);
        if (!value.equals("auto") && !value.equals("push") && !value.equals("poll")) {
            throw ApiException.badRequest("transport must be auto, push or poll");
        }
        return value;
    }
}
