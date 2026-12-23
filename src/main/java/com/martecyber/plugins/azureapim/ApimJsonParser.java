package com.martecyber.plugins.azureapim;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.martecyber.ares.assets.AssetLinkType;
import com.martecyber.ares.assets.AssetType;
import com.martecyber.ares.imports.ImportParser;
import com.martecyber.ares.imports.ParseResult;
import com.martecyber.plugins.azure.ArmId;
import com.martecyber.plugins.azure.AzureAssetCollector;
import com.martecyber.plugins.azure.AzureAssets;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.martecyber.plugins.azureapim.ApimAssetTypes.*;

/**
 * Reads API Management entities, each identified by its ARM id: the single file written by
 * {@code scripts/apim_export.py}, or the output of {@code az apim show/list},
 * {@code az apim api|product|backend|nv list}. Fields are read both flattened (az) and under
 * {@code properties} (management API).
 */
public class ApimJsonParser implements ImportParser {

    private static final ObjectMapper JSON = new ObjectMapper();

    /** service id, then what hangs from it. */
    private static final Pattern ENTITY = Pattern.compile(
        "(?i)^(/subscriptions/[^/]+/resourceGroups/[^/]+/providers/Microsoft\\.ApiManagement/service/[^/]+)(/.*)?$");
    private static final Pattern BACKEND_ID = Pattern.compile("set-backend-service[^>]*?\\bbackend-id=\"([^\"@{]+)\"");
    private static final Pattern NAMED_VALUE_REF = Pattern.compile("\\{\\{\\s*([A-Za-z0-9 ._-]+?)\\s*}}");

    @Override public String getToolId() { return "azure-apim"; }

    @Override public String getFormatId() { return "json"; }

    @Override public String getDisplayName() { return "Azure API Management JSON"; }

    @Override public String[] getSupportedExtensions() { return new String[]{".json"}; }

    @Override
    public boolean validate(byte[] content) {
        try {
            return entries(JSON.readTree(content)).stream()
                .anyMatch(e -> ENTITY.matcher(text(e, "id") == null ? "" : text(e, "id")).matches());
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public ParseResult parse(byte[] content) throws Exception {
        Run run = new Run();
        for (JsonNode e : entries(JSON.readTree(content))) run.read(e);
        return run.finish();
    }

    private static List<JsonNode> entries(JsonNode root) {
        JsonNode list = root.has("value") && root.get("value").isArray() ? root.get("value") : root;
        List<JsonNode> out = new ArrayList<>();
        if (list.isArray()) list.forEach(out::add);
        else out.add(list);
        return out;
    }

    /** One file's worth of state: policies and operations arrive as separate entries and are
     *  attached to their owners at the end. */
    private static final class Run {
        private final AzureAssetCollector out = new AzureAssetCollector();
        private final Map<String, String> gatewayUrls = new LinkedHashMap<>();
        /** api identifier → {service identifier, path} */
        private final Map<String, String[]> apiPaths = new LinkedHashMap<>();
        private final Map<String, Set<String>> operations = new LinkedHashMap<>();
        private final Map<String, Set<String>> operationPolicies = new LinkedHashMap<>();
        /** named value displayName or id (lowercase) → identifier, per service */
        private final Map<String, String> namedValues = new LinkedHashMap<>();
        /** {owner identifier, owner type, service identifier, policy xml} */
        private final List<String[]> policies = new ArrayList<>();
        private int ignored;

        void read(JsonNode e) {
            Matcher m = ENTITY.matcher(text(e, "id") == null ? "" : text(e, "id"));
            if (!m.matches()) {
                ignored++;
                return;
            }
            ArmId service = ArmId.parse(m.group(1));
            Map<String, Object> serviceMeta = out.container(service);
            String[] path = m.group(2) == null ? new String[0] : m.group(2).substring(1).split("/");

            if (path.length == 0) {
                service(e, service, serviceMeta);
            } else if (path.length == 2 && path[0].equalsIgnoreCase("apis")) {
                api(e, service, child(service, "apis", path[1]));
            } else if (path.length == 2 && path[0].equalsIgnoreCase("products")) {
                product(e, service, child(service, "products", path[1]));
            } else if (path.length == 2 && path[0].equalsIgnoreCase("backends")) {
                backend(e, service, child(service, "backends", path[1]));
            } else if (path.length == 2 && path[0].equalsIgnoreCase("namedValues")) {
                namedValue(e, service, child(service, "namedValues", path[1]), path[1]);
            } else if (path.length == 4 && path[0].equalsIgnoreCase("products") && path[2].equalsIgnoreCase("apis")) {
                productApi(service, path[1], path[3]);
            } else if (path.length == 4 && path[0].equalsIgnoreCase("products") && path[2].equalsIgnoreCase("apiLinks")) {
                String apiId = prop(e, "apiId");
                if (apiId != null) productApi(service, path[1], apiId.substring(apiId.lastIndexOf('/') + 1));
            } else if (path.length == 4 && path[0].equalsIgnoreCase("apis") && path[2].equalsIgnoreCase("operations")) {
                String api = child(service, "apis", path[1]);
                out.asset(api, API);
                out.link(service.identifier(), api, SERVICE_API);
                operations.computeIfAbsent(api, k -> new LinkedHashSet<>())
                    .add(prop(e, "method") + " " + prop(e, "urlTemplate") + " (" + name(e, path[3]) + ")");
            } else if (path[path.length - 2].equalsIgnoreCase("policies")) {
                policy(e, service, path);
            } else {
                ignored++;
            }
        }

        private static String child(ArmId service, String collection, String name) {
            return service.identifier() + "/" + collection.toLowerCase(Locale.ROOT) + "/" + name.toLowerCase(Locale.ROOT);
        }

        private void service(JsonNode e, ArmId service, Map<String, Object> meta) {
            put(meta, "name", text(e, "name"));
            put(meta, "location", text(e, "location"));
            put(meta, "resourceType", "Microsoft.ApiManagement/service");
            put(meta, "sku", text(e.path("sku"), "name"));
            put(meta, "virtualNetworkType", prop(e, "virtualNetworkType"));
            put(meta, "publicNetworkAccess", prop(e, "publicNetworkAccess"));
            String gateway = prop(e, "gatewayUrl");
            if (gateway != null) {
                gateway = trimSlash(gateway);
                gatewayUrls.put(service.identifier(), gateway);
                put(meta, "gatewayUrl", gateway);
                String webApp = webApp(gateway);
                out.link(service.identifier(), webApp, AzureAssets.RESOURCE_WEBAPP);
                domain(service, gateway);
            }
            JsonNode hosts = property(e, "hostnameConfigurations");
            if (hosts != null) hosts.forEach(h -> {
                String host = text(h, "hostName");
                if (host != null) domain(service, "https://" + host);
            });
        }

        private void domain(ArmId service, String url) {
            String host = host(url);
            if (host == null || !host.matches(".*[a-z].*")) return;
            out.asset(host, AssetType.DOMAIN);
            out.link(service.identifier(), host, AzureAssets.RESOURCE_DOMAIN);
        }

        private String webApp(String url) {
            out.asset(url, AssetType.WEB_APPLICATION);
            return url;
        }

        private void api(JsonNode e, ArmId service, String identifier) {
            Map<String, Object> meta = out.asset(identifier, API);
            put(meta, "name", name(e, identifier.substring(identifier.lastIndexOf('/') + 1)));
            String path = prop(e, "path");
            put(meta, "path", path);
            put(meta, "protocols", joined(property(e, "protocols")));
            put(meta, "subscriptionRequired", prop(e, "subscriptionRequired"));
            put(meta, "apiType", prop(e, "apiType") != null ? prop(e, "apiType") : prop(e, "type", true));
            put(meta, "apiVersion", prop(e, "apiVersion"));
            String backendUrl = prop(e, "serviceUrl");
            put(meta, "serviceUrl", backendUrl);
            out.link(service.identifier(), identifier, SERVICE_API);
            if (path != null) apiPaths.put(identifier, new String[]{service.identifier(), path});
            if (isHttp(backendUrl)) out.link(identifier, webApp(trimSlash(backendUrl)), API_FORWARDS);
        }

        private void product(JsonNode e, ArmId service, String identifier) {
            Map<String, Object> meta = out.asset(identifier, PRODUCT);
            put(meta, "name", name(e, identifier.substring(identifier.lastIndexOf('/') + 1)));
            put(meta, "state", prop(e, "state"));
            put(meta, "subscriptionRequired", prop(e, "subscriptionRequired"));
            put(meta, "approvalRequired", prop(e, "approvalRequired"));
            out.link(service.identifier(), identifier, SERVICE_PRODUCT);
        }

        private void productApi(ArmId service, String product, String api) {
            String productId = child(service, "products", product);
            String apiId = child(service, "apis", api);
            out.asset(productId, PRODUCT);
            out.asset(apiId, API);
            out.link(service.identifier(), productId, SERVICE_PRODUCT);
            out.link(service.identifier(), apiId, SERVICE_API);
            out.link(productId, apiId, PRODUCT_API);
        }

        private void backend(JsonNode e, ArmId service, String identifier) {
            Map<String, Object> meta = out.asset(identifier, BACKEND);
            put(meta, "name", name(e, identifier.substring(identifier.lastIndexOf('/') + 1)));
            String url = prop(e, "url");
            put(meta, "url", url);
            put(meta, "protocol", prop(e, "protocol"));
            JsonNode tls = property(e, "tls");
            if (tls != null) {
                put(meta, "validateCertificateChain", scalar(tls.get("validateCertificateChain")));
                put(meta, "validateCertificateName", scalar(tls.get("validateCertificateName")));
            }
            out.link(service.identifier(), identifier, SERVICE_BACKEND);
            if (isHttp(url)) out.link(identifier, webApp(trimSlash(url)), BACKEND_WEBAPP);
            // Written as a management URL: https://management.azure.com/subscriptions/...
            String resource = prop(e, "resourceId");
            int at = resource == null ? -1 : resource.toLowerCase(Locale.ROOT).indexOf("/subscriptions/");
            ArmId target = at < 0 ? null : ArmId.parse(resource.substring(at));
            if (target != null) {
                out.container(target);
                out.link(identifier, target.identifier(), BACKEND_RESOURCE);
            }
        }

        private void namedValue(JsonNode e, ArmId service, String identifier, String id) {
            Map<String, Object> meta = out.asset(identifier, NAMED_VALUE);
            String name = name(e, id);
            put(meta, "name", name);
            put(meta, "secret", prop(e, "secret"));
            put(meta, "keyVaultSecret", text(property(e, "keyVault"), "secretIdentifier"));
            put(meta, "value", prop(e, "value"));
            put(meta, "tags", joined(property(e, "tags")));
            out.link(service.identifier(), identifier, SERVICE_NAMED_VALUE);
            namedValues.put(service.identifier() + "|" + name.toLowerCase(Locale.ROOT), identifier);
            namedValues.put(service.identifier() + "|" + id.toLowerCase(Locale.ROOT), identifier);
        }

        private void policy(JsonNode e, ArmId service, String[] path) {
            String xml = prop(e, "value");
            if (xml == null) return;
            if (path.length == 2) {
                out.container(service).put("policy", xml);
                policies.add(new String[]{service.identifier(), AzureAssets.RESOURCE, service.identifier(), xml});
            } else if (path.length == 4 && (path[0].equalsIgnoreCase("apis") || path[0].equalsIgnoreCase("products"))) {
                boolean api = path[0].equalsIgnoreCase("apis");
                String owner = child(service, path[0], path[1]);
                out.asset(owner, api ? API : PRODUCT).put("policy", xml);
                out.link(service.identifier(), owner, api ? SERVICE_API : SERVICE_PRODUCT);
                policies.add(new String[]{owner, api ? API : PRODUCT, service.identifier(), xml});
            } else if (path.length == 6 && path[0].equalsIgnoreCase("apis") && path[2].equalsIgnoreCase("operations")) {
                String owner = child(service, "apis", path[1]);
                out.asset(owner, API);
                out.link(service.identifier(), owner, SERVICE_API);
                operationPolicies.computeIfAbsent(owner, k -> new LinkedHashSet<>()).add("<!-- " + path[3] + " -->\n" + xml);
                policies.add(new String[]{owner, API, service.identifier(), xml});
            } else {
                ignored++;
            }
        }

        ParseResult finish() {
            operations.forEach((api, list) -> out.asset(api, API).put("operations", String.join("\n", list)));
            operationPolicies.forEach((api, list) ->
                out.asset(api, API).put("operationPolicies", String.join("\n\n", list)));
            for (String[] p : policies) {
                for (Matcher m = NAMED_VALUE_REF.matcher(p[3]); m.find(); ) {
                    String target = namedValues.get(p[2] + "|" + m.group(1).toLowerCase(Locale.ROOT));
                    if (target != null) out.link(p[0], target, USES_NAMED_VALUE);
                }
                if (!API.equals(p[1])) continue;
                for (Matcher m = BACKEND_ID.matcher(p[3]); m.find(); ) {
                    String backend = p[2] + "/backends/" + m.group(1).toLowerCase(Locale.ROOT);
                    out.asset(backend, BACKEND).putIfAbsent("name", m.group(1));
                    out.link(p[2], backend, SERVICE_BACKEND);
                    out.link(p[0], backend, API_BACKEND);
                }
            }
            apiPaths.forEach((api, info) -> publish(api, gatewayUrls.get(info[0]), info[1]));
            ParseResult result = out.toResult();
            if (ignored > 0) result.addWarning(ignored + " entries are not API Management entities this importer reads");
            return result;
        }

        /** The API's public URL, as a web endpoint under the gateway's web application. Needs
         *  the service entry in the same file, which gives the gateway URL. */
        private void publish(String api, String gateway, String path) {
            if (gateway == null) return;
            String url = path.isBlank() ? gateway : gateway + "/" + path.replaceAll("^/+|/+$", "");
            out.asset(gateway, AssetType.WEB_APPLICATION);
            out.asset(gateway, AssetType.WEB_ENDPOINT);
            out.link(gateway, gateway, AssetLinkType.WEBAPP_ENDPOINT);
            if (!url.equals(gateway)) {
                out.asset(url, AssetType.WEB_ENDPOINT);
                out.link(gateway, url, AssetLinkType.ENDPOINT_CHILD);
            }
            out.link(api, url, API_ENDPOINT);
        }
    }

    // ── JSON ────────────────────────────────────────────────────────────────

    /** A field wherever it is: under {@code properties} or flattened. */
    private static JsonNode property(JsonNode e, String field) {
        JsonNode v = e.path("properties").get(field);
        if (v == null || v.isNull()) v = e.get(field);
        return v == null || v.isNull() ? null : v;
    }

    private static String prop(JsonNode e, String field) {
        return scalar(property(e, field));
    }

    /** {@code type} is also the ARM resource type at the top level, so only look inside. */
    private static String prop(JsonNode e, String field, boolean propertiesOnly) {
        return scalar(e.path("properties").get(field));
    }

    private static String scalar(JsonNode v) {
        return v == null || v.isNull() || v.isContainerNode() || v.asText().isBlank() ? null : v.asText();
    }

    private static String text(JsonNode node, String field) {
        return node == null ? null : scalar(node.get(field));
    }

    private static String name(JsonNode e, String fallback) {
        String display = prop(e, "displayName");
        return display != null ? display : fallback;
    }

    private static String joined(JsonNode array) {
        if (array == null || !array.isArray()) return null;
        List<String> out = new ArrayList<>();
        array.forEach(x -> out.add(x.asText()));
        return out.isEmpty() ? null : String.join(", ", out);
    }

    private static void put(Map<String, Object> meta, String key, String value) {
        if (value != null) meta.put(key, value);
    }

    private static boolean isHttp(String url) {
        return url != null && url.matches("(?i)^https?://[^\\s{}]+$") && host(url) != null;
    }

    private static String host(String url) {
        try {
            String h = URI.create(url).getHost();
            return h == null ? null : h.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String trimSlash(String url) {
        return url.replaceAll("/+$", "");
    }
}
