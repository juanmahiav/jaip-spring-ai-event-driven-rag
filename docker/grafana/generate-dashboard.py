"""Generates the provisioned Grafana dashboard.

Usage: python3 docker/grafana/generate-dashboard.py docker/grafana/dashboards/event-rag.json
"""
import json
import sys

PROM = {"type": "prometheus", "uid": "prometheus"}
TEMPO = {"type": "tempo", "uid": "tempo"}

panels = []
y = 0
pid = 0


def next_id():
    global pid
    pid += 1
    return pid


def row(title):
    global y
    panels.append({"type": "row", "title": title, "id": next_id(), "collapsed": False,
                   "gridPos": {"h": 1, "w": 24, "x": 0, "y": y}, "panels": []})
    y += 1


def ts(title, targets, unit, x, w=12, h=8, description="", stack=False):
    panel = {
        "type": "timeseries", "title": title, "id": next_id(), "datasource": PROM,
        "description": description,
        "gridPos": {"h": h, "w": w, "x": x, "y": y},
        "fieldConfig": {"defaults": {"unit": unit, "custom": {
            "drawStyle": "line", "lineWidth": 1, "fillOpacity": 10, "showPoints": "never",
            "stacking": {"mode": "normal" if stack else "none"}}}, "overrides": []},
        "options": {"legend": {"displayMode": "table", "placement": "bottom", "calcs": ["lastNotNull", "max"]},
                    "tooltip": {"mode": "multi", "sort": "desc"}},
        "targets": [dict({"datasource": PROM, "refId": chr(65 + i), "range": True}, **t) for i, t in enumerate(targets)],
    }
    panels.append(panel)


def stat(title, expr, unit, x, w=6, h=4, description=""):
    panels.append({
        "type": "stat", "title": title, "id": next_id(), "datasource": PROM, "description": description,
        "gridPos": {"h": h, "w": w, "x": x, "y": y},
        "fieldConfig": {"defaults": {"unit": unit, "decimals": 0}, "overrides": []},
        "options": {"reduceOptions": {"calcs": ["lastNotNull"]}, "colorMode": "value", "graphMode": "none",
                    "textMode": "value_and_name"},
        "targets": [{"datasource": PROM, "refId": "A", "expr": expr, "legendFormat": "{{outcome}}{{status}}", "instant": True}],
    })


def p95(metric, by, extra=""):
    return f"histogram_quantile(0.95, sum by (le, {by}) (rate({metric}_bucket{extra}[$__rate_interval])))"


# ---------------------------------------------------------------- overview
row("Overview")
stat("Chat requests by outcome (since start)", "sum by (outcome) (ai_chat_requests_total)", "short", 0, w=8,
     description="answered = model answered directly (RAG); tool_call = model asked for an MCP tool; model_error = LLM unavailable")
stat("Tool calls by status (since start)", "sum by (status) (tool_calls_total)", "short", 8, w=8,
     description="SUCCESS, REJECTED (policy: allowlist or schema validation) or ERROR (tool or transport failure)")
stat("LLM tokens (since start)", "sum by (gen_ai_token_type) (gen_ai_client_token_usage_total{gen_ai_operation_name=\"chat\",gen_ai_token_type!=\"total\"})",
     "short", 16, w=8)
panels[-1]["targets"][0]["legendFormat"] = "{{gen_ai_token_type}}"
y += 4

# ---------------------------------------------------------------- latency
row("Latency per service (p95)")
ts("HTTP p95 by service", [{"expr": p95("http_server_requests_seconds", "application"),
                            "legendFormat": "{{application}}", "exemplar": True}], "s", 0,
   description="Inbound HTTP (actuator excluded). edge-gateway = POST /api/chat, mcp-server = MCP JSON-RPC over /mcp.")
ts("Kafka listener processing p95", [{"expr": p95("spring_kafka_listener_seconds", "application, messaging_source_name"),
                                     "legendFormat": "{{application}} <- {{messaging_source_name}}", "exemplar": True}], "s", 12,
   description="Time to process one record. ai-service <- ai.requests.v1 includes retrieval and the streamed LLM answer.")
y += 8
ts("LLM / embedding p95 by model", [{"expr": p95("gen_ai_client_operation_seconds", "application, gen_ai_operation_name, gen_ai_response_model"),
                                     "legendFormat": "{{application}} {{gen_ai_operation_name}} {{gen_ai_response_model}}", "exemplar": True}], "s", 0)
ts("MCP tool call p95 by tool", [{"expr": p95("mcp_tool_call_seconds", "tool"), "legendFormat": "{{tool}}", "exemplar": True}], "s", 12,
   description="tools/call round trip from tool-service to mcp-server")
y += 8
ts("Vector search p95 (Qdrant)", [{"expr": p95("db_vector_client_operation_seconds", "application, db_operation_name"),
                                   "legendFormat": "{{application}} {{db_operation_name}}", "exemplar": True}], "s", 0)
ts("Kafka publish p95", [{"expr": p95("spring_kafka_template_seconds", "application, messaging_destination_name"),
                          "legendFormat": "{{application}} -> {{messaging_destination_name}}"}], "s", 12)
y += 8

# ---------------------------------------------------------------- throughput
row("Kafka throughput")
ts("Records produced per topic", [{"expr": "sum by (topic) (rate(kafka_producer_topic_record_send_total[$__rate_interval]))",
                                   "legendFormat": "{{topic}}"}], "rps", 0, stack=True,
   description="ai.responses.v1 includes the streamed partial chunks")
ts("Records consumed per service and topic", [{"expr": "sum by (application, topic) (rate(kafka_consumer_fetch_manager_records_consumed_total{topic=~\".*\\\\..*\"}[$__rate_interval]))",
                                               "legendFormat": "{{application}} <- {{topic}}"}], "rps", 12, stack=True)
y += 8

# ---------------------------------------------------------------- tools and LLM
row("Tools and LLM")
ts("Tool calls per second by tool and status", [{"expr": "sum by (tool, status) (rate(tool_calls_total[$__rate_interval]))",
                                                 "legendFormat": "{{tool}} {{status}}"}], "ops", 0, stack=True)
ts("LLM tokens per minute", [{"expr": "sum by (gen_ai_token_type, gen_ai_response_model) (rate(gen_ai_client_token_usage_total{gen_ai_operation_name=\"chat\",gen_ai_token_type!=\"total\"}[$__rate_interval])) * 60",
                              "legendFormat": "{{gen_ai_response_model}} {{gen_ai_token_type}}"}], "short", 12)
y += 8

# ---------------------------------------------------------------- errors
row("Errors")
ts("HTTP 5xx per service", [{"expr": "sum by (application) (rate(http_server_requests_seconds_count{status=~\"5..\"}[$__rate_interval]))",
                             "legendFormat": "{{application}}"}], "ops", 0, w=8)
ts("Kafka listener and producer errors", [
    {"expr": "sum by (application, messaging_source_name) (rate(spring_kafka_listener_seconds_count{error!=\"none\"}[$__rate_interval]))",
     "legendFormat": "listener {{application}} <- {{messaging_source_name}}"},
    {"expr": "sum by (application, topic) (rate(kafka_producer_topic_record_error_total[$__rate_interval]))",
     "legendFormat": "producer {{application}} -> {{topic}}"}], "ops", 8, w=8)
ts("Rejected/failed tool calls and LLM errors", [
    {"expr": "sum by (tool, status) (rate(tool_calls_total{status!=\"SUCCESS\"}[$__rate_interval]))",
     "legendFormat": "tool {{tool}} {{status}}"},
    {"expr": "sum by (gen_ai_operation_name) (rate(gen_ai_client_operation_seconds_count{error!=\"none\"}[$__rate_interval]))",
     "legendFormat": "llm {{gen_ai_operation_name}} error"},
    {"expr": "sum (rate(ai_chat_requests_total{outcome=\"model_error\"}[$__rate_interval]))",
     "legendFormat": "chat model_error"}], "ops", 16, w=8)
y += 8

# ---------------------------------------------------------------- traces
row("Traces")
panels.append({
    "type": "table", "title": "Recent chat requests (Tempo)", "id": next_id(), "datasource": TEMPO,
    "description": "One trace per chat request: edge-gateway -> Kafka -> ai-service -> Kafka -> tool-service -> MCP server -> ai-service -> edge-gateway. Click a trace id to open it (sign in first: opening a trace uses Explore, which the anonymous viewer cannot use).",
    "gridPos": {"h": 9, "w": 24, "x": 0, "y": y},
    "targets": [{"datasource": TEMPO, "refId": "A", "queryType": "traceql", "limit": 20,
                 "query": "{ resource.service.name = \"edge-gateway\" && name = \"http post /api/chat\" }"}],
})

dashboard = {
    "uid": "event-rag", "title": "Event-driven RAG", "tags": ["event-rag", "spring-ai", "kafka", "mcp"],
    "timezone": "browser", "schemaVersion": 41, "version": 1, "editable": False,
    "refresh": "10s", "time": {"from": "now-30m", "to": "now"},
    "panels": panels, "templating": {"list": []}, "annotations": {"list": []},
}

with open(sys.argv[1], "w") as f:
    json.dump(dashboard, f, indent=2)
    f.write("\n")
print(f"{len(panels)} panels written")
