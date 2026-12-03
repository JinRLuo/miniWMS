#!/usr/bin/env python3
"""Render public Nginx templates with deployment values kept outside Git."""

import argparse
import ipaddress
import os
from pathlib import Path
import re


def domain(value):
    if not value or len(value) > 253 or not all(
        re.fullmatch(r"[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?", label)
        for label in value.split(".")
    ):
        raise argparse.ArgumentTypeError("Expected a DNS hostname without scheme, port or path")
    return value.lower()


def address(value):
    try:
        result = ipaddress.IPv4Address(value)
    except ipaddress.AddressValueError as error:
        raise argparse.ArgumentTypeError("Expected one IPv4 host address, not a network") from error
    if result.is_unspecified or result.is_multicast or result.is_loopback:
        raise argparse.ArgumentTypeError("Expected a dedicated host address")
    return str(result)


def render(output, site, app_ip, ingress_ip, legacy_site=None):
    values = {
        "SITE": domain(site),
        "APP_PRIVATE_IP": address(app_ip),
        "INGRESS_PRIVATE_IP": address(ingress_ip),
    }
    if values["APP_PRIVATE_IP"] == values["INGRESS_PRIVATE_IP"]:
        raise ValueError("Application and ingress addresses must differ")
    if legacy_site:
        values["LEGACY_SITE"] = domain(legacy_site)
    source = Path(__file__).resolve().parent
    output = Path(output).resolve()
    if output == source:
        raise ValueError("Render to a separate, untracked directory")
    output.mkdir(parents=True, exist_ok=True, mode=0o700)
    for template in sorted(source.iterdir()):
        if template.suffix not in (".conf", ".inc"):
            continue
        if template.name.startswith("legacy-") and not legacy_site:
            continue
        content = template.read_text()
        for key, value in values.items():
            content = content.replace("@@" + key + "@@", value)
        if re.search(r"@@[A-Z_]+@@", content):
            raise ValueError("Unresolved placeholder in " + template.name)
        target = output / template.name
        target.write_text(content)
        target.chmod(0o600)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--site", default=os.environ.get("WMS_SITE"), type=domain)
    parser.add_argument("--app-ip", default=os.environ.get("WMS_APP_PRIVATE_IP"), type=address)
    parser.add_argument("--ingress-ip", default=os.environ.get("WMS_INGRESS_PRIVATE_IP"), type=address)
    parser.add_argument("--legacy-site", default=os.environ.get("WMS_LEGACY_SITE"), type=domain)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if not all((args.site, args.app_ip, args.ingress_ip)):
        parser.error("Set site, app-ip and ingress-ip using flags or WMS_* environment variables")
    render(args.output, args.site, args.app_ip, args.ingress_ip, args.legacy_site)


if __name__ == "__main__":
    main()
