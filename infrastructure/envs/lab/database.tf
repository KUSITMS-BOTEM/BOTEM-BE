# ALB·ASG 검증용 DB다. Multi-AZ primary와 다른 AZ의 읽기 복제본으로 장애 조치·읽기 분산을 검증한다.
# 마스터 비밀번호는 password_wo로 전달해 Terraform State에 저장하지 않는다.

variable "lab_db_instance_class" {
  description = "lab RDS 인스턴스 유형"
  type        = string
  default     = "db.t4g.micro"
}

# password_wo에만 전달하는 일회성 값이다. Terraform state·plan에는 저장하지 않는다.
# 최초 lab DB 생성 때만 TF_VAR_lab_db_master_password로 전달하고, 같은 값은 SSM SecureString의 DB_PASSWORD에도 등록한다.
variable "lab_db_master_password" {
  description = "lab RDS master password (ephemeral, 최초 생성 시에만 필요)"
  type        = string
  sensitive   = true
  ephemeral   = true
  nullable    = true
  default     = null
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

# 합성 데이터 적재는 VPC 안의 전용 k6 인스턴스를 경유해 수행한다.
# 외부·개발자 PC에서 RDS 포트를 직접 열지 않는다.
resource "aws_vpc_security_group_ingress_rule" "database_from_load_generator" {
  security_group_id            = aws_security_group.database.id
  referenced_security_group_id = aws_security_group.load_generator.id
  from_port                    = 3306
  ip_protocol                  = "tcp"
  to_port                      = 3306
  description                  = "Allow MySQL only from the lab load generator"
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
  multi_az               = local.multi_az_enabled
  parameter_group_name   = "default.mysql8.4"

  # RDS 관리형 Secrets Manager 비밀번호는 MySQL Read Replica 원본으로 쓸 수 없다.
  # password_wo는 state에 비밀번호를 남기지 않으며 Terraform 1.11 이상에서 지원한다.
  password_wo         = var.lab_db_master_password
  password_wo_version = 1
  # 같은 리전 Read Replica는 자동 백업이 필요하다. lab 비용을 제한하기 위해 최소 1일만 보관한다.
  backup_retention_period    = 1
  deletion_protection        = false
  skip_final_snapshot        = true
  apply_immediately          = true
  auto_minor_version_upgrade = true
  copy_tags_to_snapshot      = true

  tags = { Name = "botem-lab" }
}

resource "aws_db_instance" "read_replica" {
  count = local.read_replica_enabled ? 1 : 0

  identifier          = "botem-lab-replica"
  replicate_source_db = aws_db_instance.app.identifier
  instance_class      = var.lab_db_instance_class

  # 최초 생성 때 primary와 다른 AZ를 선택한다. failover 뒤 primary AZ는 바뀔 수 있으므로 replica를 재생성하지 않는다.
  availability_zone      = one([for az in local.azs : az if az != aws_db_instance.app.availability_zone])
  vpc_security_group_ids = [aws_security_group.database.id]
  publicly_accessible    = false
  # 원본과 동일하게 암호화한다. 생략하면 provider가 null로 비교해 replica 교체를 계획할 수 있다.
  storage_encrypted          = true
  max_allocated_storage      = 100
  auto_minor_version_upgrade = true
  copy_tags_to_snapshot      = true
  deletion_protection        = false
  skip_final_snapshot        = true
  apply_immediately          = true

  lifecycle {
    # availability_zone은 ForceNew다. 장애 조치로 primary AZ가 바뀐 뒤 이 식의 결과가 달라져도 기존 replica를 유지한다.
    ignore_changes = [availability_zone]
  }

  tags = { Name = "botem-lab-replica" }
}

output "lab_database_endpoint" {
  description = "lab 앱 DB_URL에 사용할 RDS endpoint"
  value       = aws_db_instance.app.address
}

output "lab_database_replica_endpoint" {
  description = "lab read-only 트랜잭션이 사용할 RDS Read Replica endpoint"
  value       = try(aws_db_instance.read_replica[0].address, null)
}
