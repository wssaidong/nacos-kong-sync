{{/*
Expand the name of the chart.
*/}}
{{- define "nacos-kong-sync.name" -}}
{{- default .Chart.Name .Values.nameOverride | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{/*
Create a default fully qualified app name.
We truncate at 63 chars because some Kubernetes name fields are limited to this (by DNS naming spec).
*/}}
{{- define "nacos-kong-sync.fullname" -}}
{{- if .Values.fullnameOverride -}}
{{- .Values.fullnameOverride | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- $name := default .Chart.Name .Values.nameOverride -}}
{{- if contains $name .Release.Name -}}
{{- .Release.Name | trunc 63 | trimSuffix "-" -}}
{{- else -}}
{{- printf "%s-%s" .Release.Name $name | trunc 63 | trimSuffix "-" -}}
{{- end -}}
{{- end -}}
{{- end -}}

{{/*
Create chart name and version as used by the chart label.
*/}}
{{- define "nacos-kong-sync.chart" -}}
{{- printf "%s-%s" .Chart.Name .Chart.Version | replace "+" "_" | trunc 63 | trimSuffix "-" -}}
{{- end -}}

{{/*
Common labels
*/}}
{{- define "nacos-kong-sync.labels" -}}
helm.sh/chart: {{ include "nacos-kong-sync.chart" . }}
{{ include "nacos-kong-sync.selectorLabels" . }}
{{- if .Chart.AppVersion }}
app.kubernetes.io/version: {{ .Chart.AppVersion | quote }}
{{- end }}
app.kubernetes.io/managed-by: {{ .Release.Service }}
{{- end }}

{{/*
Selector labels
*/}}
{{- define "nacos-kong-sync.selectorLabels" -}}
app.kubernetes.io/name: {{ include "nacos-kong-sync.name" . }}
app.kubernetes.io/instance: {{ .Release.Name }}
{{- end }}

{{/*
Service account name
*/}}
{{- define "nacos-kong-sync.serviceAccountName" -}}
{{- if .Values.serviceAccount.create -}}
{{- default (include "nacos-kong-sync.fullname" .) .Values.serviceAccount.name -}}
{{- else -}}
{{- default "default" .Values.serviceAccount.name -}}
{{- end -}}
{{- end -}}

{{/*
Container image reference
*/}}
{{- define "nacos-kong-sync.image" -}}
{{- if .Values.image.digest -}}
{{- printf "%s@%s" .Values.image.repository .Values.image.digest -}}
{{- else -}}
{{- printf "%s:%s" .Values.image.repository (default .Chart.AppVersion .Values.image.tag) -}}
{{- end -}}
{{- end -}}

{{/*
Secret holding the API key
*/}}
{{- define "nacos-kong-sync.secretName" -}}
{{- if .Values.existingSecret -}}
{{- .Values.existingSecret -}}
{{- else -}}
{{- include "nacos-kong-sync.fullname" . -}}
{{- end -}}
{{- end -}}

{{/*
Validate chart invariants early so misconfiguration fails at render time.
*/}}
{{- define "nacos-kong-sync.validate" -}}
{{- if ne (int .Values.replicaCount) 1 -}}
{{- fail "nacos-kong-sync must use replicaCount=1: SQLite data directory uses a single-instance file lock" -}}
{{- end -}}
{{- if and .Values.apiKey .Values.existingSecret -}}
{{- fail "set either apiKey or existingSecret, not both" -}}
{{- end -}}
{{- if and (not .Values.apiKey) (not .Values.existingSecret) -}}
{{- fail "an API key is required: set existingSecret (recommended) or apiKey" -}}
{{- end -}}
{{- if not .Values.existingSecretKey -}}
{{- fail "existingSecretKey must not be empty" -}}
{{- end -}}
{{- if and .Values.ingress.enabled (not .Values.ingress.hosts) -}}
{{- fail "ingress.hosts must contain at least one host when ingress.enabled=true" -}}
{{- end -}}
{{- if and (not .Values.image.repository) -}}
{{- fail "image.repository must not be empty" -}}
{{- end -}}
{{- range $i, $w := .Values.notifications.webhooks -}}
{{- if and (not $w.url) (not $.Values.notifications.webhooksExistingSecret) -}}
{{- fail (printf "notifications.webhooks[%d].url is empty: set url or webhooksExistingSecret" (int $i)) -}}
{{- end -}}
{{- end -}}
{{- end -}}
