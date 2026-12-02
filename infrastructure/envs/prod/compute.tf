# 운영 앱 서버(EC2 1대 + 고정 IP)와 서버가 쓰는 IAM Role (#328)

resource "aws_instance" "app" {
  ami                    = "ami-0482375b68fabfbaf"
  instance_type          = "t3.micro"
  subnet_id              = "subnet-0d897e07d75e65db6"
  vpc_security_group_ids = [aws_security_group.ec2.id]
  key_name               = "botem2026"
  iam_instance_profile   = aws_iam_instance_profile.ec2.name
  ebs_optimized          = true

  credit_specification {
    cpu_credits = "unlimited"
  }

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 2
    instance_metadata_tags      = "disabled"
  }

  # 루트 볼륨은 암호화되어 있지 않다. 바꾸려면 볼륨 교체가 필요해 별도로 다룬다
  root_block_device {
    volume_type           = "gp3"
    volume_size           = 30
    iops                  = 3000
    throughput            = 125
    delete_on_termination = true
    encrypted             = false
  }

  tags = {
    Name = "botem-ec2"
  }

  lifecycle {
    prevent_destroy = true
    # AMI·공인 IP 할당 방식은 바꾸면 인스턴스를 새로 만든다. 서버 교체는 Terraform이 아니라 별도 절차로 한다
    ignore_changes = [ami, associate_public_ip_address, user_data]
  }
}

resource "aws_eip" "app" {
  domain   = "vpc"
  instance = aws_instance.app.id

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_iam_role" "ec2" {
  name        = "botem-ec2-role"
  description = "Allows EC2 instances to call AWS services on your behalf."

  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect    = "Allow"
        Principal = { Service = "ec2.amazonaws.com" }
        Action    = "sts:AssumeRole"
      },
    ]
  })
}

resource "aws_iam_instance_profile" "ec2" {
  name = "botem-ec2-role"
  role = aws_iam_role.ec2.name
}

# 업로드 파일 처리: 프로필 이미지 업로드·삭제·목록, 첨부 업로드·확인
resource "aws_iam_role_policy" "ec2_s3" {
  name = "s3-role"
  role = aws_iam_role.ec2.name

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Effect   = "Allow"
        Action   = "s3:PutObject"
        Resource = "${aws_s3_bucket.uploads.arn}/profile/*"
      },
      {
        Effect   = "Allow"
        Action   = "s3:DeleteObject"
        Resource = "${aws_s3_bucket.uploads.arn}/profile/*"
      },
      {
        Effect    = "Allow"
        Action    = "s3:ListBucket"
        Resource  = aws_s3_bucket.uploads.arn
        Condition = { StringLike = { "s3:prefix" = "profile/*" } }
      },
      {
        Sid      = "AttachmentUploadAndCheck"
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:GetObject"]
        Resource = ["${aws_s3_bucket.uploads.arn}/rolling-paper/*", "${aws_s3_bucket.uploads.arn}/gift-verification/*"]
      },
    ]
  })
}

resource "aws_iam_role_policy_attachment" "ec2_ecr_read" {
  role       = aws_iam_role.ec2.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonEC2ContainerRegistryReadOnly"
}

# SSH 포트를 열지 않고 Session Manager로 서버에 접속한다(접속 기록이 남고 IP가 바뀌어도 된다) (#349)
resource "aws_iam_role_policy_attachment" "ec2_ssm" {
  role       = aws_iam_role.ec2.name
  policy_arn = "arn:aws:iam::aws:policy/AmazonSSMManagedInstanceCore"
}
