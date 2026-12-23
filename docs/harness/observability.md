# 可选监控

日常刷题不需要启动监控。启用后可在 Grafana 查看对话、模型、工具、子 Agent 和上下文压缩的耗时、错误及 Token 用量。

## 启动

启动 Docker Desktop 的 Linux 引擎，在项目根目录执行：

```powershell
docker compose -f .\gode-server\observability\compose.yaml up -d
```

在 IDEA 的 `com.gode.Application` 环境变量中加入以下内容，重启后发送一次消息：

```dotenv
GODE_OTEL_ENABLED=true
OTEL_SERVICE_NAME=gode-harness
OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:4318
OTEL_METRIC_EXPORT_INTERVAL=5000
```

打开 `http://127.0.0.1:3000`，初始账号和密码均为 `admin`。

## 查看

- **执行明细**：Explore 选择 Tempo，按控制台中的 `traceId` 查询，展开模型、工具等操作，比较时间轴上的耗时与错误。
- **统计图表**：Dashboards → New → Import，导入 `gode-server/observability/gode-runtime-dashboard.json`，选择 Prometheus 数据源。
- **Token**：依赖模型服务实际返回的用量。Cache 已包含在输入中，不重复累加；未报告不代表零消耗。

也可在 Tempo 用 TraceQL 查找最近的对话：

```traceql
{ resource.service.name = "gode-harness" && name = "agent.turn" }
```

监控数据默认存放在 `D:\Gode Harness\observability`。其他磁盘或系统可在运行 Compose 前设置 `GODE_OTEL_DATA_DIR`。

## 模型输入输出

开启 OTel 后，默认在本机 `model-calls/` 保存模型调用诊断副本。展开 `model.request`，通过 `gode.model.record.file` 定位文件；正文不上传到 Tempo 或 Prometheus。

诊断文件可能包含对话内容，即使经过脱敏也不要直接公开。可设置 `GODE_MODEL_RECORDING_ENABLED=false` 关闭；它独立于用于会话恢复的 JSONL 日志。

## 关闭

设置 `GODE_OTEL_ENABLED=false` 并重启后端停止采集。停止监控容器：

```powershell
docker compose -f .\gode-server\observability\compose.yaml down
```

停止容器会保留监控数据。监控服务离线不阻止正常对话，但未导出的监控数据可能丢失。
