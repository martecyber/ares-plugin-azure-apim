#!/usr/bin/env python3
"""Collects an API Management service into one JSON file for the "Azure API Management JSON"
importer. Read only: it only issues GETs through `az rest`, so `az login` with Reader on the
service is enough. Secret named values come without their value.

    python3 apim_export.py <subscription-id> <resource-group> <service-name> [output.json]
"""
import json
import subprocess
import sys

API_VERSION = "2022-08-01"


def get(path, params="", optional=False):
    url = f"{path}?api-version={API_VERSION}{params}" if path.startswith("/") else path
    run = subprocess.run(["az", "rest", "--method", "get", "--url", url, "-o", "json"],
                         capture_output=True, text=True)
    if run.returncode == 0:
        text = run.stdout.strip()
        if not text:
            return None
        try:
            return json.loads(text)
        except ValueError:
            # a policy served as bare XML instead of the JSON contract
            return {"properties": {"value": text}}
    if optional and ("NotFound" in run.stderr or "not found" in run.stderr.lower()):
        return None
    print(f"warning: {path.split('?')[0]}: {run.stderr.strip()[:300]}", file=sys.stderr)
    return None


def pages(path, params=""):
    page = get(path, params)
    while page:
        yield from page.get("value", [])
        page = get(page["nextLink"]) if page.get("nextLink") else None


def main():
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    subscription, group, name = sys.argv[1:4]
    output = sys.argv[4] if len(sys.argv) == 5 else f"apim-{name}.json"
    service = (f"/subscriptions/{subscription}/resourceGroups/{group}"
               f"/providers/Microsoft.ApiManagement/service/{name}")

    head = get(service)
    if not head:
        sys.exit("Could not read the service: check the arguments and `az login`.")
    out = [head]

    def policy(owner):
        found = get(f"{owner}/policies/policy", "&format=rawxml", optional=True)
        if found:
            found.setdefault("id", f"{owner}/policies/policy")
            out.append(found)

    policy(service)
    for api in pages(f"{service}/apis"):
        out.append(api)
        policy(api["id"])
        for operation in pages(f"{api['id']}/operations"):
            out.append(operation)
            policy(operation["id"])
    for product in pages(f"{service}/products"):
        out.append(product)
        policy(product["id"])
        for api in pages(f"{product['id']}/apis"):
            # listed under the service's own id: rewritten to say which product includes it
            out.append({"id": f"{product['id']}/apis/{api['name']}"})
    out.extend(pages(f"{service}/backends"))
    out.extend(pages(f"{service}/namedValues"))

    with open(output, "w", encoding="utf-8") as file:
        json.dump({"value": out}, file, indent=1)
    print(f"{len(out)} entries written to {output}")


if __name__ == "__main__":
    main()
