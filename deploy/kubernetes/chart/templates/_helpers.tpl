{{/* backend 컨테이너의 환경 변수. 역할만 다르고 나머지는 같아 Deployment와 Job이 함께 쓴다. */}}
{{- define "meterengine.backendEnv" -}}
- { name: METERENGINE_ROLE, value: {{ .role | quote }} }
# 로컬 시드(데모 도입사, 과금 미터, 단가, 키)를 넣으려고 local 프로파일로 띄운다
- { name: SPRING_PROFILES_ACTIVE, value: local }
- { name: SPRING_DATASOURCE_URL, value: {{ .root.Values.database.url | quote }} }
- name: SPRING_DATASOURCE_USERNAME
  valueFrom: { secretKeyRef: { name: {{ .root.Values.database.secretName }}, key: username } }
- name: SPRING_DATASOURCE_PASSWORD
  valueFrom: { secretKeyRef: { name: {{ .root.Values.database.secretName }}, key: password } }
- { name: CLICKHOUSE_URL, value: {{ .root.Values.clickhouse.url | quote }} }
- { name: CLICKHOUSE_DATABASE, value: {{ .root.Values.clickhouse.database | quote }} }
- name: CLICKHOUSE_USERNAME
  valueFrom: { secretKeyRef: { name: {{ .root.Values.clickhouse.secretName }}, key: username } }
- name: CLICKHOUSE_PASSWORD
  valueFrom: { secretKeyRef: { name: {{ .root.Values.clickhouse.secretName }}, key: password } }
- { name: REDIS_URL, value: {{ .root.Values.redis.url | quote }} }
- { name: EVENT_DUPLICATE_WINDOW_SIZE, value: {{ .root.Values.duplicateWindow.size | quote }} }
- { name: EVENT_WRITE_PATH, value: kafka }
- { name: KAFKA_BOOTSTRAP_SERVERS, value: {{ .root.Values.kafka.bootstrapServers | quote }} }
- { name: KAFKA_CREATE_TOPICS, value: "true" }
- { name: METERENGINE_EVENT_KAFKA_REPLICAS, value: {{ .root.Values.kafka.topicReplicas | quote }} }
- { name: API_KEY_TEST_RATE_LIMIT_PER_MINUTE, value: {{ .root.Values.apiKeyTestRateLimitPerMinute | quote }} }
- { name: JAVA_TOOL_OPTIONS, value: {{ .root.Values.javaToolOptions | quote }} }
{{- end }}
