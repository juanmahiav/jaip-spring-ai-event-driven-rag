#!/usr/bin/env python3
"""Fails if a service reads an environment variable (${VAR...} in its application.yml) that
docker/compose.yml does not pass to its container. Run from the repository root (CI does)."""
import json
import re
import subprocess
import sys

SERVICES = ["ai-service", "tool-service", "edge-gateway", "vector-service", "mcp-server"]
# Fixed by the compose topology on purpose.
NOT_CONFIGURABLE = {"SERVER_PORT", "QDRANT_GRPC_PORT"}

rendered = json.loads(subprocess.run(
    ["docker", "compose", "-f", "docker/compose.yml", "config", "--format", "json"],
    check=True, capture_output=True, text=True).stdout)

missing = {}
for service in SERVICES:
    with open(f"{service}/src/main/resources/application.yml", encoding="utf-8") as f:
        read = set(re.findall(r"\$\{([A-Z][A-Z0-9_]*)", f.read())) - NOT_CONFIGURABLE
    passed = set(rendered["services"][service].get("environment", {}))
    if read - passed:
        missing[service] = sorted(read - passed)

if missing:
    for service, names in missing.items():
        print(f"{service}: not passed by docker/compose.yml: {', '.join(names)}")
    sys.exit(1)
print("compose passes every setting the services read")
