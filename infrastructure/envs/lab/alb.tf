# lab의 인터넷 진입점. DNS는 Route 53 밖에서 관리하므로 ACM 검증 CNAME과 lab 도메인 CNAME은
# 인증서 요청 후 DNS 관리자에게 전달해 수동으로 추가한다.

variable "lab_domain_name" {
  description = "lab ALB에 연결할 공개 도메인 이름"
  type        = string
  default     = "lab.botem.me"
}

resource "aws_security_group" "alb" {
  name        = "botem-lab-alb"
  description = "Allows public HTTP and HTTPS traffic to the lab ALB"
  vpc_id      = aws_vpc.lab.id

  tags = { Name = "botem-lab-alb" }
}

resource "aws_vpc_security_group_ingress_rule" "alb_http" {
  security_group_id = aws_security_group.alb.id
  cidr_ipv4         = "0.0.0.0/0"
  from_port         = 80
  ip_protocol       = "tcp"
  to_port           = 80
  description       = "Redirect HTTP requests to HTTPS"
}

resource "aws_vpc_security_group_ingress_rule" "alb_https" {
  security_group_id = aws_security_group.alb.id
  cidr_ipv4         = "0.0.0.0/0"
  from_port         = 443
  ip_protocol       = "tcp"
  to_port           = 443
  description       = "Accept public HTTPS requests"
}

resource "aws_vpc_security_group_egress_rule" "alb_to_app" {
  security_group_id            = aws_security_group.alb.id
  referenced_security_group_id = aws_security_group.app.id
  from_port                    = 8080
  ip_protocol                  = "tcp"
  to_port                      = 8080
  description                  = "Forward requests only to lab app instances"
}

resource "aws_security_group" "app" {
  name        = "botem-lab-app"
  description = "Allows application traffic only from the lab ALB"
  vpc_id      = aws_vpc.lab.id

  tags = { Name = "botem-lab-app" }
}

resource "aws_vpc_security_group_ingress_rule" "app_from_alb" {
  security_group_id            = aws_security_group.app.id
  referenced_security_group_id = aws_security_group.alb.id
  from_port                    = 8080
  ip_protocol                  = "tcp"
  to_port                      = 8080
  description                  = "Accept application traffic from the lab ALB"
}

resource "aws_vpc_security_group_egress_rule" "app_all" {
  security_group_id = aws_security_group.app.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
  description       = "Reach AWS APIs, the lab database, and external monitoring"
}

resource "aws_acm_certificate" "lab" {
  domain_name       = var.lab_domain_name
  validation_method = "DNS"

  lifecycle {
    create_before_destroy = true
  }

  tags = { Name = "botem-lab" }
}

resource "aws_lb" "app" {
  name                       = "botem-lab"
  internal                   = false
  load_balancer_type         = "application"
  security_groups            = [aws_security_group.alb.id]
  subnets                    = aws_subnet.public[*].id
  drop_invalid_header_fields = true
  enable_deletion_protection = false

  tags = { Name = "botem-lab" }
}

resource "aws_lb_target_group" "app" {
  name                 = "botem-lab-app"
  port                 = 8080
  protocol             = "HTTP"
  target_type          = "instance"
  vpc_id               = aws_vpc.lab.id
  deregistration_delay = 35

  health_check {
    enabled             = true
    healthy_threshold   = 2
    interval            = 15
    matcher             = "200"
    path                = "/actuator/health"
    protocol            = "HTTP"
    timeout             = 5
    unhealthy_threshold = 2
  }

  tags = { Name = "botem-lab-app" }
}

resource "aws_lb_listener" "http" {
  load_balancer_arn = aws_lb.app.arn
  port              = 80
  protocol          = "HTTP"

  default_action {
    type = "redirect"

    redirect {
      port        = "443"
      protocol    = "HTTPS"
      status_code = "HTTP_301"
    }
  }
}

# Route 53 영역이 없어 aws_acm_certificate_validation 리소스는 두지 않는다.
# 인증서 요청을 먼저 적용한 뒤 output의 CNAME을 외부 DNS에 추가하고 ISSUED 상태를 확인한 후,
# 이 HTTPS 리스너를 포함한 전체 apply를 실행한다.
resource "aws_lb_listener" "https" {
  load_balancer_arn = aws_lb.app.arn
  certificate_arn   = aws_acm_certificate.lab.arn
  port              = 443
  protocol          = "HTTPS"
  ssl_policy        = "ELBSecurityPolicy-TLS13-1-2-2021-06"

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.app.arn
  }
}

# 운영 Nginx와 동일하게 Prometheus 지표는 외부에 노출하지 않는다.
resource "aws_lb_listener_rule" "block_prometheus" {
  listener_arn = aws_lb_listener.https.arn
  priority     = 10

  action {
    type = "fixed-response"

    fixed_response {
      content_type = "text/plain"
      message_body = "Not Found"
      status_code  = "404"
    }
  }

  condition {
    path_pattern {
      values = ["/actuator/prometheus"]
    }
  }
}

output "lab_alb_dns_name" {
  description = "외부 DNS의 lab 도메인 CNAME 대상"
  value       = aws_lb.app.dns_name
}

output "lab_acm_validation_records" {
  description = "외부 DNS에 추가할 ACM 검증 CNAME 레코드"
  value = [
    for option in aws_acm_certificate.lab.domain_validation_options : {
      name  = option.resource_record_name
      type  = option.resource_record_type
      value = option.resource_record_value
    }
  ]
}
