package com.martecyber.plugins.azureapim;

import com.martecyber.ares.assets.AssetLinkSpec;
import com.martecyber.ares.assets.AssetLinkType;
import com.martecyber.ares.imports.ParseResult;
import com.martecyber.ares.imports.ParsedAsset;
import com.martecyber.plugins.azure.AzureAssetTypes;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ApimJsonParserTest {

    private static final String SERVICE = "/subscriptions/11111111-2222-3333-4444-555555555555"
        + "/resourcegroups/rg-apim/providers/microsoft.apimanagement/service/contoso-apim";
    private static final String GATEWAY = "https://contoso-apim.azure-api.net";

    private final ApimJsonParser parser = new ApimJsonParser();

    private ParseResult sample() throws Exception {
        byte[] content = getClass().getResourceAsStream("/apim-export.json").readAllBytes();
        assertTrue(parser.validate(content));
        return parser.parse(content);
    }

    private static Map<String, Object> meta(ParseResult r, String identifier, String type) {
        return r.getAssets().stream().filter(a -> a.getIdentifier().equals(identifier) && a.getType().equals(type))
            .findFirst().orElseThrow(() -> new AssertionError("no " + type + " " + identifier)).getMetadata();
    }

    private static boolean linked(ParseResult r, String from, String type, String to) {
        return r.getLinks().stream().anyMatch(l -> l.getFromIdentifier().equals(from)
            && l.getLinkType().equals(type) && l.getToIdentifier().equals(to));
    }

    @Test
    void everyLinkIsDeclaredAndHasBothEndsInTheFile() throws Exception {
        ParseResult r = sample();
        List<AssetLinkSpec> specs = new ArrayList<>(new ApimAssetTypes().assetLinks());
        specs.addAll(new AzureAssetTypes().assetLinks());
        for (var l : r.getLinks()) {
            var froms = r.getAssets().stream().filter(a -> a.getIdentifier().equals(l.getFromIdentifier())).map(ParsedAsset::getType).toList();
            var tos = r.getAssets().stream().filter(a -> a.getIdentifier().equals(l.getToIdentifier())).map(ParsedAsset::getType).toList();
            boolean ok = specs.stream().anyMatch(s -> s.key().equals(l.getLinkType())
                    && froms.stream().anyMatch(s.fromTypes()::contains) && tos.stream().anyMatch(s.toTypes()::contains))
                || froms.stream().anyMatch(f -> tos.stream().anyMatch(t -> builtIn(f, l.getLinkType(), t)));
            assertTrue(ok, l.getFromIdentifier() + " " + l.getLinkType() + " " + l.getToIdentifier());
        }
    }

    private static boolean builtIn(String from, String link, String to) {
        try {
            AssetLinkType.validate(from, link, to);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @Test
    void readsApisWithTheirOperationsPoliciesAndExposure() throws Exception {
        ParseResult r = sample();
        String api = SERVICE + "/apis/orders";

        var meta = meta(r, api, "apim_api");
        assertEquals("Orders API", meta.get("name"));
        assertEquals("false", meta.get("subscriptionRequired"));
        assertEquals("https, http", meta.get("protocols"));
        assertEquals("GET / (List orders)\nDELETE /{id} (Delete order)", meta.get("operations"));
        assertTrue(linked(r, SERVICE, "apim_service_api", api));
        assertTrue(linked(r, SERVICE + "/products/starter", "apim_product_api", api));
        assertTrue(linked(r, api, "apim_api_backend", SERVICE + "/backends/orders-be"));
        assertTrue(linked(r, api, "apim_api_endpoint", GATEWAY + "/orders"));
        assertTrue(linked(r, SERVICE, "azure_resource_domain", "api.contoso.example"));
    }

    @Test
    void readsBackendsAndNamedValues() throws Exception {
        ParseResult r = sample();
        String backend = SERVICE + "/backends/orders-be";

        assertEquals("false", meta(r, backend, "apim_backend").get("validateCertificateChain"));
        assertTrue(linked(r, backend, "apim_backend_webapp", "https://orders-func.azurewebsites.net/api"));
        assertTrue(linked(r, backend, "apim_backend_resource",
            "/subscriptions/11111111-2222-3333-4444-555555555555/resourcegroups/rg-apim/providers/microsoft.web/sites/orders-func"));
        assertEquals("hunter2", meta(r, SERVICE + "/namedvalues/shared-key",
            "apim_named_value").get("value"));
        assertTrue(linked(r, SERVICE, "apim_uses_named_value", SERVICE + "/namedvalues/shared-key"));
    }

    @Test
    void readsFlattenedAzOutput() throws Exception {
        byte[] content = ("[{\"id\":\"" + SERVICE + "/apis/echo\",\"name\":\"echo\",\"displayName\":\"Echo\","
            + "\"path\":\"echo\",\"type\":\"Microsoft.ApiManagement/service/apis\"}]").getBytes(StandardCharsets.UTF_8);

        ParseResult r = parser.parse(content);

        assertEquals("Echo", meta(r, SERVICE + "/apis/echo", "apim_api").get("name"));
        assertNull(meta(r, SERVICE + "/apis/echo", "apim_api").get("apiType"));
    }

    @Test
    void refusesOtherJson() {
        assertFalse(parser.validate("[{\"id\":\"/subscriptions/x\"}]".getBytes(StandardCharsets.UTF_8)));
    }
}
