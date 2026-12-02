# ALB·ASG 검증용 최소 DB다. 고가용성(Multi-AZ·Read Replica)은 Phase 8에서 별도로 확장한다.
# 마스터 비밀번호는 RDS가 Secrets Manager에 관리하며 Terraform State에는 저장하지 않는다.

variable "lab_db_instance_class" {
  description = "lab RDS 인스턴스 유형"
  type        = string
  default     = "db.t4g.micro"
}

resource "aws_security_group" "database" {
  name        = "botem-lab-database"
  description = "Allows MySQL traffic only from lab app instances"
  vpc_id      = aws_vpc.lab.id

  tags = { Name = "botem-lab-database" }
}

resource "aws_vpc_security_group_ingress_rule" "database_from_app" {
  security_group_id            = aws_security_group.database.id
  referenced_security_group_id = aws_security_group.app.id
  from_port                    = 3306
  ip_protocol                  = "tcp"
  to_port                      = 3306
  description                  = "Allow MySQL only from lab app instances"
}

resource "aws_db_subnet_group" "app" {
  name       = "botem-lab"
  subnet_ids = aws_subnet.private[*].id

  tags = { Name = "botem-lab" }
}

resource "aws_db_instance" "app" {
  identifier     = "botem-lab"
  db_name        = "botem"
  engine         = "mysql"
  engine_version = "8.4.11"
  instance_class = var.lab_db_instance_class
  username       = "botem"

  allocated_storage     = 20
  max_allocated_storage = 100
  storage_type          = "gp3"
  storage_encrypted     = true

  db_subnet_group_name   = aws_db_subnet_group.app.name
  vpc_security_group_ids = [aws_security_group.database.id]
  publicly_accessible    = false
  multi_az               = false
  parameter_group_name   = "default.mysql8.4"

  manage_master_user_password = true
  backup_retention_period     = 0
  deletion_protection         = false
  skip_final_snapshot         = true
  apply_immediately           = true
  auto_minor_version_upgrade  = true
  copy_tags_to_snapshot       = true

  tags = { Name = "botem-lab" }
}

output "lab_database_endpoint" {
  description = "lab 앱 DB_URL에 사용할 RDS endpoint"
  value       = aws_db_instance.app.address
}

output "lab_database_master_secret_arn" {
  description = "lab DB 비밀번호를 담은 RDS 관리 Secrets Manager secret ARN"
  value       = aws_db_instance.app.master_user_secret[0].secret_arn
  sensitive   = true
}
