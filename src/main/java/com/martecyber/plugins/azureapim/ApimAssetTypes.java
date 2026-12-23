package com.martecyber.plugins.azureapim;

import com.martecyber.ares.assets.AssetFieldSpec;
import com.martecyber.ares.assets.AssetLinkSpec;
import com.martecyber.ares.assets.AssetLinkSpec.ScopePropagation;
import com.martecyber.ares.assets.AssetType;
import com.martecyber.ares.assets.AssetTypeProvider;
import com.martecyber.ares.assets.AssetTypeSpec;
import com.martecyber.plugins.azure.AzureAssets;

import java.util.List;
import java.util.Set;

public class ApimAssetTypes implements AssetTypeProvider {

    public static final String API         = "apim_api";
    public static final String PRODUCT     = "apim_product";
    public static final String BACKEND     = "apim_backend";
    public static final String NAMED_VALUE = "apim_named_value";

    public static final String SERVICE_API         = "apim_service_api";
    public static final String SERVICE_PRODUCT     = "apim_service_product";
    public static final String SERVICE_BACKEND     = "apim_service_backend";
    public static final String SERVICE_NAMED_VALUE = "apim_service_named_value";
    public static final String PRODUCT_API         = "apim_product_api";
    public static final String API_BACKEND         = "apim_api_backend";
    public static final String API_FORWARDS        = "apim_api_webapp";
    public static final String API_ENDPOINT        = "apim_api_endpoint";
    public static final String BACKEND_WEBAPP      = "apim_backend_webapp";
    public static final String BACKEND_RESOURCE    = "apim_backend_resource";
    public static final String USES_NAMED_VALUE    = "apim_uses_named_value";

    @Override
    public List<AssetTypeSpec> assetTypes() {
        return List.of(
            type(API, "APIMAPI", "APIM API", "pi-sitemap", "#e0801f",
                field("path", "Path"), field("protocols", "Protocols"), field("serviceUrl", "Backend URL"),
                field("subscriptionRequired", "Subscription required"), field("apiType", "API type"),
                field("apiVersion", "Version"), field("operations", "Operations"), field("policy", "Policy"),
                field("operationPolicies", "Operation policies")),
            type(PRODUCT, "APIMPROD", "APIM product", "pi-gift", "#d0a020",
                field("state", "State"), field("subscriptionRequired", "Subscription required"),
                field("approvalRequired", "Approval required"), field("policy", "Policy")),
            type(BACKEND, "APIMBE", "APIM backend", "pi-server", "#c05030",
                field("url", "URL"), field("protocol", "Protocol"),
                field("validateCertificateChain", "Validates certificate chain"),
                field("validateCertificateName", "Validates certificate name")),
            type(NAMED_VALUE, "APIMNV", "APIM named value", "pi-tag", "#a0a030",
                field("secret", "Secret"), field("keyVaultSecret", "Key Vault secret"), field("value", "Value"),
                field("tags", "Tags")));
    }

    @Override
    public List<AssetLinkSpec> assetLinks() {
        return List.of(
            link(SERVICE_API, "Publishes API", AzureAssets.RESOURCE, API, ScopePropagation.FORWARD),
            link(SERVICE_PRODUCT, "Offers product", AzureAssets.RESOURCE, PRODUCT, ScopePropagation.FORWARD),
            link(SERVICE_BACKEND, "Defines backend", AzureAssets.RESOURCE, BACKEND, ScopePropagation.FORWARD),
            link(SERVICE_NAMED_VALUE, "Stores named value", AzureAssets.RESOURCE, NAMED_VALUE, ScopePropagation.FORWARD),
            link(PRODUCT_API, "Includes API", PRODUCT, API, ScopePropagation.NONE),
            link(API_BACKEND, "Uses backend", API, BACKEND, ScopePropagation.FORWARD),
            link(API_FORWARDS, "Forwards to", API, AssetType.WEB_APPLICATION, ScopePropagation.NONE),
            link(API_ENDPOINT, "Published at", API, AssetType.WEB_ENDPOINT, ScopePropagation.BOTH),
            link(BACKEND_WEBAPP, "Points to", BACKEND, AssetType.WEB_APPLICATION, ScopePropagation.NONE),
            link(BACKEND_RESOURCE, "Backed by resource", BACKEND, AzureAssets.RESOURCE, ScopePropagation.NONE),
            new AssetLinkSpec(USES_NAMED_VALUE, "Uses named value",
                Set.of(AzureAssets.RESOURCE, API, PRODUCT), Set.of(NAMED_VALUE), ScopePropagation.NONE));
    }

    private static AssetTypeSpec type(String key, String code, String label, String icon, String color,
                                      AssetFieldSpec... fields) {
        return new AssetTypeSpec(key, code, label, icon, color, true, "name", List.of(fields));
    }

    private static AssetFieldSpec field(String key, String label) {
        return new AssetFieldSpec(key, label);
    }

    private static AssetLinkSpec link(String key, String label, String from, String to, ScopePropagation propagation) {
        return new AssetLinkSpec(key, label, Set.of(from), Set.of(to), propagation);
    }
}
