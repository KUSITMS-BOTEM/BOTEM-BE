# 다중 앱 인스턴스가 요청 제한·캐시를 함께 쓰도록, 서로 다른 AZ에 primary·replica를 둔다.

variable "lab_cache_node_type" {
  description = "lab ElastiCache 노드 유형"
  type        = string
  default     = "cache.t4g.micro"
}

resource "aws_security_group" "cache" {
  name        = "botem-lab-cache"
  description = "Allows Valkey traffic only from lab app instances"
  vpc_id      = aws_vpc.lab.id

  tags = { Name = "botem-lab-cache" }
}

resource "aws_vpc_security_group_ingress_rule" "cache_from_app" {
  security_group_id            = aws_security_group.cache.id
  referenced_security_group_id = aws_security_group.app.id
  from_port                    = 6379
  ip_protocol                  = "tcp"
  to_port                      = 6379
  description                  = "Allow Valkey only from lab app instances"
}

resource "aws_elasticache_subnet_group" "app" {
  count = local.shared_cache_enabled ? 1 : 0

  name       = "botem-lab"
  subnet_ids = aws_subnet.private[*].id
}

resource "aws_elasticache_replication_group" "app" {
  count = local.shared_cache_enabled ? 1 : 0

  replication_group_id        = "botem-lab"
  description                 = "Shared cache for the botem lab app instances"
  engine                      = "valkey"
  node_type                   = var.lab_cache_node_type
  num_cache_clusters          = 2
  port                        = 6379
  subnet_group_name           = aws_elasticache_subnet_group.app[0].name
  security_group_ids          = [aws_security_group.cache.id]
  preferred_cache_cluster_azs = aws_subnet.private[*].availability_zone
  automatic_failover_enabled  = true
  multi_az_enabled            = true
  at_rest_encryption_enabled  = true
  transit_encryption_enabled  = true
  transit_encryption_mode     = "required"
  apply_immediately           = true

  tags = { Name = "botem-lab" }
}

output "lab_cache_primary_endpoint" {
  description = "lab 앱 REDIS_HOST에 사용할 Valkey primary endpoint"
  value       = try(aws_elasticache_replication_group.app[0].primary_endpoint_address, null)
}
