# 운영 RDS MySQL (#328). 백업 7일·삭제 방지는 Phase 1(#321)에서 적용한 값이다

resource "aws_db_subnet_group" "main" {
  name        = "rds-ec2-db-subnet-group-1"
  description = "Created from the RDS Management Console"
  subnet_ids  = ["subnet-00646736e8621721d", "subnet-02e2a5e42db9a9b32", "subnet-080df9b2e8d496624", "subnet-08dbefbcf98fa5043"]
}

resource "aws_db_instance" "main" {
  identifier     = "database-botem-rds"
  engine         = "mysql"
  engine_version = "8.4.11"
  instance_class = "db.t4g.micro"
  db_name        = "botem"
  username       = "botem"

  allocated_storage     = 20
  max_allocated_storage = 1000
  storage_type          = "gp2"
  storage_encrypted     = true

  db_subnet_group_name   = aws_db_subnet_group.main.name
  vpc_security_group_ids = [aws_security_group.rds.id, aws_security_group.rds_ec2.id]
  availability_zone      = "ap-northeast-2c"
  multi_az               = false
  publicly_accessible    = false
  parameter_group_name   = "default.mysql8.4"
  ca_cert_identifier     = "rds-ca-rsa2048-g1"

  backup_retention_period    = 7
  backup_window              = "16:15-16:45"
  maintenance_window         = "fri:18:43-fri:19:13"
  copy_tags_to_snapshot      = true
  delete_automated_backups   = true
  deletion_protection        = true
  skip_final_snapshot        = true
  auto_minor_version_upgrade = true

  lifecycle {
    prevent_destroy = true
    # 비밀번호는 Terraform 밖(GitHub Secrets)에서 관리한다
    ignore_changes = [password]
  }
}
