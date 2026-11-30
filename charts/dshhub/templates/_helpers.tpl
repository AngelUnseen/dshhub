{{- /*
DSHHub Helm Chart 模板辅助函数
*/}}

{{- /* 名称 */}}
{{- define "dshhub.name" -}}
{{- default "dshhub" .Values.nameOverride | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- /* 完整名称 */}}
{{- define "dshhub.fullname" -}}
{{- if .Values.fullnameOverride }}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- $name := default "dshhub" .Values.nameOverride }}
{{- if contains $name .Release.Name }}
{{- .Release.Name | trunc 63 | trimSuffix "-" }}
{{- else }}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" }}
{{- end }}
{{- end }}
{{- end }}

{{- /* Chart 标签 */}}
{{- define "dshhub.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" }}
{{- end }}

{{- /* 通用标签 */}}
{{- define "dshhub.labels" -}}
helm.sh/chart: {{ include "dshhub.chart" . }}
{{ include "dshhub.selectorLabels" . }}
{{- if .Chart.AppVersion }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
app.kubernetes.io/part-of: dshhub
{{- end }}

{{- /* 选择器标签 */}}
{{- define "dshhub.selectorLabels" -}}
app.kubernetes.io/name: {{ include "dshhub.name" . }}
{{- end }}

{{- /* 组件标签 */}}
{{- define "dshhub.server.labels" -}}
{{ include "dshhub.labels" . }}
app.kubernetes.io/component: server
{{- end }}
{{- define "dshhub.server.selectorLabels" -}}
{{ include "dshhub.selectorLabels" . }}
app.kubernetes.io/component: server
{{- end }}

{{- define "dshhub.web.labels" -}}
{{ include "dshhub.labels" . }}
app.kubernetes.io/component: web
{{- end }}
{{- define "dshhub.web.selectorLabels" -}}
{{ include "dshhub.selectorLabels" . }}
app.kubernetes.io/component: web
{{- end }}

{{- define "dshhub.scanner.labels" -}}
{{ include "dshhub.labels" . }}
app.kubernetes.io/component: scanner
{{- end }}
{{- define "dshhub.scanner.selectorLabels" -}}
{{ include "dshhub.selectorLabels" . }}
app.kubernetes.io/component: scanner
{{- end }}

{{- /* Bitnami PostgreSQL subchart 完整名称 */}}
{{- define "dshhub.postgresql.fullname" -}}
{{- if .Values.postgresql.fullnameOverride -}}
{{- .Values.postgresql.fullnameOverride | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- $name := default "postgresql" .Values.postgresql.nameOverride -}}
{{- if contains $name .Release.Name -}}
{{- .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" -}}
{{- end -}}
{{- end -}}
{{- end }}

{{- /* Bitnami Redis subchart 完整名称 */}}
{{- define "dshhub.redis.fullname" -}}
{{- if .Values.redis.fullnameOverride -}}
{{- .Values.redis.fullnameOverride | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- $name := default "redis" .Values.redis.nameOverride -}}
{{- if contains $name .Release.Name -}}
{{- .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" -}}
{{- end -}}
{{- end -}}
{{- end }}

{{- /* PostgreSQL Host */}}
{{- define "dshhub.postgresql.host" -}}
{{- if .Values.postgresql.enabled -}}
{{- $prefix := include "dshhub.postgresql.fullname" . -}}
{{- if eq .Values.postgresql.architecture "replication" -}}
{{- printf "%s-primary" $prefix -}}
{{- else -}}
{{- $prefix -}}
{{- end -}}
{{- else -}}
{{- .Values.externalDatabase.host -}}
{{- end -}}
{{- end }}

{{- /* PostgreSQL Port */}}
{{- define "dshhub.postgresql.port" -}}
{{- if .Values.postgresql.enabled -}}
{{- print "5432" -}}
{{- else -}}
{{- .Values.externalDatabase.port | default 5432 | int -}}
{{- end -}}
{{- end }}

{{- /* PostgreSQL Database */}}
{{- define "dshhub.postgresql.database" -}}
{{- if .Values.postgresql.enabled -}}
{{- .Values.postgresql.auth.database -}}
{{- else -}}
{{- .Values.externalDatabase.database -}}
{{- end -}}
{{- end }}

{{- /* PostgreSQL Username */}}
{{- define "dshhub.postgresql.username" -}}
{{- if .Values.postgresql.enabled -}}
{{- .Values.postgresql.auth.username -}}
{{- else -}}
{{- .Values.externalDatabase.username -}}
{{- end -}}
{{- end }}

{{- /* PostgreSQL Secret Name */}}
{{- define "dshhub.postgresql.secretName" -}}
{{- if .Values.postgresql.enabled -}}
{{- .Values.postgresql.auth.existingSecret | default (include "dshhub.postgresql.fullname" .) -}}
{{- else -}}
{{- include "dshhub.secretName" . -}}
{{- end -}}
{{- end }}

{{- /* PostgreSQL 密码 Secret key；postgres 使用管理员密码，其他用户使用应用密码 */}}
{{- define "dshhub.postgresql.passwordKey" -}}
{{- if eq .Values.postgresql.auth.username "postgres" -}}
{{- .Values.postgresql.auth.secretKeys.adminPasswordKey | default "postgres-password" -}}
{{- else -}}
{{- .Values.postgresql.auth.secretKeys.userPasswordKey | default "password" -}}
{{- end -}}
{{- end }}

{{- /* PostgreSQL JDBC URL */}}
{{- define "dshhub.jdbcUrl" -}}
{{- if .Values.postgresql.enabled -}}
{{- printf "jdbc:postgresql://%s:5432/%s" (include "dshhub.postgresql.host" .) .Values.postgresql.auth.database -}}
{{- else -}}
{{- if .Values.externalDatabase.jdbcUrl -}}
{{- .Values.externalDatabase.jdbcUrl -}}
{{- else -}}
{{- printf "jdbc:postgresql://%s:%d/%s" .Values.externalDatabase.host (.Values.externalDatabase.port | default 5432 | int) .Values.externalDatabase.database -}}
{{- end -}}
{{- end -}}
{{- end }}

{{- /* Redis Sentinel 节点列表（Redisson 需要具体 pod FQDN，格式: {pod}.{headless-svc}.{ns}.svc.cluster.local） */}}
{{- define "dshhub.redis.sentinel.nodes" -}}
{{- $fullname := include "dshhub.redis.fullname" . -}}
{{- $prefix := printf "%s-node" $fullname -}}
{{- $headless := printf "%s-headless" $fullname -}}
{{- /* Headless Service DNS resolves directly to pod IPs, so use the container port. */ -}}
{{- $port := .Values.redis.sentinel.containerPorts.sentinel | default 26379 -}}
{{- $replicas := .Values.redis.replica.replicaCount | default 3 | int -}}
{{- $nodes := list -}}{{- range $i := until $replicas -}}{{- $nodes = append $nodes (printf "%s-%d.%s.%s.svc.cluster.local:%v" $prefix $i $headless $.Release.Namespace $port) -}}{{- end -}}{{- join "," $nodes -}}
{{- end }}

{{- /* Redis Host */}}
{{- define "dshhub.redis.host" -}}
{{- if .Values.redis.enabled -}}
{{- if .Values.redis.sentinel.enabled -}}
{{- include "dshhub.redis.fullname" . -}}
{{- else -}}
{{- printf "%s-master" (include "dshhub.redis.fullname" .) -}}
{{- end -}}
{{- else -}}
{{- if .Values.externalRedis.cluster.enabled -}}
{{- $node := first .Values.externalRedis.cluster.nodes -}}
{{- first (splitList ":" $node) -}}
{{- else -}}
{{- .Values.externalRedis.host -}}
{{- end -}}
{{- end -}}
{{- end }}

{{- /* Redis Port */}}
{{- define "dshhub.redis.port" -}}
{{- if .Values.redis.enabled -}}
{{- if .Values.redis.sentinel.enabled -}}
{{- .Values.redis.sentinel.service.ports.sentinel | default 26379 -}}
{{- else -}}
{{- print "6379" -}}
{{- end -}}
{{- else -}}
{{- if .Values.externalRedis.cluster.enabled -}}
{{- $node := first .Values.externalRedis.cluster.nodes -}}
{{- last (splitList ":" $node) -}}
{{- else if .Values.externalRedis.sentinel.enabled -}}
{{- $node := first .Values.externalRedis.sentinel.nodes -}}
{{- last (splitList ":" $node) -}}
{{- else -}}
{{- .Values.externalRedis.port | default 6379 | int -}}
{{- end -}}
{{- end -}}
{{- end }}

{{- /* Redis Password Secret Name */}}
{{- define "dshhub.redis.secretName" -}}
{{- if .Values.redis.enabled -}}
{{- .Values.redis.auth.existingSecret | default (include "dshhub.redis.fullname" .) -}}
{{- else -}}
{{- include "dshhub.secretName" . -}}
{{- end -}}
{{- end }}

{{- /* Redis 密码 Secret key */}}
{{- define "dshhub.redis.passwordKey" -}}
{{- .Values.redis.auth.existingSecretPasswordKey | default "redis-password" -}}
{{- end }}

{{- /* Secret 名称 */}}
{{- define "dshhub.secretName" -}}
{{- .Values.existingSecret | default (printf "%s-secret" (include "dshhub.fullname" .)) }}
{{- end }}

{{- /* PostgreSQL Service 名称（用于 server initContainer 等待） */}}
{{- define "dshhub.postgresql.serviceName" -}}
{{- if .Values.postgresql.enabled -}}
{{- include "dshhub.postgresql.host" . -}}
{{- else -}}
{{- .Values.externalDatabase.host -}}
{{- end -}}
{{- end }}

{{- /* Redis Service 名称（用于 server initContainer 等待） */}}
{{- define "dshhub.redis.serviceName" -}}
{{- if .Values.redis.enabled -}}
{{- include "dshhub.redis.host" . -}}
{{- else -}}
{{- if .Values.externalRedis.cluster.enabled -}}
{{- $node := first .Values.externalRedis.cluster.nodes -}}
{{- first (splitList ":" $node) -}}
{{- else if .Values.externalRedis.sentinel.enabled -}}
{{- $node := first .Values.externalRedis.sentinel.nodes -}}
{{- first (splitList ":" $node) -}}
{{- else -}}
{{- .Values.externalRedis.host -}}
{{- end -}}
{{- end -}}
{{- end }}
