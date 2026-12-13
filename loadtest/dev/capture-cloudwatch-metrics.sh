#!/usr/bin/env bash
set -euo pipefail

# dev 부하 테스트 구간의 EC2·RDS CloudWatch 원본 지표를 JSON으로 저장한다.
# START_TIME, END_TIME은 UTC ISO-8601 형식으로 명시해 k6 결과와 같은 시간축을 사용한다.

RESULT_DIR="${RESULT_DIR:-loadtest/results/dev/observability}"
RUN_ID="${RUN_ID:?RUN_ID가 필요합니다.}"
EC2_INSTANCE_ID="${EC2_INSTANCE_ID:?EC2_INSTANCE_ID가 필요합니다.}"
RDS_INSTANCE_IDENTIFIER="${RDS_INSTANCE_IDENTIFIER:?RDS_INSTANCE_IDENTIFIER가 필요합니다.}"
START_TIME="${START_TIME:?START_TIME은 UTC ISO-8601 형식으로 필요합니다.}"
END_TIME="${END_TIME:?END_TIME은 UTC ISO-8601 형식으로 필요합니다.}"
AWS_REGION="${AWS_REGION:-ap-northeast-2}"
AWS_PROFILE="${AWS_PROFILE:-default}"

mkdir -p "$RESULT_DIR"
output="$RESULT_DIR/$RUN_ID-cloudwatch.json"

metric_queries="$(cat <<JSON
[
  {"Id":"ec2_cpu","Label":"EC2 CPUUtilization","MetricStat":{"Metric":{"Namespace":"AWS/EC2","MetricName":"CPUUtilization","Dimensions":[{"Name":"InstanceId","Value":"$EC2_INSTANCE_ID"}]},"Period":60,"Stat":"Average"},"ReturnData":true},
  {"Id":"ec2_network_in","Label":"EC2 NetworkIn","MetricStat":{"Metric":{"Namespace":"AWS/EC2","MetricName":"NetworkIn","Dimensions":[{"Name":"InstanceId","Value":"$EC2_INSTANCE_ID"}]},"Period":60,"Stat":"Sum"},"ReturnData":true},
  {"Id":"ec2_network_out","Label":"EC2 NetworkOut","MetricStat":{"Metric":{"Namespace":"AWS/EC2","MetricName":"NetworkOut","Dimensions":[{"Name":"InstanceId","Value":"$EC2_INSTANCE_ID"}]},"Period":60,"Stat":"Sum"},"ReturnData":true},
  {"Id":"rds_cpu","Label":"RDS CPUUtilization","MetricStat":{"Metric":{"Namespace":"AWS/RDS","MetricName":"CPUUtilization","Dimensions":[{"Name":"DBInstanceIdentifier","Value":"$RDS_INSTANCE_IDENTIFIER"}]},"Period":60,"Stat":"Average"},"ReturnData":true},
  {"Id":"rds_memory","Label":"RDS FreeableMemory","MetricStat":{"Metric":{"Namespace":"AWS/RDS","MetricName":"FreeableMemory","Dimensions":[{"Name":"DBInstanceIdentifier","Value":"$RDS_INSTANCE_IDENTIFIER"}]},"Period":60,"Stat":"Average"},"ReturnData":true},
  {"Id":"rds_connections","Label":"RDS DatabaseConnections","MetricStat":{"Metric":{"Namespace":"AWS/RDS","MetricName":"DatabaseConnections","Dimensions":[{"Name":"DBInstanceIdentifier","Value":"$RDS_INSTANCE_IDENTIFIER"}]},"Period":60,"Stat":"Average"},"ReturnData":true},
  {"Id":"rds_read_latency","Label":"RDS ReadLatency","MetricStat":{"Metric":{"Namespace":"AWS/RDS","MetricName":"ReadLatency","Dimensions":[{"Name":"DBInstanceIdentifier","Value":"$RDS_INSTANCE_IDENTIFIER"}]},"Period":60,"Stat":"Average"},"ReturnData":true},
  {"Id":"rds_write_latency","Label":"RDS WriteLatency","MetricStat":{"Metric":{"Namespace":"AWS/RDS","MetricName":"WriteLatency","Dimensions":[{"Name":"DBInstanceIdentifier","Value":"$RDS_INSTANCE_IDENTIFIER"}]},"Period":60,"Stat":"Average"},"ReturnData":true},
  {"Id":"rds_read_iops","Label":"RDS ReadIOPS","MetricStat":{"Metric":{"Namespace":"AWS/RDS","MetricName":"ReadIOPS","Dimensions":[{"Name":"DBInstanceIdentifier","Value":"$RDS_INSTANCE_IDENTIFIER"}]},"Period":60,"Stat":"Average"},"ReturnData":true},
  {"Id":"rds_write_iops","Label":"RDS WriteIOPS","MetricStat":{"Metric":{"Namespace":"AWS/RDS","MetricName":"WriteIOPS","Dimensions":[{"Name":"DBInstanceIdentifier","Value":"$RDS_INSTANCE_IDENTIFIER"}]},"Period":60,"Stat":"Average"},"ReturnData":true}
]
JSON
)"

aws cloudwatch get-metric-data \
  --metric-data-queries "$metric_queries" \
  --start-time "$START_TIME" \
  --end-time "$END_TIME" \
  --scan-by TimestampAscending \
  --profile "$AWS_PROFILE" \
  --region "$AWS_REGION" \
  --output json > "$output"

echo "CloudWatch 원본: $output"
